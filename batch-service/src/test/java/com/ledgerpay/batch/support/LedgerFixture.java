package com.ledgerpay.batch.support;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Builds a small ledger for a test the way account-service would: every movement is a journal
 * with one DEBIT and one CREDIT entry, and the balances of both accounts are updated with it.
 */
public class LedgerFixture {

    private final JdbcTemplate jdbc;
    private final AtomicLong ids = new AtomicLong(1000);
    private final Map<Long, BigDecimal> balances = new HashMap<>();

    public LedgerFixture(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The account all sandbox deposits come from; its balance goes negative. */
    public long systemAccount(Instant createdAt) {
        return account("SYSTEM_FUNDING", UUID.randomUUID().toString(), createdAt);
    }

    public long customerAccount(String ownerUserId, Instant createdAt) {
        return account("CHECKING", ownerUserId, createdAt);
    }

    private long account(String type, String ownerUserId, Instant createdAt) {
        long id = ids.incrementAndGet();
        jdbc.update("""
                INSERT INTO ACCOUNTS (ID, PUBLIC_ID, ACCOUNT_NUMBER, OWNER_USER_ID, TYPE, CURRENCY, BALANCE, STATUS,
                                      CREATED_AT, UPDATED_AT, CREATED_BY, VERSION)
                VALUES (?, ?, ?, ?, ?, 'USD', 0, 'ACTIVE', ?, ?, 'test', 0)
                """, id, UUID.randomUUID().toString(), String.format("%012d", 100_000_000_000L + id), ownerUserId, type,
                utc(createdAt), utc(createdAt));
        balances.put(id, BigDecimal.ZERO);
        return id;
    }

    /** Moves money: DEBIT on {@code from}, CREDIT on {@code to}. Returns the journal ID. */
    public long transfer(long from, long to, String amount, Instant at) {
        BigDecimal value = new BigDecimal(amount);
        long journalId = ids.incrementAndGet();
        jdbc.update("""
                INSERT INTO JOURNAL_ENTRIES (ID, PUBLIC_ID, REFERENCE, TYPE, DESCRIPTION, CURRENCY, AMOUNT, CREATED_AT, CREATED_BY)
                VALUES (?, ?, ?, 'TRANSFER', 'test movement', 'USD', ?, ?, 'test')
                """, journalId, UUID.randomUUID().toString(), "ref-" + journalId, value, utc(at));
        entry(journalId, from, "DEBIT", value, at);
        entry(journalId, to, "CREDIT", value, at);
        return journalId;
    }

    /** One half of a movement. Public so a test can build a deliberately broken journal. */
    public void entry(long journalId, long accountId, String direction, BigDecimal amount, Instant at) {
        BigDecimal balanceAfter = balances.get(accountId).add("CREDIT".equals(direction) ? amount : amount.negate());
        balances.put(accountId, balanceAfter);
        jdbc.update("""
                INSERT INTO LEDGER_ENTRIES (ID, JOURNAL_ID, ACCOUNT_ID, DIRECTION, AMOUNT, BALANCE_AFTER, CREATED_AT)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, ids.incrementAndGet(), journalId, accountId, direction, amount, balanceAfter, utc(at));
        jdbc.update("UPDATE ACCOUNTS SET BALANCE = ? WHERE ID = ?", balanceAfter, accountId);
    }

    /** Simulates the bug reconciliation exists to find: the stored balance changes without a ledger entry. */
    public void corruptBalance(long accountId, String delta) {
        jdbc.update("UPDATE ACCOUNTS SET BALANCE = BALANCE + ? WHERE ID = ?", new BigDecimal(delta), accountId);
    }

    public String publicIdOf(long accountId) {
        return jdbc.queryForObject("SELECT PUBLIC_ID FROM ACCOUNTS WHERE ID = ?", String.class, accountId);
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
