package com.ledgerpay.notification.domain;

import java.time.Instant;
import java.util.UUID;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.ledgerpay.common.logging.Masking;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;

/** One line of notification history: an e-mail that was sent, or one that could not be. Never updated. */
@Entity
@Table(name = "NOTIFICATIONS")
public class Notification {

    public enum Status {
        SENT,
        /** All delivery attempts failed; the event went to the dead-letter queue. */
        FAILED
    }

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "notifications_seq")
    @SequenceGenerator(name = "notifications_seq", sequenceName = "NOTIFICATIONS_SEQ", allocationSize = 50)
    @Column(name = "ID")
    private Long id;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "EVENT_ID", nullable = false, updatable = false, length = 36)
    private UUID eventId;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "USER_ID", nullable = false, updatable = false, length = 36)
    private UUID userId;

    @Column(name = "CHANNEL", nullable = false, updatable = false, length = 20)
    private String channel;

    @Column(name = "TEMPLATE", nullable = false, updatable = false, length = 50)
    private String template;

    @Column(name = "RECIPIENT_MASKED", nullable = false, updatable = false, length = 320)
    private String recipientMasked;

    @Column(name = "SUBJECT", nullable = false, updatable = false, length = 200)
    private String subject;

    @Enumerated(EnumType.STRING)
    @Column(name = "STATUS", nullable = false, updatable = false, length = 20)
    private Status status;

    @Column(name = "ERROR", updatable = false, length = 500)
    private String error;

    @Column(name = "CREATED_AT", nullable = false, updatable = false)
    private Instant createdAt;

    /** Required by JPA. */
    protected Notification() {
    }

    private Notification(UUID eventId, UUID userId, EmailMessage email, Status status, String error, Instant now) {
        this.eventId = eventId;
        this.userId = userId;
        this.channel = "EMAIL";
        this.template = email.template();
        // the full address is not kept: the history only needs to be recognisable to its owner
        this.recipientMasked = Masking.email(email.to());
        this.subject = email.subject();
        this.status = status;
        this.error = error == null || error.length() <= 500 ? error : error.substring(0, 500);
        this.createdAt = now;
    }

    public static Notification sent(UUID eventId, UUID userId, EmailMessage email, Instant now) {
        return new Notification(eventId, userId, email, Status.SENT, null, now);
    }

    public static Notification failed(UUID eventId, UUID userId, EmailMessage email, String error, Instant now) {
        return new Notification(eventId, userId, email, Status.FAILED, error, now);
    }

    public Long getId() {
        return id;
    }

    public UUID getEventId() {
        return eventId;
    }

    public UUID getUserId() {
        return userId;
    }

    public String getChannel() {
        return channel;
    }

    public String getTemplate() {
        return template;
    }

    public String getRecipientMasked() {
        return recipientMasked;
    }

    public String getSubject() {
        return subject;
    }

    public Status getStatus() {
        return status;
    }

    public String getError() {
        return error;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
