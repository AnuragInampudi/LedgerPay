package com.ledgerpay.payment.messaging;

import java.time.Instant;
import java.util.UUID;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;

/**
 * One event waiting in the outbox table to be sent to JMS.
 *
 * <p>The problem it solves ("dual write"): completing a payment must (1) update a database row and
 * (2) send a message. Those are two systems. If we send first and the database commit then
 * fails, we announced a payment that was never completed. If we commit first and the send then fails,
 * the event is lost. There is no ordering of the two calls that is safe.
 *
 * <p>The outbox removes the second system from the transaction: the event is stored as a row in
 * the SAME database transaction as the payment change. Either both are committed or neither is. A
 * background job ({@link OutboxPublisher}) sends the stored events afterwards and retries until
 * the broker has them.
 */
@Entity
@Table(name = "OUTBOX_EVENTS")
public class OutboxEvent {

    public enum Status {
        /** Stored, not yet sent. */
        NEW,
        /** The broker accepted it. */
        PUBLISHED,
        /** Given up after too many attempts; needs a human. */
        FAILED
    }

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "outbox_events_seq")
    @SequenceGenerator(name = "outbox_events_seq", sequenceName = "OUTBOX_EVENTS_SEQ", allocationSize = 50)
    @Column(name = "ID")
    private Long id;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "EVENT_ID", nullable = false, updatable = false, length = 36)
    private UUID eventId;

    /** What kind of thing the event is about ("Payment") and which one - useful when investigating. */
    @Column(name = "AGGREGATE_TYPE", nullable = false, updatable = false, length = 50)
    private String aggregateType;

    @Column(name = "AGGREGATE_ID", nullable = false, updatable = false, length = 64)
    private String aggregateId;

    @Column(name = "EVENT_TYPE", nullable = false, updatable = false, length = 100)
    private String eventType;

    /** The JMS queue to send to. */
    @Column(name = "DESTINATION", nullable = false, updatable = false, length = 100)
    private String destination;

    /** The event as JSON, exactly as it will be sent. */
    @Lob
    @Column(name = "PAYLOAD", nullable = false, updatable = false)
    private String payload;

    @Column(name = "CORRELATION_ID", updatable = false, length = 64)
    private String correlationId;

    @Enumerated(EnumType.STRING)
    @Column(name = "STATUS", nullable = false, length = 20)
    private Status status;

    @Column(name = "ATTEMPTS", nullable = false)
    private int attempts;

    @Column(name = "OCCURRED_AT", nullable = false, updatable = false)
    private Instant occurredAt;

    @Column(name = "CREATED_AT", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "PUBLISHED_AT")
    private Instant publishedAt;

    /** Required by JPA. */
    protected OutboxEvent() {
    }

    public OutboxEvent(UUID eventId, String aggregateType, String aggregateId, String eventType, String destination,
                       String payload, String correlationId, Instant occurredAt, Instant createdAt) {
        this.eventId = eventId;
        this.aggregateType = aggregateType;
        this.aggregateId = aggregateId;
        this.eventType = eventType;
        this.destination = destination;
        this.payload = payload;
        this.correlationId = correlationId;
        this.occurredAt = occurredAt;
        this.createdAt = createdAt;
        this.status = Status.NEW;
    }

    public void markPublished(Instant now) {
        this.status = Status.PUBLISHED;
        this.publishedAt = now;
    }

    /** Counts a failed send. After {@code maxAttempts} the event is parked as FAILED. */
    public void markSendFailed(int maxAttempts) {
        this.attempts++;
        if (this.attempts >= maxAttempts) {
            this.status = Status.FAILED;
        }
    }

    public Long getId() {
        return id;
    }

    public UUID getEventId() {
        return eventId;
    }

    public String getAggregateType() {
        return aggregateType;
    }

    public String getAggregateId() {
        return aggregateId;
    }

    public String getEventType() {
        return eventType;
    }

    public String getDestination() {
        return destination;
    }

    public String getPayload() {
        return payload;
    }

    public String getCorrelationId() {
        return correlationId;
    }

    public Status getStatus() {
        return status;
    }

    public int getAttempts() {
        return attempts;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getPublishedAt() {
        return publishedAt;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof OutboxEvent that && eventId != null && eventId.equals(that.getEventId());
    }

    @Override
    public int hashCode() {
        return eventId == null ? 0 : eventId.hashCode();
    }
}
