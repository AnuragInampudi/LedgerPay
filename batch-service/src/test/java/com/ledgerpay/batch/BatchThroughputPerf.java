package com.ledgerpay.batch;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Map;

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
 * A MEASUREMENT, not a regression test: how fast are the two jobs on a ledger of 100,000 entries?
 *
 * <p>The class name ends in neither "Test" nor "IT", so the normal build never runs it. Run it
 * on purpose (it needs Docker for the Oracle container):
 * <pre>
 *   ./mvnw -B -ntp -pl batch-service -am verify -Pit -Djacoco.skip=true \
 *          -Dtest=None -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=BatchThroughputPerf
 * </pre>
 * The numbers are printed to the console. They describe one laptop and a database in a container.
 *
 * <p>The data: 2,000 customer accounts and one system account; 50,000 journals of 1.00, each a
 * DEBIT on the system account and a CREDIT on a customer account = 100,000 ledger entries, all
 * on 2026-10-05. Every customer ends with 25.00. One balance is then corrupted on purpose.
 */
@SpringBootTest(properties = {
    // the production chunk sizes, not the tiny ones of the other tests
    "ledgerpay.batch.reconciliation-chunk=500",
    "ledgerpay.batch.statement-chunk=100",
    "ledgerpay.batch.output-dir=target/batch-output-perf"
})
class BatchThroughputPerf extends IntegrationTestSupport {

    private static final int ACCOUNTS = 2_000;
    private static final int JOURNALS = 50_000;

    @Autowired
    @Qualifier("dailyReconciliationJob")
    private Job reconciliationJob;
    @Autowired
    @Qualifier("monthlyStatementJob")
    private Job statementJob;

    /** Lets the database generate the rows itself (CONNECT BY LEVEL makes N rows): seconds instead of minutes. */
    private void seedLedger() {
        jdbc.update("""
                INSERT INTO ACCOUNTS (ID, PUBLIC_ID, ACCOUNT_NUMBER, OWNER_USER_ID, TYPE, CURRENCY, BALANCE, STATUS,
                                      CREATED_AT, UPDATED_AT, CREATED_BY, VERSION)
                VALUES (1, '00000000-0000-4000-8000-000000000000', '100000000000', '00000000-0000-4000-9000-000000000000',
                        'SYSTEM_FUNDING', 'USD', ?, 'ACTIVE', TIMESTAMP '2026-09-01 00:00:00', TIMESTAMP '2026-09-01 00:00:00', 'perf', 0)
                """, -JOURNALS);
        jdbc.update("""
                INSERT INTO ACCOUNTS (ID, PUBLIC_ID, ACCOUNT_NUMBER, OWNER_USER_ID, TYPE, CURRENCY, BALANCE, STATUS,
                                      CREATED_AT, UPDATED_AT, CREATED_BY, VERSION)
                SELECT 1000 + LEVEL,
                       '00000000-0000-4000-8000-' || LPAD(LEVEL, 12, '0'),
                       TO_CHAR(200000000000 + LEVEL),
                       '00000000-0000-4000-9000-' || LPAD(LEVEL, 12, '0'),
                       'CHECKING', 'USD', ?, 'ACTIVE',
                       TIMESTAMP '2026-09-01 00:00:00', TIMESTAMP '2026-09-01 00:00:00', 'perf', 0
                  FROM DUAL CONNECT BY LEVEL <= ?
                """, JOURNALS / ACCOUNTS, ACCOUNTS);
        jdbc.update("""
                INSERT INTO JOURNAL_ENTRIES (ID, PUBLIC_ID, REFERENCE, TYPE, DESCRIPTION, CURRENCY, AMOUNT, CREATED_AT, CREATED_BY)
                SELECT 100000 + LEVEL, '11111111-0000-4000-8000-' || LPAD(LEVEL, 12, '0'), 'perf-' || LEVEL,
                       'DEPOSIT', 'perf deposit', 'USD', 1,
                       TIMESTAMP '2026-10-05 00:00:00' + NUMTODSINTERVAL(LEVEL, 'SECOND'), 'perf'
                  FROM DUAL CONNECT BY LEVEL <= ?
                """, JOURNALS);
        // the DEBIT half of every journal: the system account pays
        jdbc.update("""
                INSERT INTO LEDGER_ENTRIES (ID, JOURNAL_ID, ACCOUNT_ID, DIRECTION, AMOUNT, BALANCE_AFTER, CREATED_AT)
                SELECT 200000 + LEVEL, 100000 + LEVEL, 1, 'DEBIT', 1, -LEVEL,
                       TIMESTAMP '2026-10-05 00:00:00' + NUMTODSINTERVAL(LEVEL, 'SECOND')
                  FROM DUAL CONNECT BY LEVEL <= ?
                """, JOURNALS);
        // the CREDIT half: customer accounts in turn, so each gets JOURNALS / ACCOUNTS entries
        jdbc.update("""
                INSERT INTO LEDGER_ENTRIES (ID, JOURNAL_ID, ACCOUNT_ID, DIRECTION, AMOUNT, BALANCE_AFTER, CREATED_AT)
                SELECT 300000 + LEVEL, 100000 + LEVEL, 1001 + MOD(LEVEL - 1, ?), 'CREDIT', 1, CEIL(LEVEL / ?),
                       TIMESTAMP '2026-10-05 00:00:00' + NUMTODSINTERVAL(LEVEL, 'SECOND')
                  FROM DUAL CONNECT BY LEVEL <= ?
                """, ACCOUNTS, ACCOUNTS, JOURNALS);
        // so that Oracle's optimizer knows how big the tables are (a real database gathers this by itself)
        jdbc.execute("BEGIN DBMS_STATS.GATHER_SCHEMA_STATS(USER); END;");
    }

    private static StepExecution step(JobExecution execution, String name) {
        return execution.getStepExecutions().stream()
                .filter(step -> step.getStepName().equals(name)).findFirst().orElseThrow();
    }

    private static double seconds(StepExecution step) {
        return Duration.between(step.getStartTime(), step.getEndTime()).toMillis() / 1000.0;
    }

    private static double seconds(JobExecution job) {
        return Duration.between(job.getStartTime(), job.getEndTime()).toMillis() / 1000.0;
    }

    @Test
    @DisplayName("reconciliation and statements on 100,000 ledger entries")
    void measure() throws Exception {
        seedLedger();
        int entries = jdbc.queryForObject("SELECT COUNT(*) FROM LEDGER_ENTRIES", Integer.class);
        assertThat(entries).isEqualTo(2 * JOURNALS);
        ledger.corruptBalance(1500, "0.01"); // one cent, on one of 2,001 accounts

        // ---- reconciliation ----------------------------------------------------------
        JobExecution recon = runToEnd(reconciliationJob, Map.of("businessDate", "2026-10-05"));
        assertThat(recon.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        StepExecution balances = step(recon, "reconcileBalances");
        assertThat(balances.getReadCount()).isEqualTo(ACCOUNTS + 1);
        assertThat(jdbc.queryForObject("SELECT MISMATCHES FROM RECON_RUNS", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT UNBALANCED_JOURNALS FROM RECON_RUNS", Integer.class)).isZero();

        // ---- statements --------------------------------------------------------------
        JobExecution statements = runToEnd(statementJob, Map.of("period", "2026-10"));
        assertThat(statements.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM STATEMENTS", Integer.class)).isEqualTo(ACCOUNTS);
        assertThat(jdbc.queryForObject("SELECT SUM(ENTRY_COUNT) FROM STATEMENTS", Integer.class)).isEqualTo(JOURNALS);
        long partitions = statements.getStepExecutions().stream()
                .filter(step -> step.getStepName().startsWith("statementWorker:partition")).count();

        double balanceSeconds = seconds(balances);
        System.out.println();
        System.out.println("==== BatchThroughputPerf ====");
        System.out.printf("Ledger: %,d accounts, %,d journals, %,d ledger entries%n", ACCOUNTS + 1, JOURNALS, entries);
        System.out.printf("Reconciliation job total:      %.1f s%n", seconds(recon));
        System.out.printf("  step reconcileBalances:      %.1f s  = %,.0f accounts/s, %,.0f ledger entries/s (chunk 500, %d commits)%n",
                balanceSeconds, (ACCOUNTS + 1) / balanceSeconds, entries / balanceSeconds, balances.getCommitCount());
        System.out.printf("  step checkJournals:          %.1f s  (%,d journals)%n", seconds(step(recon, "checkJournals")), JOURNALS);
        System.out.printf("  found: 1 corrupted balance (0.01) among %,d accounts%n", ACCOUNTS + 1);
        System.out.printf("Statement job total:           %.1f s  for %,d statements = %,.0f statements/s (%d partitions, chunk 100)%n",
                seconds(statements), ACCOUNTS, ACCOUNTS / seconds(statements), partitions);
        System.out.println("=============================");
    }
}
