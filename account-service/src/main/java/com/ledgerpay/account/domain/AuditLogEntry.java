package com.ledgerpay.account.domain;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;

/**
 * One line of the audit trail: who did what to which thing, and whether it was allowed.
 * Append-only, like the ledger. Details never contain a full account number.
 */
@Entity
@Table(name = "AUDIT_LOG")
public class AuditLogEntry {

    public enum Outcome {
        SUCCESS,
        REJECTED
    }

    public enum Action {
        ACCOUNT_OPENED,
        STATUS_CHANGED,
        DEPOSIT,
        TRANSFER
    }

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "audit_log_seq")
    @SequenceGenerator(name = "audit_log_seq", sequenceName = "AUDIT_LOG_SEQ", allocationSize = 50)
    @Column(name = "ID")
    private Long id;

    @Column(name = "ACTOR_USER_ID", nullable = false, updatable = false, length = 64)
    private String actorUserId;

    @Enumerated(EnumType.STRING)
    @Column(name = "ACTION", nullable = false, updatable = false, length = 50)
    private Action action;

    @Column(name = "ENTITY_TYPE", nullable = false, updatable = false, length = 50)
    private String entityType;

    @Column(name = "ENTITY_ID", nullable = false, updatable = false, length = 64)
    private String entityId;

    @Column(name = "DETAILS", updatable = false, length = 1000)
    private String details;

    @Enumerated(EnumType.STRING)
    @Column(name = "OUTCOME", nullable = false, updatable = false, length = 10)
    private Outcome outcome;

    @Column(name = "CORRELATION_ID", updatable = false, length = 64)
    private String correlationId;

    @Column(name = "CREATED_AT", nullable = false, updatable = false)
    private Instant createdAt;

    /** Required by JPA. */
    protected AuditLogEntry() {
    }

    public AuditLogEntry(String actorUserId, Action action, String entityType, String entityId, String details,
                         Outcome outcome, String correlationId, Instant createdAt) {
        this.actorUserId = actorUserId;
        this.action = action;
        this.entityType = entityType;
        this.entityId = entityId;
        this.details = details;
        this.outcome = outcome;
        this.correlationId = correlationId;
        this.createdAt = createdAt;
    }

    public Long getId() {
        return id;
    }

    public String getActorUserId() {
        return actorUserId;
    }

    public Action getAction() {
        return action;
    }

    public String getEntityType() {
        return entityType;
    }

    public String getEntityId() {
        return entityId;
    }

    public String getDetails() {
        return details;
    }

    public Outcome getOutcome() {
        return outcome;
    }

    public String getCorrelationId() {
        return correlationId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
