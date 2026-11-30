package com.ledgerpay.payment.domain;

import java.time.Instant;

import org.springframework.data.annotation.CreatedBy;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import jakarta.persistence.Column;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.Version;

/**
 * Columns every mutable table has: who created the row, when, when it last changed, and a version.
 *
 * <p>{@code @MappedSuperclass} means "not a table of its own; copy these columns into each
 * subclass's table".
 *
 * <p>{@code AuditingEntityListener} is Spring Data's JPA auditing: just before an insert or
 * update it fills the annotated fields. The time comes from the application's {@code Clock} and
 * the user from the security context (see {@code JpaAuditingConfig}).
 *
 * <p>{@code @Version} is optimistic locking. Every UPDATE Hibernate sends ends with
 * {@code WHERE ID = ? AND VERSION = ?} and increments the version. If another transaction changed
 * the row in between, no row matches and Hibernate throws an optimistic-lock exception instead of
 * silently overwriting the other change.
 */
@MappedSuperclass
@EntityListeners(AuditingEntityListener.class)
public abstract class AuditedEntity {

    @CreatedDate
    @Column(name = "CREATED_AT", nullable = false, updatable = false)
    private Instant createdAt;

    @LastModifiedDate
    @Column(name = "UPDATED_AT", nullable = false)
    private Instant updatedAt;

    @CreatedBy
    @Column(name = "CREATED_BY", nullable = false, updatable = false, length = 64)
    private String createdBy;

    @Version
    @Column(name = "VERSION", nullable = false)
    private int version;

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public int getVersion() {
        return version;
    }
}
