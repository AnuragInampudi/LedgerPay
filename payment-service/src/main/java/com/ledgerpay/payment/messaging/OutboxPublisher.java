package com.ledgerpay.payment.messaging;

import java.time.Clock;
import java.util.Comparator;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.jms.JmsException;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ledgerpay.payment.config.PaymentProperties.OutboxProperties;
import com.ledgerpay.payment.repository.OutboxEventRepository;
import com.ledgerpay.common.logging.MdcKeys;
import com.ledgerpay.common.logging.MdcScope;
import com.ledgerpay.events.JmsHeaders;

import jakarta.jms.TextMessage;

/**
 * Sends the events stored in the outbox to ActiveMQ.
 *
 * <p><strong>Delivery guarantee: at least once.</strong> If the application dies after the broker
 * accepted a message but before the row is marked PUBLISHED, the row is still NEW and is sent
 * again after restart. So a consumer can receive the same event twice and must recognise it by
 * {@code eventId} (the "idempotent consumer" in notification-service). "Exactly once" does not
 * exist across two systems; "at least once + idempotent consumer" is how it is achieved in practice.
 *
 * <p><strong>A documented exception to "no remote calls inside a database transaction".</strong>
 * The JMS send happens inside this transaction because the row locks taken with
 * {@code FOR UPDATE SKIP LOCKED} only last as long as the transaction, and they are what stops a
 * second publisher from sending the same events. The rule exists to avoid holding locks on
 * business rows while waiting for a slow service; here only outbox rows are locked, which no
 * user request ever touches, and the batch is small.
 */
@Service
public class OutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);

    private final OutboxEventRepository repository;
    private final JmsTemplate jmsTemplate;
    private final OutboxProperties properties;
    private final Clock clock;

    public OutboxPublisher(OutboxEventRepository repository, JmsTemplate jmsTemplate,
                           OutboxProperties properties, Clock clock) {
        this.repository = repository;
        this.jmsTemplate = jmsTemplate;
        this.properties = properties;
        this.clock = clock;
    }

    /** Publishes one batch and returns how many events reached the broker. */
    @Transactional
    public int publishBatch() {
        List<Long> ids = repository.findOldestIds(OutboxEvent.Status.NEW, PageRequest.of(0, properties.batchSize()));
        if (ids.isEmpty()) {
            return 0;
        }
        List<OutboxEvent> events = repository.lockByIdsSkippingLocked(ids, OutboxEvent.Status.NEW).stream()
                .sorted(Comparator.comparing(OutboxEvent::getCreatedAt).thenComparing(OutboxEvent::getId))
                .toList();

        int published = 0;
        for (OutboxEvent event : events) {
            if (send(event)) {
                published++;
            }
        }
        return published;
        // The status changes are written at commit by Hibernate's dirty checking.
    }

    private boolean send(OutboxEvent event) {
        try (MdcScope ignored = MdcScope.with(MdcKeys.CORRELATION_ID, event.getCorrelationId())
                .and(MdcKeys.EVENT_ID, event.getEventId().toString())) {
            try {
                jmsTemplate.send(event.getDestination(), session -> {
                    TextMessage message = session.createTextMessage(event.getPayload());
                    // Metadata travels as JMS properties, next to (not inside) the JSON body.
                    message.setStringProperty(JmsHeaders.EVENT_ID, event.getEventId().toString());
                    message.setStringProperty(JmsHeaders.EVENT_TYPE, event.getEventType());
                    message.setIntProperty(JmsHeaders.EVENT_VERSION, JmsHeaders.CURRENT_EVENT_VERSION);
                    message.setStringProperty(JmsHeaders.OCCURRED_AT, event.getOccurredAt().toString());
                    if (event.getCorrelationId() != null) {
                        message.setStringProperty(JmsHeaders.CORRELATION_ID, event.getCorrelationId());
                    }
                    return message;
                });
                event.markPublished(clock.instant());
                log.info("Published {} to {}", event.getEventType(), event.getDestination());
                return true;
            } catch (JmsException e) {
                // The broker is down or refused the message. Keep the row and try again next run.
                event.markSendFailed(properties.maxAttempts());
                if (event.getStatus() == OutboxEvent.Status.FAILED) {
                    log.error("Giving up on {} after {} attempts", event.getEventType(), event.getAttempts(), e);
                } else {
                    log.warn("Could not publish {} (attempt {}): {}",
                            event.getEventType(), event.getAttempts(), e.getMessage());
                }
                return false;
            }
        }
    }
}
