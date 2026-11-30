package com.ledgerpay.payment.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs the {@link OutboxPublisher} once a second.
 *
 * <p>It is a separate class from the publisher so that the call goes from one bean to another
 * and therefore through Spring's transaction proxy.
 *
 * <p>{@code fixedDelay} waits one second after a run ENDS before starting the next, so runs can
 * never overlap. ({@code fixedRate} would start every second regardless.)
 *
 * <p>Limitation: with several instances of this service, each one polls. That is safe - SKIP
 * LOCKED keeps them from sending the same event - but wasteful. ShedLock or a leader election
 * would be the next step (see the interview notes).
 */
@Component
@ConditionalOnProperty(name = "ledgerpay.outbox.scheduling-enabled", havingValue = "true", matchIfMissing = true)
public class OutboxScheduler {

    private static final Logger log = LoggerFactory.getLogger(OutboxScheduler.class);

    private final OutboxPublisher publisher;

    public OutboxScheduler(OutboxPublisher publisher) {
        this.publisher = publisher;
    }

    @Scheduled(fixedDelayString = "${ledgerpay.outbox.poll-interval:1s}")
    public void publishPendingEvents() {
        try {
            publisher.publishBatch();
        } catch (RuntimeException e) {
            // An exception that escapes a @Scheduled method is only logged by Spring; we log it
            // ourselves with a clear message. The next run tries again.
            log.error("Outbox publishing run failed", e);
        }
    }
}
