package com.ledgerpay.batch.messaging;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jms.JmsException;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ledgerpay.batch.config.BatchJobProperties;
import com.ledgerpay.batch.repository.StatementDao;
import com.ledgerpay.common.logging.MdcKeys;
import com.ledgerpay.common.logging.MdcScope;
import com.ledgerpay.events.JmsHeaders;

import jakarta.jms.TextMessage;

/**
 * Sends the StatementGenerated events waiting in OUTBOX_EVENTS to ActiveMQ. The same pattern as
 * the outbox publisher of payment-service, written with JdbcTemplate instead of JPA.
 *
 * <p>Delivery is "at least once": if the application stops after the broker accepted a message
 * but before the row is marked PUBLISHED, the row is sent again later. notification-service
 * recognises the repeated event by its ID.
 *
 * <p>The JMS send happens inside the database transaction on purpose (a documented exception to
 * "no remote calls in a transaction"): the row locks of {@code FOR UPDATE SKIP LOCKED} only last
 * as long as the transaction, and they are what keeps a second publisher from sending the same
 * rows. Only outbox rows are locked, and nothing else waits for them.
 */
@Service
public class StatementOutboxPublisher {

    /** How many events a batch looked at, and how many of them reached the broker. */
    public record Result(int found, int published) {
    }

    private record OutboxRow(long id, String eventId, String eventType, String destination, String payload,
                             String correlationId, LocalDateTime occurredAt, int attempts) {
    }

    private static final Logger log = LoggerFactory.getLogger(StatementOutboxPublisher.class);

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate namedJdbc;
    private final JmsTemplate jmsTemplate;
    private final StatementDao statements;
    private final BatchJobProperties properties;
    private final Clock clock;

    public StatementOutboxPublisher(JdbcTemplate jdbc, JmsTemplate jmsTemplate, StatementDao statements,
                                    BatchJobProperties properties, Clock clock) {
        this.jdbc = jdbc;
        this.namedJdbc = new NamedParameterJdbcTemplate(jdbc);
        this.jmsTemplate = jmsTemplate;
        this.statements = statements;
        this.properties = properties;
        this.clock = clock;
    }

    /** Publishes one batch of NEW events, oldest first. */
    @Transactional
    public Result publishBatch() {
        // Step 1: which rows? (Oracle does not allow a row limit together with FOR UPDATE.)
        List<Long> ids = jdbc.queryForList(
                "SELECT ID FROM OUTBOX_EVENTS WHERE STATUS = 'NEW' ORDER BY CREATED_AT, ID FETCH FIRST ? ROWS ONLY",
                Long.class, properties.outboxBatchSize());
        if (ids.isEmpty()) {
            return new Result(0, 0);
        }
        // Step 2: lock them. SKIP LOCKED = leave out rows another publisher holds, instead of waiting.
        List<OutboxRow> rows = namedJdbc.query("""
                SELECT ID, EVENT_ID, EVENT_TYPE, DESTINATION, PAYLOAD, CORRELATION_ID, OCCURRED_AT, ATTEMPTS
                  FROM OUTBOX_EVENTS
                 WHERE ID IN (:ids) AND STATUS = 'NEW'
                 ORDER BY CREATED_AT, ID
                   FOR UPDATE SKIP LOCKED
                """, Map.of("ids", ids), (rs, rowNum) -> new OutboxRow(rs.getLong("ID"), rs.getString("EVENT_ID"),
                rs.getString("EVENT_TYPE"), rs.getString("DESTINATION"), rs.getString("PAYLOAD"),
                rs.getString("CORRELATION_ID"), rs.getObject("OCCURRED_AT", LocalDateTime.class), rs.getInt("ATTEMPTS")));

        int published = 0;
        for (OutboxRow row : rows) {
            if (send(row)) {
                published++;
            }
        }
        if (published > 0) {
            statements.markPublishedWhereEventWasSent();
        }
        return new Result(rows.size(), published);
    }

    /** Publishes batch after batch until nothing more can be sent. Returns the number of events sent. */
    public int publishAll() {
        int total = 0;
        Result result;
        do {
            result = publishBatch();
            total += result.published();
        } while (result.published() > 0); // stops when the outbox is empty OR the broker refuses everything
        return total;
    }

    private boolean send(OutboxRow row) {
        try (MdcScope ignored = MdcScope.with(MdcKeys.CORRELATION_ID, row.correlationId())
                .and(MdcKeys.EVENT_ID, row.eventId())) {
            try {
                jmsTemplate.send(row.destination(), session -> {
                    TextMessage message = session.createTextMessage(row.payload());
                    // Metadata travels as JMS properties, next to (not inside) the JSON body.
                    message.setStringProperty(JmsHeaders.EVENT_ID, row.eventId());
                    message.setStringProperty(JmsHeaders.EVENT_TYPE, row.eventType());
                    message.setIntProperty(JmsHeaders.EVENT_VERSION, JmsHeaders.CURRENT_EVENT_VERSION);
                    message.setStringProperty(JmsHeaders.OCCURRED_AT, row.occurredAt().toInstant(ZoneOffset.UTC).toString());
                    if (row.correlationId() != null) {
                        message.setStringProperty(JmsHeaders.CORRELATION_ID, row.correlationId());
                    }
                    return message;
                });
                jdbc.update("UPDATE OUTBOX_EVENTS SET STATUS = 'PUBLISHED', PUBLISHED_AT = ? WHERE ID = ?",
                        LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC), row.id());
                log.info("Published {} to {}", row.eventType(), row.destination());
                return true;
            } catch (JmsException e) {
                // The broker is down or refused the message. Keep the row; a later run tries again.
                int attempts = row.attempts() + 1;
                String status = attempts >= properties.outboxMaxAttempts() ? "FAILED" : "NEW";
                jdbc.update("UPDATE OUTBOX_EVENTS SET ATTEMPTS = ?, STATUS = ? WHERE ID = ?", attempts, status, row.id());
                log.warn("Could not publish {} (attempt {}): {}", row.eventType(), attempts, e.getMessage());
                return false;
            }
        }
    }
}
