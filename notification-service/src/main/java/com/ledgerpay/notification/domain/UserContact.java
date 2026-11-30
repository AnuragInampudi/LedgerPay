package com.ledgerpay.notification.domain;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * This service's own copy of how to reach a user, taken from the {@code UserRegistered} event.
 *
 * <p>Duplicating the data is deliberate. If notification-service asked auth-service for the
 * address each time, it could not send anything while auth-service is down. With a local copy
 * the two services are independent at runtime; the price is that the copy can be slightly
 * behind ("eventual consistency").
 */
@Entity
@Table(name = "USER_CONTACTS")
public class UserContact {

    @Id
    @Column(name = "USER_ID", nullable = false, updatable = false, length = 36)
    private String userId;

    @Column(name = "EMAIL", nullable = false, length = 320)
    private String email;

    @Column(name = "FULL_NAME", nullable = false, length = 200)
    private String fullName;

    @Column(name = "UPDATED_AT", nullable = false)
    private Instant updatedAt;

    /** Required by JPA. */
    protected UserContact() {
    }

    public UserContact(UUID userId, String email, String fullName, Instant updatedAt) {
        this.userId = userId.toString();
        this.email = email;
        this.fullName = fullName;
        this.updatedAt = updatedAt;
    }

    public String getUserId() {
        return userId;
    }

    public String getEmail() {
        return email;
    }

    public String getFullName() {
        return fullName;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
