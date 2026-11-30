package com.ledgerpay.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.ExitStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.JobInstance;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.launch.JobExecutionAlreadyRunningException;
import org.springframework.batch.core.launch.JobInstanceAlreadyCompleteException;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.launch.JobRestartException;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.StepExecution;

import com.ledgerpay.batch.config.BatchJobProperties;
import com.ledgerpay.batch.domain.AccountRef;
import com.ledgerpay.batch.domain.Direction;
import com.ledgerpay.batch.domain.Discrepancy;
import com.ledgerpay.batch.domain.LedgerLine;
import com.ledgerpay.batch.domain.Statement;
import com.ledgerpay.batch.domain.StatementCalculator;
import com.ledgerpay.batch.domain.StatementPeriod;
import com.ledgerpay.batch.repository.ReconDao;
import com.ledgerpay.batch.repository.ReconDao.ReconRun;
import com.ledgerpay.batch.service.JobRunService;
import com.ledgerpay.batch.service.JobRunService.JobRunView;
import com.ledgerpay.batch.service.ReconQueryService;
import com.ledgerpay.batch.service.ReportFiles;
import com.ledgerpay.common.error.BusinessRuleException;
import com.ledgerpay.common.error.ConflictException;
import com.ledgerpay.common.error.NotFoundException;

/** The services of batch-service with mocks: no Spring context, no database. */
class BatchServiceTest {

    private static final String RECON = "dailyReconciliationJob";

    @Nested
    @DisplayName("JobRunService")
    class JobRuns {

        private final JobOperator jobOperator = mock(JobOperator.class);
        private final JobRepository jobRepository = mock(JobRepository.class);
        private final Job reconciliationJob = mock(Job.class);
        private JobRunService service;

        @BeforeEach
        void setUp() {
            service = new JobRunService(jobOperator, jobRepository, Map.of(RECON, reconciliationJob));
        }

        private JobExecution execution(long id, BatchStatus status) {
            JobExecution execution = new JobExecution(id, new JobInstance(1L, RECON),
                    JobRunService.parametersOf(Map.of("businessDate", "2026-11-30")));
            execution.setStatus(status);
            execution.setExitStatus(status == BatchStatus.COMPLETED ? ExitStatus.COMPLETED : ExitStatus.FAILED);
            return execution;
        }

        @Test
        void start_passesEveryParameterAsText_andReturnsTheExecutionId() throws Exception {
            when(jobOperator.start(eq(reconciliationJob), any(JobParameters.class)))
                    .thenReturn(execution(42, BatchStatus.STARTING));

            long executionId = service.start(RECON, Map.of("businessDate", "2026-11-30", "runTag", "second try"));

            assertThat(executionId).isEqualTo(42);
            ArgumentCaptor<JobParameters> parameters = ArgumentCaptor.forClass(JobParameters.class);
            org.mockito.Mockito.verify(jobOperator).start(eq(reconciliationJob), parameters.capture());
            assertThat(parameters.getValue().getString("businessDate")).isEqualTo("2026-11-30");
            assertThat(parameters.getValue().getString("runTag")).isEqualTo("second try");
            assertThat(parameters.getValue().getParameter("businessDate").identifying()).isTrue();
        }

        @Test
        void start_unknownJob_is404_andNothingIsStarted() {
            assertThatThrownBy(() -> service.start("noSuchJob", Map.of()))
                    .isInstanceOf(NotFoundException.class).hasMessageContaining("noSuchJob");
            verifyNoInteractions(jobOperator);
        }

        @Test
        void start_invalidOrMissingParameters_is422_andNothingIsStarted() {
            assertThatThrownBy(() -> service.start(RECON, Map.of("businessDate", "yesterday")))
                    .isInstanceOf(BusinessRuleException.class)
                    .satisfies(e -> assertThat(((BusinessRuleException) e).getErrorCode()).isEqualTo("INVALID_JOB_PARAMETERS"));
            assertThatThrownBy(() -> service.start(RECON, null)).isInstanceOf(BusinessRuleException.class);
            verifyNoInteractions(jobOperator);
        }

        @Test
        @DisplayName("the refusals of Spring Batch become 409 with their own error codes")
        void start_translatesSpringBatchRefusals() throws Exception {
            Map<String, String> parameters = Map.of("businessDate", "2026-11-30");

            when(jobOperator.start(any(Job.class), any(JobParameters.class)))
                    .thenThrow(new JobInstanceAlreadyCompleteException("done"));
            assertThatThrownBy(() -> service.start(RECON, parameters)).isInstanceOf(ConflictException.class)
                    .satisfies(e -> assertThat(((ConflictException) e).getErrorCode()).isEqualTo("JOB_ALREADY_COMPLETED"));

            org.mockito.Mockito.reset(jobOperator);
            when(jobOperator.start(any(Job.class), any(JobParameters.class)))
                    .thenThrow(new JobExecutionAlreadyRunningException("running"));
            assertThatThrownBy(() -> service.start(RECON, parameters)).isInstanceOf(ConflictException.class)
                    .satisfies(e -> assertThat(((ConflictException) e).getErrorCode()).isEqualTo("JOB_ALREADY_RUNNING"));

            org.mockito.Mockito.reset(jobOperator);
            when(jobOperator.start(any(Job.class), any(JobParameters.class)))
                    .thenThrow(new JobRestartException("no"));
            assertThatThrownBy(() -> service.start(RECON, parameters)).isInstanceOf(ConflictException.class)
                    .satisfies(e -> assertThat(((ConflictException) e).getErrorCode()).isEqualTo("JOB_NOT_RESTARTABLE"));
        }

        @Test
        void status_showsParametersAndTheCountersOfEveryStep() {
            JobExecution execution = execution(42, BatchStatus.COMPLETED);
            execution.setStartTime(LocalDateTime.of(2026, 12, 1, 1, 30));
            execution.setEndTime(LocalDateTime.of(2026, 12, 1, 1, 31));
            StepExecution step = new StepExecution(7, "reconcileBalances", execution);
            step.setStatus(BatchStatus.COMPLETED);
            step.setReadCount(120);
            step.setWriteCount(1);
            step.setFilterCount(119);
            step.setCommitCount(3);
            execution.addStepExecution(step);
            when(jobRepository.getJobExecution(42)).thenReturn(execution);

            JobRunView view = service.status(RECON, 42);

            assertThat(view.executionId()).isEqualTo(42);
            assertThat(view.jobName()).isEqualTo(RECON);
            assertThat(view.status()).isEqualTo("COMPLETED");
            assertThat(view.exitCode()).isEqualTo("COMPLETED");
            assertThat(view.parameters()).containsEntry("businessDate", "2026-11-30");
            assertThat(view.startedAt()).isBefore(view.endedAt());
            assertThat(view.steps()).singleElement().satisfies(stepView -> {
                assertThat(stepView.name()).isEqualTo("reconcileBalances");
                assertThat(stepView.readCount()).isEqualTo(120);
                assertThat(stepView.writeCount()).isEqualTo(1);
                assertThat(stepView.filterCount()).isEqualTo(119);
                assertThat(stepView.commitCount()).isEqualTo(3);
            });
        }

        @Test
        void status_ofARunningJob_hasNoEndTimeYet() {
            when(jobRepository.getJobExecution(42)).thenReturn(execution(42, BatchStatus.STARTED));

            assertThat(service.status(RECON, 42).endedAt()).isNull();
        }

        @Test
        void status_unknownExecution_orExecutionOfAnotherJob_is404() {
            when(jobRepository.getJobExecution(1)).thenReturn(null);
            JobExecution other = new JobExecution(2, new JobInstance(9L, "monthlyStatementJob"), new JobParameters());
            when(jobRepository.getJobExecution(2)).thenReturn(other);

            // the JDBC repository throws for an unknown ID instead of returning null
            when(jobRepository.getJobExecution(3))
                    .thenThrow(new org.springframework.dao.EmptyResultDataAccessException(1));

            assertThatThrownBy(() -> service.status(RECON, 1)).isInstanceOf(NotFoundException.class);
            assertThatThrownBy(() -> service.status(RECON, 2)).isInstanceOf(NotFoundException.class);
            assertThatThrownBy(() -> service.status(RECON, 3)).isInstanceOf(NotFoundException.class);
            assertThatThrownBy(() -> service.status("noSuchJob", 1)).isInstanceOf(NotFoundException.class);
        }

        @Test
        void restart_returnsTheIdOfTheNewExecution() throws Exception {
            JobExecution failed = execution(42, BatchStatus.FAILED);
            when(jobRepository.getJobExecution(42)).thenReturn(failed);
            when(jobOperator.restart(failed)).thenReturn(execution(43, BatchStatus.STARTING));

            assertThat(service.restart(RECON, 42)).isEqualTo(43);
        }

        @Test
        void restart_ofARunThatCannotBeRestarted_is409() throws Exception {
            JobExecution completed = execution(42, BatchStatus.COMPLETED);
            when(jobRepository.getJobExecution(42)).thenReturn(completed);
            when(jobOperator.restart(completed)).thenThrow(new JobRestartException("already complete"));

            assertThatThrownBy(() -> service.restart(RECON, 42)).isInstanceOf(ConflictException.class)
                    .hasMessageContaining("COMPLETED");
        }
    }

    @Nested
    @DisplayName("ReconQueryService")
    class ReconQueries {

        @Test
        void runsOn_returnsEachRunWithItsDiscrepancies() {
            ReconDao dao = mock(ReconDao.class);
            LocalDate date = LocalDate.of(2026, 11, 30);
            ReconRun run = new ReconRun(5, date, Instant.parse("2026-12-01T01:30:00Z"),
                    Instant.parse("2026-12-01T01:30:05Z"), 100, 1, 0, "COMPLETED");
            Discrepancy mismatch = new Discrepancy(Discrepancy.Type.BALANCE_MISMATCH, 9L, new BigDecimal("755"),
                    new BigDecimal("750"), null, new BigDecimal("5"));
            when(dao.runsOn(date)).thenReturn(List.of(run));
            when(dao.discrepanciesOf(5)).thenReturn(List.of(mismatch));

            var views = new ReconQueryService(dao).runsOn(date);

            assertThat(views).singleElement().satisfies(view -> {
                assertThat(view.run()).isEqualTo(run);
                assertThat(view.discrepancies()).containsExactly(mismatch);
            });
        }
    }

    @Nested
    @DisplayName("ReportFiles")
    class Reports {

        @TempDir
        Path outputDir;

        private ReportFiles reportFiles() {
            return new ReportFiles(new BatchJobProperties("ACCOUNT", outputDir.toString(), 4, 500, 100, 50, 10));
        }

        @Test
        void reconciliationReport_hasAHeaderAndOneLinePerDiscrepancy() throws Exception {
            List<Discrepancy> discrepancies = List.of(
                    new Discrepancy(Discrepancy.Type.BALANCE_MISMATCH, 9L, new BigDecimal("755.0000"),
                            new BigDecimal("750.0000"), null, new BigDecimal("5.0000")),
                    Discrepancy.unbalancedJournal(31, new BigDecimal("7.0000")));

            Path file = reportFiles().writeReconciliationReport(LocalDate.of(2026, 11, 30), discrepancies);

            assertThat(file).isEqualTo(outputDir.resolve("reports").resolve("recon-2026-11-30.csv"));
            assertThat(Files.readAllLines(file)).containsExactly(
                    "type,accountId,journalId,storedBalance,ledgerBalance,difference",
                    "BALANCE_MISMATCH,9,,755.0000,750.0000,5.0000",
                    "UNBALANCED_JOURNAL,,31,,,7.0000");
        }

        @Test
        void reconciliationReport_withoutDiscrepancies_isJustTheHeader_andReplacesAnOlderFile() throws Exception {
            ReportFiles files = reportFiles();
            files.writeReconciliationReport(LocalDate.of(2026, 11, 30), List.of(Discrepancy.unbalancedJournal(1, BigDecimal.ONE)));

            Path file = files.writeReconciliationReport(LocalDate.of(2026, 11, 30), List.of());

            assertThat(Files.readAllLines(file)).hasSize(1);
        }

        @Test
        @DisplayName("statement file: named after the public ID, account number masked, quotes escaped")
        void statementFile() throws Exception {
            AccountRef account = new AccountRef(7, "0b0e7a52-0000-4000-8000-000000000007", "100000001236",
                    "0b0e7a52-0000-4000-8000-0000000000aa", "USD");
            StatementPeriod period = StatementPeriod.parse("2026-10");
            Statement statement = StatementCalculator.calculate(account, period, BigDecimal.ZERO, List.of(
                    new LedgerLine(Instant.parse("2026-10-03T09:00:00Z"), Direction.CREDIT, new BigDecimal("1000.0000"),
                            new BigDecimal("1000.0000"), "DEPOSIT", "salary"),
                    new LedgerLine(Instant.parse("2026-10-10T09:00:00Z"), Direction.DEBIT, new BigDecimal("200.0000"),
                            new BigDecimal("800.0000"), "TRANSFER", "rent, \"flat 2\""),
                    new LedgerLine(Instant.parse("2026-10-11T09:00:00Z"), Direction.DEBIT, new BigDecimal("1.0000"),
                            new BigDecimal("799.0000"), "TRANSFER", null)));

            Path file = reportFiles().writeStatement(statement);

            assertThat(file).isEqualTo(outputDir.resolve("statements").resolve("2026-10")
                    .resolve("0b0e7a52-0000-4000-8000-000000000007.csv"));
            List<String> lines = Files.readAllLines(file);
            assertThat(lines).contains(
                    "account,********1236",
                    "period,2026-10",
                    "openingBalance,0.0000",
                    "closingBalance,799.0000",
                    "totalDebits,201.0000",
                    "totalCredits,1000.0000",
                    "2026-10-03T09:00:00Z,DEPOSIT,CREDIT,1000.0000,1000.0000,\"salary\"",
                    "2026-10-10T09:00:00Z,TRANSFER,DEBIT,200.0000,800.0000,\"rent, \"\"flat 2\"\"\"",
                    "2026-10-11T09:00:00Z,TRANSFER,DEBIT,1.0000,799.0000,");
            assertThat(String.join("\n", lines)).doesNotContain("100000001236");
        }

        @Test
        void aFileThatCannotBeWritten_failsLoudly() throws Exception {
            // a DIRECTORY sits where the report file should go
            Files.createDirectories(outputDir.resolve("reports").resolve("recon-2026-11-30.csv"));

            assertThatThrownBy(() -> reportFiles().writeReconciliationReport(LocalDate.of(2026, 11, 30), List.of()))
                    .isInstanceOf(java.io.UncheckedIOException.class).hasMessageContaining("recon-2026-11-30.csv");
        }
    }
}
