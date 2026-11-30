package com.ledgerpay.batch.job;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.scope.context.ChunkContext;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.batch.infrastructure.item.ItemProcessor;
import org.springframework.batch.infrastructure.item.database.JdbcBatchItemWriter;
import org.springframework.batch.infrastructure.item.database.JdbcPagingItemReader;
import org.springframework.batch.infrastructure.item.database.Order;
import org.springframework.batch.infrastructure.item.database.builder.JdbcBatchItemWriterBuilder;
import org.springframework.batch.infrastructure.item.database.builder.JdbcPagingItemReaderBuilder;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.transaction.PlatformTransactionManager;

import com.ledgerpay.batch.config.BatchJobProperties;
import com.ledgerpay.batch.domain.BalanceCheck;
import com.ledgerpay.batch.domain.Discrepancy;
import com.ledgerpay.batch.domain.JobParameterRules;
import com.ledgerpay.batch.repository.LedgerDao;
import com.ledgerpay.batch.repository.ReconDao;
import com.ledgerpay.batch.repository.ReconDao.ReconRun;
import com.ledgerpay.batch.service.ReportFiles;

/**
 * The daily reconciliation job: does every stored account balance agree with the ledger, and is
 * every journal balanced?
 *
 * <pre>
 *   createRun          tasklet   insert the RECON_RUNS row
 *   reconcileBalances  chunk     read account IDs -> compare balance with ledger -> write mismatches
 *   checkJournals      tasklet   find journals whose credits and debits differ
 *   finishRun          tasklet   store the totals, write the CSV report, log the summary
 * </pre>
 *
 * <p><b>Tasklet or chunk?</b> A tasklet is "do this one thing" in one transaction. A chunk step is
 * for many items: read one by one, process one by one, write them together, commit, repeat. If
 * the job dies in the middle of a chunk step, only the unfinished chunk is lost, and a restart
 * continues after the last committed chunk.
 */
@Configuration
public class ReconciliationJobConfig {

    /** Under this key the ID of the RECON_RUNS row is kept in the job's execution context. */
    static final String RUN_ID = "reconRunId";
    static final String RECONCILE_STEP = "reconcileBalances";

    private static final Logger log = LoggerFactory.getLogger(ReconciliationJobConfig.class);

    private final JobRepository jobRepository;
    private final PlatformTransactionManager transactionManager;
    private final ReconDao reconDao;
    private final LedgerDao ledgerDao;

    public ReconciliationJobConfig(JobRepository jobRepository, PlatformTransactionManager transactionManager,
                                   ReconDao reconDao, LedgerDao ledgerDao) {
        this.jobRepository = jobRepository;
        this.transactionManager = transactionManager;
        this.reconDao = reconDao;
        this.ledgerDao = ledgerDao;
    }

    @Bean
    Job dailyReconciliationJob(Step createRun, Step reconcileBalances, Step checkJournals, Step finishRun,
                               JobLoggingListener loggingListener, ReconRunFailureListener failureListener) {
        return new JobBuilder(JobParameterRules.RECONCILIATION_JOB, jobRepository)
                .listener(loggingListener)
                .listener(failureListener)
                .start(createRun)
                .next(reconcileBalances)
                .next(checkJournals)
                .next(finishRun)
                .build();
    }

    // ------------------------------------------------------------------ step 1

    @Bean
    Step createRun(Clock clock) {
        Tasklet tasklet = (contribution, chunkContext) -> {
            long runId = reconDao.createRun(businessDate(chunkContext), clock.instant());
            // The job execution context is saved in the BATCH_ tables. Later steps - also after
            // a restart - find the run ID there.
            jobExecution(chunkContext).getExecutionContext().putLong(RUN_ID, runId);
            return RepeatStatus.FINISHED;
        };
        return new StepBuilder("createRun", jobRepository).tasklet(tasklet, transactionManager).build();
    }

    // ------------------------------------------------------------------ step 2

    @Bean
    Step reconcileBalances(JdbcPagingItemReader<Long> accountIdReader,
                           ItemProcessor<Long, Discrepancy> balanceProcessor,
                           JdbcBatchItemWriter<Discrepancy> mismatchWriter,
                           BatchJobProperties properties) {
        return new StepBuilder(RECONCILE_STEP, jobRepository)
                .<Long, Discrepancy>chunk(properties.reconciliationChunk())
                .transactionManager(transactionManager)
                .reader(accountIdReader)
                .processor(balanceProcessor)
                .writer(mismatchWriter)
                // Fault tolerance: a short database hiccup is retried up to 3 times; an account
                // whose connection keeps failing is skipped (at most 10), instead of failing the job.
                .faultTolerant()
                .retry(TransientDataAccessException.class)
                .retryLimit(3)
                .skip(DataAccessResourceFailureException.class)
                .skipLimit(10)
                .build();
    }

    /**
     * Reads the account IDs page by page, sorted by ID. "Paging" = a new query per page
     * (... WHERE ID > last seen ID ...), so no cursor stays open for the whole job, and the
     * reader can remember where it was: after a restart it continues with the next page.
     */
    @Bean
    JdbcPagingItemReader<Long> accountIdReader(DataSource dataSource, BatchJobProperties properties) throws Exception {
        return new JdbcPagingItemReaderBuilder<Long>()
                .name("accountIdReader") // the name under which the position is saved
                .dataSource(dataSource)
                .selectClause("SELECT ID")
                .fromClause("FROM " + ledgerDao.accountsTable())
                .sortKeys(Map.of("ID", Order.ASCENDING))
                .rowMapper((rs, rowNum) -> rs.getLong("ID"))
                .pageSize(properties.reconciliationChunk())
                .build();
    }

    /**
     * Step scope = a new object for every step execution, created when the step starts. Only
     * then are the job parameters known, which is why they can be injected here.
     *
     * <p>Returning {@code null} from a processor means "nothing to write for this item": accounts
     * that are fine are filtered out, and only mismatches reach the writer.
     */
    @Bean
    @StepScope
    ItemProcessor<Long, Discrepancy> balanceProcessor(@Value("#{jobParameters['businessDate']}") String businessDate) {
        Instant cutoff = cutoffOf(JobParameterRules.parseBusinessDate(businessDate));
        return accountId -> BalanceCheck.check(ledgerDao.snapshot(accountId, cutoff)).orElse(null);
    }

    /** Writes a whole chunk of mismatches with one JDBC batch (one round trip to the database). */
    @Bean
    @StepScope
    JdbcBatchItemWriter<Discrepancy> mismatchWriter(DataSource dataSource,
                                                    @Value("#{jobExecutionContext['reconRunId']}") Long runId) {
        return new JdbcBatchItemWriterBuilder<Discrepancy>()
                .dataSource(dataSource)
                .sql("""
                        INSERT INTO RECON_DISCREPANCIES (RUN_ID, TYPE, ACCOUNT_ID, STORED_BALANCE, LEDGER_BALANCE, DIFFERENCE)
                        VALUES (?, ?, ?, ?, ?, ?)
                        """)
                .itemPreparedStatementSetter((discrepancy, statement) -> {
                    statement.setLong(1, runId);
                    statement.setString(2, discrepancy.type().name());
                    statement.setLong(3, discrepancy.accountId());
                    statement.setBigDecimal(4, discrepancy.storedBalance());
                    statement.setBigDecimal(5, discrepancy.ledgerBalance());
                    statement.setBigDecimal(6, discrepancy.difference());
                })
                .build();
    }

    // ------------------------------------------------------------------ step 3

    @Bean
    Step checkJournals() {
        Tasklet tasklet = (contribution, chunkContext) -> {
            List<Discrepancy> unbalanced = ledgerDao.unbalancedJournals(cutoffOf(businessDate(chunkContext)));
            if (!unbalanced.isEmpty()) {
                reconDao.insertDiscrepancies(runId(chunkContext), unbalanced);
            }
            return RepeatStatus.FINISHED;
        };
        return new StepBuilder("checkJournals", jobRepository).tasklet(tasklet, transactionManager).build();
    }

    // ------------------------------------------------------------------ step 4

    @Bean
    Step finishRun(Clock clock, ReportFiles reportFiles) {
        Tasklet tasklet = (contribution, chunkContext) -> {
            long runId = runId(chunkContext);
            // How many accounts were read is known to Spring Batch: it counts for every step.
            // Asked from the repository (not from this execution), so it is also right after a restart.
            StepExecution reconcile = jobRepository.getLastStepExecution(
                    jobExecution(chunkContext).getJobInstance(), RECONCILE_STEP);
            long accountsChecked = reconcile == null ? 0 : reconcile.getReadCount();

            ReconRun run = reconDao.finishRun(runId, accountsChecked, clock.instant());
            reportFiles.writeReconciliationReport(run.businessDate(), reconDao.discrepanciesOf(runId));

            if (run.mismatches() == 0 && run.unbalancedJournals() == 0) {
                log.info("Reconciliation {}: {} accounts checked, no discrepancies",
                        run.businessDate(), run.accountsChecked());
            } else {
                log.warn("Reconciliation {}: {} accounts checked, {} balance mismatches, {} unbalanced journals",
                        run.businessDate(), run.accountsChecked(), run.mismatches(), run.unbalancedJournals());
            }
            return RepeatStatus.FINISHED;
        };
        return new StepBuilder("finishRun", jobRepository).tasklet(tasklet, transactionManager).build();
    }

    // ------------------------------------------------------------------ helpers

    /** Everything booked before this instant belongs to the business date: 00:00 UTC of the next day. */
    static Instant cutoffOf(LocalDate businessDate) {
        return businessDate.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
    }

    private static JobExecution jobExecution(ChunkContext chunkContext) {
        return chunkContext.getStepContext().getStepExecution().getJobExecution();
    }

    private static LocalDate businessDate(ChunkContext chunkContext) {
        return JobParameterRules.parseBusinessDate(
                jobExecution(chunkContext).getJobParameters().getString(JobParameterRules.BUSINESS_DATE));
    }

    private static long runId(ChunkContext chunkContext) {
        return jobExecution(chunkContext).getExecutionContext().getLong(RUN_ID);
    }
}
