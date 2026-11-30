package com.ledgerpay.batch.repository;

import java.time.Instant;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.ledgerpay.batch.domain.Statement;

/** Writes STATEMENTS and the outbox rows that announce them. */
@Repository
public class StatementDao {

    private final JdbcTemplate jdbc;

    public StatementDao(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean exists(long accountId, String period) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM STATEMENTS WHERE ACCOUNT_ID = ? AND PERIOD = ?",
                Integer.class, accountId, period);
        return count != null && count > 0;
    }

    /**
     * Insert or update in one statement ("upsert"). Oracle's MERGE says: find the row by
     * account and period; if it is there, update it, otherwise insert it. Running the job a
     * second time for the same month therefore refreshes the rows instead of failing on the
     * unique constraint or creating duplicates.
     *
     * @return the ID of the statement row
     */
    public long upsert(Statement statement, String filePath, Instant now) {
        String period = statement.period().text();
        jdbc.update("""
                MERGE INTO STATEMENTS s
                USING (SELECT ? AS ACCOUNT_ID, ? AS PERIOD FROM DUAL) incoming
                   ON (s.ACCOUNT_ID = incoming.ACCOUNT_ID AND s.PERIOD = incoming.PERIOD)
                 WHEN MATCHED THEN UPDATE SET
                      s.OPENING_BALANCE = ?, s.CLOSING_BALANCE = ?, s.TOTAL_DEBITS = ?, s.TOTAL_CREDITS = ?,
                      s.ENTRY_COUNT = ?, s.FILE_PATH = ?
                 WHEN NOT MATCHED THEN INSERT
                      (ACCOUNT_ID, OWNER_USER_ID, PERIOD, CURRENCY, OPENING_BALANCE, CLOSING_BALANCE,
                       TOTAL_DEBITS, TOTAL_CREDITS, ENTRY_COUNT, FILE_PATH, STATUS, CREATED_AT)
                      VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'GENERATED', ?)
                """,
                statement.account().id(), period,
                // WHEN MATCHED
                statement.openingBalance(), statement.closingBalance(), statement.totalDebits(),
                statement.totalCredits(), statement.entryCount(), filePath,
                // WHEN NOT MATCHED
                statement.account().id(), statement.account().ownerUserId(), period, statement.account().currency(),
                statement.openingBalance(), statement.closingBalance(), statement.totalDebits(),
                statement.totalCredits(), statement.entryCount(), filePath, LedgerDao.utc(now));
        return jdbc.queryForObject("SELECT ID FROM STATEMENTS WHERE ACCOUNT_ID = ? AND PERIOD = ?", Long.class,
                statement.account().id(), period);
    }

    /** Stores an event in the outbox. Called in the same transaction as {@link #upsert}. */
    public void insertOutboxEvent(UUID eventId, long statementId, String eventType, String destination,
                                  String payloadJson, String correlationId, Instant occurredAt) {
        jdbc.update("""
                INSERT INTO OUTBOX_EVENTS (EVENT_ID, AGGREGATE_TYPE, AGGREGATE_ID, EVENT_TYPE, DESTINATION, PAYLOAD,
                                           CORRELATION_ID, STATUS, ATTEMPTS, OCCURRED_AT, CREATED_AT)
                VALUES (?, 'Statement', ?, ?, ?, ?, ?, 'NEW', 0, ?, ?)
                """, eventId.toString(), String.valueOf(statementId), eventType, destination, payloadJson,
                correlationId, LedgerDao.utc(occurredAt), LedgerDao.utc(occurredAt));
    }

    /** A statement is PUBLISHED once the broker has accepted its event. */
    public int markPublishedWhereEventWasSent() {
        return jdbc.update("""
                UPDATE STATEMENTS s SET s.STATUS = 'PUBLISHED'
                 WHERE s.STATUS = 'GENERATED'
                   AND EXISTS (SELECT 1 FROM OUTBOX_EVENTS o
                                WHERE o.AGGREGATE_TYPE = 'Statement'
                                  AND o.AGGREGATE_ID = TO_CHAR(s.ID)
                                  AND o.STATUS = 'PUBLISHED')
                """);
    }
}
