package com.ledgerpay.notification.service;

import java.time.Clock;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ledgerpay.common.api.PageResponse;
import com.ledgerpay.notification.domain.EmailMessage;
import com.ledgerpay.notification.domain.Notification;
import com.ledgerpay.notification.domain.ProcessedMessage;
import com.ledgerpay.notification.domain.UserContact;
import com.ledgerpay.notification.repository.NotificationRepository;
import com.ledgerpay.notification.repository.ProcessedMessageRepository;
import com.ledgerpay.notification.repository.UserContactRepository;

/** The database side of notification handling. Every method is one short transaction. */
@Service
public class NotificationRecorder {

    /** A notification as the API shows it. */
    public record NotificationView(String template, String subject, String recipient, String status, String error,
                                   java.time.Instant createdAt) {

        static NotificationView of(Notification notification) {
            return new NotificationView(notification.getTemplate(), notification.getSubject(),
                    notification.getRecipientMasked(), notification.getStatus().name(), notification.getError(),
                    notification.getCreatedAt());
        }
    }

    static final String CONSUMER = "notification-service";

    private final NotificationRepository notifications;
    private final ProcessedMessageRepository processedMessages;
    private final UserContactRepository contacts;
    private final Clock clock;

    public NotificationRecorder(NotificationRepository notifications, ProcessedMessageRepository processedMessages,
                                UserContactRepository contacts, Clock clock) {
        this.notifications = notifications;
        this.processedMessages = processedMessages;
        this.contacts = contacts;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public boolean alreadyProcessed(UUID eventId) {
        return processedMessages.existsById(eventId.toString());
    }

    /**
     * Records "handled" and the history row in ONE transaction: both rows exist or neither does.
     *
     * <p>If the same event was recorded in the meantime (two deliveries racing), the INSERT into
     * PROCESSED_MESSAGES violates the primary key, the transaction rolls back - including the
     * history row - and the caller treats it as "already done".
     */
    @Transactional
    public void recordSent(UUID eventId, UUID userId, EmailMessage email) {
        processedMessages.saveAndFlush(new ProcessedMessage(eventId, CONSUMER, clock.instant()));
        notifications.save(Notification.sent(eventId, userId, email, clock.instant()));
    }

    /**
     * Written on the last delivery attempt, just before the broker moves the message to the
     * dead-letter queue. The event is NOT marked as processed: if someone replays it from the
     * dead-letter queue later, it must be handled.
     */
    @Transactional
    public void recordFailed(UUID eventId, UUID userId, EmailMessage email, String error) {
        notifications.save(Notification.failed(eventId, userId, email, error, clock.instant()));
    }

    /** Insert or update: a repeated UserRegistered event simply writes the same values again. */
    @Transactional
    public void saveContact(UUID userId, String email, String fullName) {
        contacts.save(new UserContact(userId, email, fullName, clock.instant()));
    }

    @Transactional(readOnly = true)
    public Optional<UserContact> contactOf(UUID userId) {
        return contacts.findById(userId.toString());
    }

    @Transactional(readOnly = true)
    public PageResponse<NotificationView> historyOf(UUID userId, int page, int size) {
        return toResponse(notifications.findByUserId(userId, newestFirst(page, size)), page, size);
    }

    @Transactional(readOnly = true)
    public PageResponse<NotificationView> failed(int page, int size) {
        return toResponse(notifications.findByStatus(Notification.Status.FAILED, newestFirst(page, size)), page, size);
    }

    private static PageRequest newestFirst(int page, int size) {
        return PageRequest.of(page, size, Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id")));
    }

    private static PageResponse<NotificationView> toResponse(Page<Notification> result, int page, int size) {
        return PageResponse.of(result.getContent().stream().map(NotificationView::of).toList(), page, size,
                result.getTotalElements());
    }
}
