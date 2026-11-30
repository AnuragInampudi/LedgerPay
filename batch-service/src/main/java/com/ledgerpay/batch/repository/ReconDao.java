package com.ledgerpay.batch.repository;

import java.sql.PreparedStatement;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import com.ledgerpay.batch.domain.Discrepancy;

/** Reads and writes RECON_RUNS and RECON_DISCREPANCIES (this service's own tables). */
@Repository
public class ReconDao {

    /** One row of RECON_RUNS. */
    public record ReconRun(long id, LocalDate businessDate, Instant startedAt, Instant finishedAt,
                           int accountsChecked, int mismatches, int unbalancedJournals, String status) {
    }

    private final JdbcTemplate jdbc;

    public ReconDao(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Inserts a RUNNING run and returns the ID the database generated for it. */
    public long createRun(LocalDate businessDate, Instant startedAt) {
        KeyHolder generatedId = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO RECON_RUNS (BUSINESS_DATE, STARTED_AT, STATUS) VALUES (?, ?, 'RUNNING')",
                    new String[] {"ID"}); // ask the driver to return the generated ID column
            statement.setObject(1, businessDate);
            statement.setObject(2, LedgerDao.utc(startedAt));
            return statement;
        }, generatedId);
        return generatedId.getKey().longValue();
    }

    public void insertDiscrepancies(long runId, List<Discrepancy> discrepancies) {
        jdbc.batchUpdate("""
                INSERT INTO RECON_DISCREPANCIES (RUN_ID, TYPE, ACCOUNT_ID, STORED_BALANCE, LEDGER_BALANCE, JOURNAL_ID, DIFFERENCE)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, discrepancies, discrepancies.size(), (statement, discrepancy) -> {
                    statement.setLong(1, runId);
                    statement.setString(2, discrepancy.type().name());
                    statement.setObject(3, discrepancy.accountId());
                    statement.setBigDecimal(4, discrepancy.storedBalance());
                    statement.setBigDecimal(5, discrepancy.ledgerBalance());
                    statement.setObject(6, discrepancy.journalId());
                    statement.setBigDecimal(7, discrepancy.difference());
                });
    }

    /** Counts what the run found, stores the totals and marks it COMPLETED. */
    public ReconRun finishRun(long runId, long accountsChecked, Instant finishedAt) {
        jdbc.update("""
                UPDATE RECON_RUNS r
                   SET r.STATUS = 'COMPLETED',
                       r.FINISHED_AT = ?,
                       r.ACCOUNTS_CHECKED = ?,
                       r.MISMATCHES = (SELECT COUNT(*) FROM RECON_DISCREPANCIES d
                                        WHERE d.RUN_ID = r.ID AND d.TYPE = 'BALANCE_MISMATCH'),
                       r.UNBALANCED_JOURNALS = (SELECT COUNT(*) FROM RECON_DISCREPANCIES d
                                                 WHERE d.RUN_ID = r.ID AND d.TYPE = 'UNBALANCED_JOURNAL')
                 WHERE r.ID = ?
                """, LedgerDao.utc(finishedAt), accountsChecked, runId);
        return jdbc.queryForObject(SELECT_RUN + " WHERE ID = ?", ReconDao::mapRun, runId);
    }

    public void markFailed(long runId, Instant finishedAt) {
        jdbc.update("UPDATE RECON_RUNS SET STATUS = 'FAILED', FINISHED_AT = ? WHERE ID = ? AND STATUS = 'RUNNING'",
                LedgerDao.utc(finishedAt), runId);
    }

    public List<ReconRun> runsOn(LocalDate businessDate) {
        return jdbc.query(SELECT_RUN + " WHERE BUSINESS_DATE = ? ORDER BY ID DESC", ReconDao::mapRun, businessDate);
    }

    public List<Discrepancy> discrepanciesOf(long runId) {
        return jdbc.query("""
                SELECT TYPE, ACCOUNT_ID, STORED_BALANCE, LEDGER_BALANCE, JOURNAL_ID, DIFFERENCE
                  FROM RECON_DISCREPANCIES WHERE RUN_ID = ? ORDER BY ID
                """, (rs, rowNum) -> new Discrepancy(
                        Discrepancy.Type.valueOf(rs.getString("TYPE")),
                        rs.getObject("ACCOUNT_ID", Long.class),
                        rs.getBigDecimal("STORED_BALANCE"), rs.getBigDecimal("LEDGER_BALANCE"),
                        rs.getObject("JOURNAL_ID", Long.class),
                        rs.getBigDecimal("DIFFERENCE")),
                runId);
    }

    private static final String SELECT_RUN = """
            SELECT ID, BUSINESS_DATE, STARTED_AT, FINISHED_AT, ACCOUNTS_CHECKED, MISMATCHES, UNBALANCED_JOURNALS, STATUS
              FROM RECON_RUNS""";

    private static ReconRun mapRun(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        LocalDateTime finished = rs.getObject("FINISHED_AT", LocalDateTime.class);
        return new ReconRun(rs.getLong("ID"),
                rs.getObject("BUSINESS_DATE", LocalDate.class),
                rs.getObject("STARTED_AT", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                finished == null ? null : finished.toInstant(ZoneOffset.UTC),
                rs.getInt("ACCOUNTS_CHECKED"), rs.getInt("MISMATCHES"), rs.getInt("UNBALANCED_JOURNALS"),
                rs.getString("STATUS"));
    }

}
