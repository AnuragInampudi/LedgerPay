package com.ledgerpay.batch;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;

import com.ledgerpay.batch.support.IntegrationTestSupport;

/**
 * dailyReconciliationJob against a real Oracle: a healthy ledger, a corrupted balance, an
 * unbalanced journal, and a failed run that is restarted.
 */
@SpringBootTest
class ReconciliationJobIT extends IntegrationTestSupport {

    private static final Path REPORTS = Path.of("target", "batch-output", "reports");

    @Autowired
    @Qualifier("dailyReconciliationJob")
    private Job reconciliationJob;

    private long system;
    private long alice;
    private long bob;

    /** system -1000, alice 750, bob 250 - all booked on 2026-10-05. */
    @BeforeEach
    void aSmallHealthyLedger() {
        Instant created = Instant.parse("2026-10-01T08:00:00Z");
        system = ledger.systemAccount(created);
        alice = ledger.customerAccount(UUID.randomUUID().toString(), created);
        bob = ledger.customerAccount(UUID.randomUUID().toString(), created);
        ledger.transfer(system, alice, "1000.00", Instant.parse("2026-10-05T10:00:00Z"));
        ledger.transfer(alice, bob, "250.00", Instant.parse("2026-10-05T11:00:00Z"));
    }

    private Map<String, Object> runRow(String businessDate) {
        return jdbc.queryForMap("SELECT * FROM RECON_RUNS WHERE BUSINESS_DATE = TO_DATE(?, 'YYYY-MM-DD')", businessDate);
    }

    private static StepExecution step(JobExecution execution, String name) {
        return execution.getStepExecutions().stream()
                .filter(step -> step.getStepName().equals(name)).findFirst().orElseThrow();
    }

    @Test
    @DisplayName("healthy ledger: job COMPLETED, 3 accounts checked, 0 discrepancies, report with only a header")
    void cleanData_reportsNothing() throws Exception {
        JobExecution execution = runToEnd(reconciliationJob, Map.of("businessDate", "2026-10-05"));

        assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        Map<String, Object> run = runRow("2026-10-05");
        assertThat(run.get("STATUS")).isEqualTo("COMPLETED");
        assertThat(((BigDecimal) run.get("ACCOUNTS_CHECKED")).intValue()).isEqualTo(3);
        assertThat(((BigDecimal) run.get("MISMATCHES")).intValue()).isZero();
        assertThat(((BigDecimal) run.get("UNBALANCED_JOURNALS")).intValue()).isZero();
        assertThat(run.get("FINISHED_AT")).isNotNull();

        // chunk size is 2 in tests: 3 accounts = 2 chunks; all 3 were filtered (nothing to write)
        StepExecution reconcile = step(execution, "reconcileBalances");
        assertThat(reconcile.getReadCount()).isEqualTo(3);
        assertThat(reconcile.getFilterCount()).isEqualTo(3);
        assertThat(reconcile.getWriteCount()).isZero();

        assertThat(Files.readAllLines(REPORTS.resolve("recon-2026-10-05.csv"))).hasSize(1);
    }

    @Test
    @DisplayName("a balance changed behind the ledger's back is reported as exactly 1 mismatch")
    void corruptedBalance_isFound() throws Exception {
        ledger.corruptBalance(alice, "5.00");

        JobExecution execution = runToEnd(reconciliationJob, Map.of("businessDate", "2026-10-06"));

        assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(((BigDecimal) runRow("2026-10-06").get("MISMATCHES")).intValue()).isEqualTo(1);
        Map<String, Object> discrepancy = jdbc.queryForMap("SELECT * FROM RECON_DISCREPANCIES");
        assertThat(discrepancy.get("TYPE")).isEqualTo("BALANCE_MISMATCH");
        assertThat(((BigDecimal) discrepancy.get("ACCOUNT_ID")).longValue()).isEqualTo(alice);
        assertThat((BigDecimal) discrepancy.get("STORED_BALANCE")).isEqualByComparingTo("755.00");
        assertThat((BigDecimal) discrepancy.get("LEDGER_BALANCE")).isEqualByComparingTo("750.00");
        assertThat((BigDecimal) discrepancy.get("DIFFERENCE")).isEqualByComparingTo("5.00");

        assertThat(step(execution, "reconcileBalances").getWriteCount()).isEqualTo(1);
        List<String> report = Files.readAllLines(REPORTS.resolve("recon-2026-10-06.csv"));
        assertThat(report).hasSize(2);
        assertThat(report.get(1)).startsWith("BALANCE_MISMATCH," + alice + ",");
    }

    @Test
    @DisplayName("movements booked after the business date do not cause false alarms")
    void entriesAfterTheCutoff_areNotMismatches() throws Exception {
        ledger.transfer(alice, bob, "100.00", Instant.parse("2026-10-09T09:00:00Z"));

        runToEnd(reconciliationJob, Map.of("businessDate", "2026-10-07"));

        assertThat(((BigDecimal) runRow("2026-10-07").get("MISMATCHES")).intValue()).isZero();
    }

    @Test
    @DisplayName("a journal with a credit but no debit is reported as UNBALANCED_JOURNAL")
    void unbalancedJournal_isFound() throws Exception {
        // money from nowhere: bob is credited 7.00 and nobody is debited
        long journal = ledger.transfer(alice, bob, "1.00", Instant.parse("2026-10-05T12:00:00Z"));
        ledger.entry(journal, bob, "CREDIT", new BigDecimal("7.00"), Instant.parse("2026-10-05T12:00:00Z"));

        runToEnd(reconciliationJob, Map.of("businessDate", "2026-10-08"));

        Map<String, Object> run = runRow("2026-10-08");
        assertThat(((BigDecimal) run.get("UNBALANCED_JOURNALS")).intValue()).isEqualTo(1);
        assertThat(((BigDecimal) run.get("MISMATCHES")).intValue()).isZero(); // every balance still matches its entries
        Map<String, Object> discrepancy = jdbc.queryForMap("SELECT * FROM RECON_DISCREPANCIES");
        assertThat(discrepancy.get("TYPE")).isEqualTo("UNBALANCED_JOURNAL");
        assertThat(((BigDecimal) discrepancy.get("JOURNAL_ID")).longValue()).isEqualTo(journal);
        assertThat((BigDecimal) discrepancy.get("DIFFERENCE")).isEqualByComparingTo("7.00");
    }

    @Test
    @DisplayName("restart: a run that failed in its last step continues there; finished steps are not repeated")
    void failedRun_isRestartedWhereItStopped() throws Exception {
        ledger.corruptBalance(bob, "-3.00");
        // Make the LAST step fail: a directory sits where the report file should be written.
        Path blocker = REPORTS.resolve("recon-2026-10-10.csv");
        Files.deleteIfExists(blocker);
        Files.createDirectories(blocker);

        JobExecution failed = runToEnd(reconciliationJob, Map.of("businessDate", "2026-10-10"));

        assertThat(failed.getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(step(failed, "reconcileBalances").getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(step(failed, "finishRun").getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(runRow("2026-10-10").get("STATUS")).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM RECON_DISCREPANCIES", Integer.class)).isEqualTo(1);

        // An operator fixes the cause and restarts the SAME job instance.
        Files.delete(blocker);
        JobExecution restarted = waitForEnd(jobOperator.restart(failed).getId());

        assertThat(restarted.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(restarted.getId()).isNotEqualTo(failed.getId());
        assertThat(restarted.getJobInstanceId()).isEqualTo(failed.getJobInstanceId());
        // Only the failed step ran again. The accounts were not checked a second time.
        assertThat(restarted.getStepExecutions()).extracting(StepExecution::getStepName).containsExactly("finishRun");
        // Still one run row and one discrepancy: nothing was duplicated.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM RECON_RUNS", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM RECON_DISCREPANCIES", Integer.class)).isEqualTo(1);
        Map<String, Object> run = runRow("2026-10-10");
        assertThat(run.get("STATUS")).isEqualTo("COMPLETED");
        assertThat(((BigDecimal) run.get("ACCOUNTS_CHECKED")).intValue()).isEqualTo(3);
        assertThat(((BigDecimal) run.get("MISMATCHES")).intValue()).isEqualTo(1);
        assertThat(Files.readAllLines(blocker)).hasSize(2);
    }
}
