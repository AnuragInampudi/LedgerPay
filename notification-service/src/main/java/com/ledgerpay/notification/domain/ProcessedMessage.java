package com.ledgerpay.notification.domain;

import java.time.Instant;
import java.util.UUID;

import org.springframework.data.domain.Persistable;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;

/**
 * "This event has been handled." The event ID is the primary key, so the database refuses a
 * second row for the same event - that refusal is the idempotent consumer.
 *
 * <p>Why {@link Persistable}: the ID is assigned by us, not generated. For such an entity Spring
 * Data's {@code save()} cannot tell new from existing; it would first SELECT and then quietly
 * UPDATE the existing row - and the duplicate would never be noticed. Answering
 * {@code isNew() = true} makes {@code save()} always INSERT, so a duplicate fails on the primary key.
 */
@Entity
@Table(name = "PROCESSED_MESSAGES")
public class ProcessedMessage implements Persistable<String> {

    @Id
    @Column(name = "EVENT_ID", nullable = false, updatable = false, length = 36)
    private String eventId;

    @Column(name = "CONSUMER", nullable = false, updatable = false, length = 100)
    private String consumer;

    @Column(name = "PROCESSED_AT", nullable = false, updatable = false)
    private Instant processedAt;

    /** Required by JPA. */
    protected ProcessedMessage() {
    }

    public ProcessedMessage(UUID eventId, String consumer, Instant processedAt) {
        this.eventId = eventId.toString();
        this.consumer = consumer;
        this.processedAt = processedAt;
    }

    @Override
    public String getId() {
        return eventId;
    }

    /** Always an INSERT. {@code @Transient}: not a database column. */
    @Override
    @Transient
    public boolean isNew() {
        return true;
    }

    public String getConsumer() {
        return consumer;
    }

    public Instant getProcessedAt() {
        return processedAt;
    }
}
