package com.ledgerpay.payment.job;

import java.time.Clock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.ledgerpay.payment.service.IdempotencyStore;

/**
 * The timers of payment-service. Each method only decides WHEN something runs and delegates the
 * work to another bean (so the work can be called directly in tests, and so that transactions on
 * those beans go through their proxies).
 *
 * <p>Limitation (documented): with several instances of this service, every instance runs these
 * jobs. They are safe to run twice - verification is idempotent, cleanup deletes what is there -
 * but it is wasted work. ShedLock, which takes a database lock per job, would be the next step.
 */
@Component
@ConditionalOnProperty(name = "ledgerpay.payments.jobs-enabled", havingValue = "true", matchIfMissing = true)
public class ScheduledJobs {

    private static final Logger log = LoggerFactory.getLogger(ScheduledJobs.class);

    private final PaymentVerifier verifier;
    private final IdempotencyStore idempotencyStore;
    private final Clock clock;

    public ScheduledJobs(PaymentVerifier verifier, IdempotencyStore idempotencyStore, Clock clock) {
        this.verifier = verifier;
        this.idempotencyStore = idempotencyStore;
        this.clock = clock;
    }

    /** Every 30 seconds: look at payments with an unknown outcome. */
    @Scheduled(fixedDelayString = "${ledgerpay.payments.verification.job-interval:30s}")
    public void verifyPendingPayments() {
        try {
            int resolved = verifier.verifyDuePayments();
            if (resolved > 0) {
                log.info("Verification job resolved {} payment(s)", resolved);
            }
        } catch (RuntimeException e) {
            log.error("Verification job run failed", e);
        }
    }

    /** Every hour: forget idempotency keys older than 24 hours. */
    @Scheduled(fixedDelayString = "${ledgerpay.payments.idempotency.cleanup-interval:1h}")
    public void cleanUpIdempotencyKeys() {
        try {
            int deleted = idempotencyStore.deleteExpired(clock.instant());
            if (deleted > 0) {
                log.info("Deleted {} expired idempotency key(s)", deleted);
            }
        } catch (RuntimeException e) {
            log.error("Idempotency cleanup failed", e);
        }
    }
}
