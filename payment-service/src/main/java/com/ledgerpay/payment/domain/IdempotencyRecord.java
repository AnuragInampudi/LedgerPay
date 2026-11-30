package com.ledgerpay.payment.domain;

import java.time.Duration;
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
 * What we remember about one Idempotency-Key of one customer: which request it belonged to
 * (the hash) and, once finished, the exact response that was sent - so a retry gets the very
 * same answer without anything being done twice.
 */
@Entity
@Table(name = "IDEMPOTENCY_KEYS")
public class IdempotencyRecord {

    public enum Status {
        /** The first request with this key is still being worked on. */
        IN_PROGRESS,
        /** Finished; the response is stored. */
        COMPLETED
    }

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "idempotency_keys_seq")
    @SequenceGenerator(name = "idempotency_keys_seq", sequenceName = "IDEMPOTENCY_KEYS_SEQ", allocationSize = 50)
    @Column(name = "ID")
    private Long id;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "IDEMPOTENCY_KEY", nullable = false, updatable = false, length = 36)
    private UUID idempotencyKey;

    /** Keys are per user: two customers may happen to send the same key without clashing. */
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "USER_ID", nullable = false, updatable = false, length = 36)
    private UUID userId;

    @Column(name = "REQUEST_HASH", nullable = false, updatable = false, length = 64)
    private String requestHash;

    @Enumerated(EnumType.STRING)
    @Column(name = "STATUS", nullable = false, length = 20)
    private Status status;

    @Column(name = "RESPONSE_STATUS")
    private Integer responseStatus;

    @Lob
    @Column(name = "RESPONSE_BODY")
    private String responseBody;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "PAYMENT_ID", length = 36)
    private UUID paymentId;

    @Column(name = "CREATED_AT", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "EXPIRES_AT", nullable = false, updatable = false)
    private Instant expiresAt;

    /** Required by JPA. */
    protected IdempotencyRecord() {
    }

    public static IdempotencyRecord start(UUID userId, UUID idempotencyKey, String requestHash, Instant now,
                                          Duration timeToLive) {
        IdempotencyRecord record = new IdempotencyRecord();
        record.userId = userId;
        record.idempotencyKey = idempotencyKey;
        record.requestHash = requestHash;
        record.status = Status.IN_PROGRESS;
        record.createdAt = now;
        record.expiresAt = now.plus(timeToLive);
        return record;
    }

    public void complete(int httpStatus, String body, UUID paymentId) {
        this.status = Status.COMPLETED;
        this.responseStatus = httpStatus;
        this.responseBody = body;
        this.paymentId = paymentId;
    }

    public boolean matches(String otherRequestHash) {
        return requestHash.equals(otherRequestHash);
    }

    public boolean isCompleted() {
        return status == Status.COMPLETED;
    }

    public Long getId() {
        return id;
    }

    public UUID getIdempotencyKey() {
        return idempotencyKey;
    }

    public UUID getUserId() {
        return userId;
    }

    public Integer getResponseStatus() {
        return responseStatus;
    }

    public String getResponseBody() {
        return responseBody;
    }

    public UUID getPaymentId() {
        return paymentId;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }
}
