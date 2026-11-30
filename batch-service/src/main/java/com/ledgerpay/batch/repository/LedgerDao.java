package com.ledgerpay.batch.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.ledgerpay.batch.config.BatchJobProperties;
import com.ledgerpay.batch.domain.BalanceSnapshot;
import com.ledgerpay.batch.domain.Direction;
import com.ledgerpay.batch.domain.Discrepancy;
import com.ledgerpay.batch.domain.IdRange;
import com.ledgerpay.batch.domain.LedgerLine;

/**
 * Read-only access to the ledger tables of account-service.
 *
 * <p>This is a deliberate exception to "a service only touches its own schema": checking every
 * account through the REST API would take one HTTP call per account. The BATCH database user has
 * SELECT on these three tables and nothing else, so the ledger cannot be changed from here.
 *
 * <p>Plain {@link JdbcTemplate} and SQL: a batch job reads many rows and maps them to small
 * records; an ORM with entities and a persistence context would only add memory and overhead.
 */
@Repository
public class LedgerDao {

    /** credits count plus, debits count minus */
    private static final String SIGNED_AMOUNT = "CASE e.DIRECTION WHEN 'CREDIT' THEN e.AMOUNT ELSE -e.AMOUNT END";

    private final JdbcTemplate jdbc;
    private final String accounts;
    private final String journals;
    private final String entries;

    public LedgerDao(JdbcTemplate jdbc, BatchJobProperties properties) {
        this.jdbc = jdbc;
        // The schema name is validated in BatchJobProperties (letters, digits, underscore only).
        this.accounts = properties.ledgerSchema() + ".ACCOUNTS";
        this.journals = properties.ledgerSchema() + ".JOURNAL_ENTRIES";
        this.entries = properties.ledgerSchema() + ".LEDGER_ENTRIES";
    }

    /** "ACCOUNT.ACCOUNTS" - for the readers, which build their own SQL. */
    public String accountsTable() {
        return accounts;
    }

    /**
     * The stored balance and the two ledger sums of one account, in ONE statement. Oracle
     * answers a single statement from a single point in time, so a payment that commits while
     * the job runs cannot make the three numbers disagree with each other.
     */
    public BalanceSnapshot snapshot(long accountId, Instant cutoff) {
        String sql = """
                SELECT a.BALANCE,
                       (SELECT COALESCE(SUM(%1$s), 0) FROM %2$s e
                         WHERE e.ACCOUNT_ID = a.ID AND e.CREATED_AT < ?)  AS UNTIL_CUTOFF,
                       (SELECT COALESCE(SUM(%1$s), 0) FROM %2$s e
                         WHERE e.ACCOUNT_ID = a.ID AND e.CREATED_AT >= ?) AS AFTER_CUTOFF
                  FROM %3$s a
                 WHERE a.ID = ?
                """.formatted(SIGNED_AMOUNT, entries, accounts);
        return jdbc.queryForObject(sql, (rs, rowNum) -> new BalanceSnapshot(accountId,
                        rs.getBigDecimal("BALANCE"), rs.getBigDecimal("UNTIL_CUTOFF"), rs.getBigDecimal("AFTER_CUTOFF")),
                utc(cutoff), utc(cutoff), accountId);
    }

    /** Journals whose credits and debits do not cancel out. In a healthy ledger: none. */
    public List<Discrepancy> unbalancedJournals(Instant cutoff) {
        String sql = """
                SELECT e.JOURNAL_ID, SUM(%1$s) AS DIFFERENCE
                  FROM %2$s e
                 WHERE e.CREATED_AT < ?
                 GROUP BY e.JOURNAL_ID
                HAVING SUM(%1$s) <> 0
                 ORDER BY e.JOURNAL_ID
                """.formatted(SIGNED_AMOUNT, entries);
        return jdbc.query(sql, (rs, rowNum) ->
                Discrepancy.unbalancedJournal(rs.getLong("JOURNAL_ID"), rs.getBigDecimal("DIFFERENCE")), utc(cutoff));
    }

    /** Smallest and largest ID of the customer accounts; an empty range when there are none. */
    public IdRange customerAccountIdBounds() {
        String sql = "SELECT COALESCE(MIN(ID), 0) AS MIN_ID, COALESCE(MAX(ID), -1) AS MAX_ID FROM " + accounts
                + " WHERE TYPE NOT LIKE 'SYSTEM%'";
        return jdbc.queryForObject(sql, (rs, rowNum) -> new IdRange(rs.getLong("MIN_ID"), rs.getLong("MAX_ID")));
    }

    /** The entries of one account in [from, to), oldest first, with the type and text of their journal. */
    public List<LedgerLine> entries(long accountId, Instant from, Instant to) {
        String sql = """
                SELECT e.CREATED_AT, e.DIRECTION, e.AMOUNT, e.BALANCE_AFTER, j.TYPE, j.DESCRIPTION
                  FROM %s e
                  JOIN %s j ON j.ID = e.JOURNAL_ID
                 WHERE e.ACCOUNT_ID = ? AND e.CREATED_AT >= ? AND e.CREATED_AT < ?
                 ORDER BY e.CREATED_AT, e.ID
                """.formatted(entries, journals);
        return jdbc.query(sql, (rs, rowNum) -> new LedgerLine(
                        rs.getObject("CREATED_AT", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                        Direction.valueOf(rs.getString("DIRECTION")),
                        rs.getBigDecimal("AMOUNT"), rs.getBigDecimal("BALANCE_AFTER"),
                        rs.getString("TYPE"), rs.getString("DESCRIPTION")),
                accountId, utc(from), utc(to));
    }

    /** The balance right before the given instant: the last entry before it, or zero if there is none. */
    public BigDecimal balanceBefore(long accountId, Instant instant) {
        String sql = "SELECT BALANCE_AFTER FROM " + entries + " WHERE ACCOUNT_ID = ? AND CREATED_AT < ?"
                + " ORDER BY CREATED_AT DESC, ID DESC FETCH FIRST 1 ROWS ONLY";
        List<BigDecimal> found = jdbc.query(sql, (rs, rowNum) -> rs.getBigDecimal(1), accountId, utc(instant));
        return found.isEmpty() ? BigDecimal.ZERO : found.getFirst();
    }

    /**
     * The columns are TIMESTAMP (no zone) holding UTC. A LocalDateTime is sent to the driver
     * exactly as it is; a java.sql.Timestamp would be shifted by the time zone of the JVM.
     */
    static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
