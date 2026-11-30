package com.ledgerpay.notification.service;

import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import com.ledgerpay.events.LedgerPayEvent;
import com.ledgerpay.events.PaymentCompleted;
import com.ledgerpay.events.PaymentFailed;
import com.ledgerpay.events.StatementGenerated;
import com.ledgerpay.events.UserRegistered;
import com.ledgerpay.notification.config.NotificationProperties;
import com.ledgerpay.notification.domain.EmailMessage;
import com.ledgerpay.notification.domain.EmailTemplates;
import com.ledgerpay.notification.domain.TransientNotificationException;
import com.ledgerpay.notification.domain.UserContact;

/**
 * Handles one event: who gets which e-mail, send it, remember that it was done.
 *
 * <h2>Idempotent consumer</h2>
 * The broker promises "at least once", not "exactly once": after a crash, a lost acknowledgement
 * or a redelivery, the SAME event arrives again. Handling must therefore be safe to repeat.
 * <ol>
 *   <li>Before doing anything: is this event ID in PROCESSED_MESSAGES? Then skip.</li>
 *   <li>After sending: insert the event ID and the history row in one transaction. Its primary
 *       key is the real guarantee - if a second delivery slipped past step 1, its insert fails
 *       and nothing is recorded twice.</li>
 * </ol>
 *
 * <h2>Order: send first, record second</h2>
 * Sending mail is a remote call and stays outside any database transaction. If the process dies
 * between "sent" and "recorded", the event is delivered again and the mail goes out twice. The
 * other order (record, then send) could mark an event as done whose mail was never sent. A rare
 * duplicate mail is the smaller evil; a silently missing one is not acceptable.
 */
@Service
public class NotificationHandler {

    /** The address an e-mail goes to, the user it belongs to, and the text. */
    private record Delivery(UUID userId, EmailMessage email) {
    }

    private static final Logger log = LoggerFactory.getLogger(NotificationHandler.class);

    private final NotificationRecorder recorder;
    private final EmailSender emailSender;
    private final NotificationProperties properties;

    public NotificationHandler(NotificationRecorder recorder, EmailSender emailSender, NotificationProperties properties) {
        this.recorder = recorder;
        this.emailSender = emailSender;
        this.properties = properties;
    }

    /**
     * @param deliveryCount how many times the broker has delivered this message, starting at 1
     * @throws TransientNotificationException to ask the broker to deliver the message again
     */
    public void handle(LedgerPayEvent event, int deliveryCount) {
        if (recorder.alreadyProcessed(event.eventId())) {
            log.info("Event {} was already processed; skipping", event.eventId());
            return;
        }

        Delivery delivery = prepare(event);

        try {
            emailSender.send(delivery.email());
        } catch (TransientNotificationException sendFailed) {
            if (isLastAttempt(deliveryCount)) {
                // After this attempt the broker gives up and moves the message to the dead-letter queue.
                log.error("Giving up on event {} after {} deliveries", event.eventId(), deliveryCount);
                recorder.recordFailed(event.eventId(), delivery.userId(), delivery.email(), sendFailed.getMessage());
            }
            throw sendFailed;
        }

        try {
            recorder.recordSent(event.eventId(), delivery.userId(), delivery.email());
        } catch (DataIntegrityViolationException alreadyRecorded) {
            log.info("Event {} was recorded by a concurrent delivery; nothing more to do", event.eventId());
        }
    }

    /**
     * Decides recipient and text. A pattern-matching switch over the sealed event type: there is
     * no default branch, so a new event type cannot be forgotten here - the code would not compile.
     */
    private Delivery prepare(LedgerPayEvent event) {
        return switch (event) {
            case UserRegistered registered -> {
                // keep the contact details first: later payment events need them
                recorder.saveContact(registered.userId(), registered.email(), registered.fullName());
                yield new Delivery(registered.userId(), EmailTemplates.welcome(registered));
            }
            case PaymentCompleted completed -> new Delivery(completed.payerUserId(),
                    EmailTemplates.paymentCompleted(completed, contactOf(completed.payerUserId())));
            case PaymentFailed failed -> new Delivery(failed.payerUserId(),
                    EmailTemplates.paymentFailed(failed, contactOf(failed.payerUserId())));
            case StatementGenerated statement -> new Delivery(statement.ownerUserId(),
                    EmailTemplates.statementGenerated(statement, contactOf(statement.ownerUserId())));
        };
    }

    /**
     * The contact comes from an earlier UserRegistered event on another queue. Queues are
     * independent, so a payment event can overtake it. That is temporary: try again later.
     */
    private UserContact contactOf(UUID userId) {
        return recorder.contactOf(userId).orElseThrow(() ->
                new TransientNotificationException("No contact details yet for user " + userId));
    }

    private boolean isLastAttempt(int deliveryCount) {
        return deliveryCount > properties.maxRedeliveries();
    }
}
