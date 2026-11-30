package com.ledgerpay.batch.job;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.partition.Partitioner;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.batch.infrastructure.item.ItemProcessor;
import org.springframework.batch.infrastructure.item.database.JdbcPagingItemReader;
import org.springframework.batch.infrastructure.item.database.Order;
import org.springframework.batch.infrastructure.item.database.builder.JdbcPagingItemReaderBuilder;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.transaction.PlatformTransactionManager;

import com.ledgerpay.batch.config.BatchJobProperties;
import com.ledgerpay.batch.domain.AccountRef;
import com.ledgerpay.batch.domain.IdRange;
import com.ledgerpay.batch.domain.JobParameterRules;
import com.ledgerpay.batch.domain.LedgerLine;
import com.ledgerpay.batch.domain.Statement;
import com.ledgerpay.batch.domain.StatementCalculator;
import com.ledgerpay.batch.domain.StatementPeriod;
import com.ledgerpay.batch.messaging.StatementOutboxPublisher;
import com.ledgerpay.batch.repository.LedgerDao;

/**
 * The monthly statement job: one statement (database row + CSV file + event) per customer
 * account.
 *
 * <pre>
 *   statementPartitions   partitioned step
 *      |- statementWorker for accounts   1..250   \
 *      |- statementWorker for accounts 251..500    | the same step, run in parallel,
 *      |- statementWorker for accounts 501..750    | each on its own range of account IDs
 *      |- statementWorker for accounts 751..1000  /
 *   publishStatements     tasklet: send the StatementGenerated events from the outbox
 * </pre>
 *
 * <p><b>Partitioning</b> = split the data, not the code. A partitioner decides the ranges; the
 * same worker step runs once per range, each with its own step execution (own counters, own
 * restart position). If one partition fails, a restart only repeats that one.
 */
@Configuration
public class StatementJobConfig {

    private static final String MIN_ID = "minId";
    private static final String MAX_ID = "maxId";

    private static final Logger log = LoggerFactory.getLogger(StatementJobConfig.class);

    private final JobRepository jobRepository;
    private final PlatformTransactionManager transactionManager;
    private final LedgerDao ledgerDao;
    private final BatchJobProperties properties;

    public StatementJobConfig(JobRepository jobRepository, PlatformTransactionManager transactionManager,
                              LedgerDao ledgerDao, BatchJobProperties properties) {
        this.jobRepository = jobRepository;
        this.transactionManager = transactionManager;
        this.ledgerDao = ledgerDao;
        this.properties = properties;
    }

    @Bean
    Job monthlyStatementJob(Step statementPartitions, Step publishStatements, JobLoggingListener loggingListener) {
        return new JobBuilder(JobParameterRules.STATEMENT_JOB, jobRepository)
                .listener(loggingListener)
                .start(statementPartitions)
                .next(publishStatements)
                .build();
    }

    // ------------------------------------------------------------------ partitioned step

    @Bean
    Step statementPartitions(Step statementWorker, Partitioner accountRangePartitioner) {
        // One virtual thread per partition. The work is almost only waiting for the database,
        // which is what virtual threads are good at: a waiting virtual thread costs next to nothing.
        SimpleAsyncTaskExecutor virtualThreads = new SimpleAsyncTaskExecutor("statement-");
        virtualThreads.setVirtualThreads(true);

        return new StepBuilder("statementPartitions", jobRepository)
                .partitioner("statementWorker", accountRangePartitioner)
                .step(statementWorker)
                .gridSize(properties.gridSize())
                .taskExecutor(virtualThreads)
                .build();
    }

    /**
     * Decides which worker gets which accounts: the IDs between the smallest and the largest
     * customer account are cut into {@code gridSize} ranges. Each range travels to its worker in
     * an ExecutionContext (a small map that Spring Batch stores with the step execution).
     */
    @Bean
    Partitioner accountRangePartitioner() {
        return gridSize -> {
            IdRange all = ledgerDao.customerAccountIdBounds();
            List<IdRange> ranges = IdRange.split(all.min(), all.max(), gridSize);
            if (ranges.isEmpty()) {
                ranges = List.of(all); // no accounts: one worker that finds nothing
            }
            Map<String, ExecutionContext> partitions = new HashMap<>();
            for (int i = 0; i < ranges.size(); i++) {
                ExecutionContext context = new ExecutionContext();
                context.putLong(MIN_ID, ranges.get(i).min());
                context.putLong(MAX_ID, ranges.get(i).max());
                partitions.put("partition" + i, context);
            }
            return partitions;
        };
    }

    // ------------------------------------------------------------------ worker step

    @Bean
    Step statementWorker(JdbcPagingItemReader<AccountRef> statementAccountReader,
                         ItemProcessor<AccountRef, Statement> statementProcessor,
                         StatementItemWriter statementItemWriter) {
        return new StepBuilder("statementWorker", jobRepository)
                .<AccountRef, Statement>chunk(properties.statementChunk())
                .transactionManager(transactionManager)
                .reader(statementAccountReader)
                .processor(statementProcessor)
                .writer(statementItemWriter)
                .build();
    }

    /** Step scoped: each partition gets its own reader with its own ID range. */
    @Bean
    @StepScope
    JdbcPagingItemReader<AccountRef> statementAccountReader(
            DataSource dataSource,
            @Value("#{stepExecutionContext['minId']}") Long minId,
            @Value("#{stepExecutionContext['maxId']}") Long maxId,
            @Value("#{jobParameters['period']}") String period) throws Exception {
        Instant periodEnd = StatementPeriod.parse(period).endExclusive();
        return new JdbcPagingItemReaderBuilder<AccountRef>()
                .name("statementAccountReader")
                .dataSource(dataSource)
                .selectClause("SELECT ID, PUBLIC_ID, ACCOUNT_NUMBER, OWNER_USER_ID, CURRENCY")
                .fromClause("FROM " + ledgerDao.accountsTable())
                // customer accounts only, and only those that already existed in that month
                .whereClause("WHERE ID BETWEEN :minId AND :maxId AND TYPE NOT LIKE 'SYSTEM%' AND CREATED_AT < :periodEnd")
                .parameterValues(Map.of("minId", minId, "maxId", maxId,
                        "periodEnd", java.time.LocalDateTime.ofInstant(periodEnd, java.time.ZoneOffset.UTC)))
                .sortKeys(Map.of("ID", Order.ASCENDING))
                .rowMapper((rs, rowNum) -> new AccountRef(rs.getLong("ID"), rs.getString("PUBLIC_ID"),
                        rs.getString("ACCOUNT_NUMBER"), rs.getString("OWNER_USER_ID"), rs.getString("CURRENCY")))
                .pageSize(properties.statementChunk())
                .build();
    }

    @Bean
    @StepScope
    ItemProcessor<AccountRef, Statement> statementProcessor(@Value("#{jobParameters['period']}") String periodText) {
        StatementPeriod period = StatementPeriod.parse(periodText);
        return account -> {
            List<LedgerLine> lines = ledgerDao.entries(account.id(), period.start(), period.endExclusive());
            return StatementCalculator.calculate(account, period,
                    ledgerDao.balanceBefore(account.id(), period.start()), lines);
        };
    }

    // ------------------------------------------------------------------ last step

    @Bean
    Step publishStatements(StatementOutboxPublisher publisher) {
        Tasklet tasklet = (contribution, chunkContext) -> {
            int published = publisher.publishAll();
            // If the broker is down, the events simply stay in the outbox and the scheduled
            // publisher sends them later. The statements exist either way, so the job does not fail.
            log.info("Published {} statement events", published);
            return RepeatStatus.FINISHED;
        };
        return new StepBuilder("publishStatements", jobRepository).tasklet(tasklet, transactionManager).build();
    }
}
