package com.ledgerpay.payment.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ledgerpay.common.error.BusinessRuleException;
import com.ledgerpay.common.logging.Masking;
import com.ledgerpay.common.money.Money;
import com.ledgerpay.events.Destinations;
import com.ledgerpay.events.PaymentCompleted;
import com.ledgerpay.events.PaymentFailed;
import com.ledgerpay.payment.client.AccountGateway.TransferOutcome;
import com.ledgerpay.payment.config.LimitSettings;
import com.ledgerpay.payment.config.PaymentProperties.VerificationProperties;
import com.ledgerpay.payment.domain.LimitRule.LimitContext;
import com.ledgerpay.payment.domain.LimitRules;
import com.ledgerpay.payment.domain.Payment;
import com.ledgerpay.payment.domain.PaymentStatus;
import com.ledgerpay.payment.messaging.OutboxService;
import com.ledgerpay.payment.repository.PaymentRepository;

import tools.jackson.databind.json.JsonMapper;

/**
 * The database transactions of a payment. Each public method is ONE short transaction, and none
 * of them makes a remote call.
 *
 * <p>A payment needs two transactions with a network call in between:
 * <pre>
 *   tx #1  create()   check limits, insert the payment as PROCESSING            commit
 *   ----   (no transaction)  ask account-service to move the money   ----
 *   tx #2  finish()   set the final status, write the outbox event,
 *                     store the response under the idempotency key              commit
 * </pre>
 * Why not one transaction around everything? It would keep a database connection and row locks
 * open for as long as account-service takes to answer - seconds, during an outage. And a rollback
 * could not take back a transfer that account-service has already booked. Committing first means:
 * whatever happens next, there is a PROCESSING row that says "we were about to move money".
 */
@Service
public class PaymentTransactions {

    /** Statuses whose amount counts as "used" for the daily limit. Derived from the enum's own rule. */
    static final List<PaymentStatus> LIMIT_STATUSES =
            Arrays.stream(PaymentStatus.values()).filter(PaymentStatus::countsTowardsDailyLimit).toList();

    private static final Logger log = LoggerFactory.getLogger(PaymentTransactions.class);
    private static final int HTTP_CREATED = 201;

    private final PaymentRepository payments;
    private final LimitRules limitRules;
    private final LimitSettings limitSettings;
    private final OutboxService outboxService;
    private final IdempotencyStore idempotencyStore;
    private final VerificationProperties verification;
    private final JsonMapper jsonMapper;
    private final Clock clock;

    public PaymentTransactions(PaymentRepository payments, LimitRules limitRules, LimitSettings limitSettings,
                               OutboxService outboxService, IdempotencyStore idempotencyStore,
                               VerificationProperties verification, JsonMapper jsonMapper, Clock clock) {
        this.payments = payments;
        this.limitRules = limitRules;
        this.limitSettings = limitSettings;
        this.outboxService = outboxService;
        this.idempotencyStore = idempotencyStore;
        this.verification = verification;
        this.jsonMapper = jsonMapper;
        this.clock = clock;
    }

    /** What the customer asked for, plus what we learned about the source account. */
    public record NewPayment(UUID payerUserId, UUID sourceAccountId, String sourceAccountNumber,
                             String destinationAccountNumber, Money amount, String description) {
    }

    /** Transaction #1. Throws a 422 business error if a limit rule objects; nothing is stored then. */
    @Transactional
    public Payment create(NewPayment request) {
        Money usedToday = usedToday(request.payerUserId(), request.amount().currency().getCurrencyCode());
        limitRules.firstViolation(new LimitContext(request.amount(), usedToday, limitSettings.current(),
                        request.sourceAccountNumber(), request.destinationAccountNumber()))
                .ifPresent(violation -> {
                    throw new BusinessRuleException(violation.errorCode(), violation.message());
                });

        Payment payment = Payment.initiate(request.payerUserId(), request.sourceAccountId(),
                Masking.accountNumber(request.sourceAccountNumber()), request.destinationAccountNumber(),
                request.amount(), request.description());
        payment.startProcessing();
        return payments.save(payment);
    }

    /** Transaction #2 for a customer request: final status + event + stored idempotent response, atomically. */
    @Transactional
    public PaymentView finish(Long paymentId, TransferOutcome outcome, Long idempotencyRecordId) {
        Payment payment = payments.findById(paymentId).orElseThrow();
        apply(payment, outcome);
        PaymentView view = PaymentView.of(payment);
        idempotencyStore.complete(idempotencyRecordId, HTTP_CREATED, jsonMapper.writeValueAsString(view),
                payment.getPublicId());
        return view;
    }

    /** Same as {@link #finish} but for the verification job: there is no HTTP request and no key. */
    @Transactional
    public PaymentStatus resolve(Long paymentId, TransferOutcome outcome) {
        Payment payment = payments.findById(paymentId).orElseThrow();
        // Two job runs must not both resolve the same payment; the state machine would refuse the second.
        if (payment.getStatus().isTerminal()) {
            return payment.getStatus();
        }
        apply(payment, outcome);
        return payment.getStatus();
    }

    /** The job looked and still does not know. */
    @Transactional
    public void reschedule(Long paymentId) {
        Payment payment = payments.findById(paymentId).orElseThrow();
        if (payment.getStatus() == PaymentStatus.PENDING_VERIFICATION) {
            payment.recordVerificationAttempt(clock.instant().plus(verification.firstCheckDelay()));
        }
    }

    /**
     * Turns what we know about the transfer into the payment's status. A pattern-matching switch
     * over the sealed TransferOutcome: all three cases must be handled.
     */
    private void apply(Payment payment, TransferOutcome outcome) {
        switch (outcome) {
            case TransferOutcome.Posted posted -> {
                payment.complete();
                outboxService.enqueue(new PaymentCompleted(UUID.randomUUID(), payment.getPublicId(),
                                payment.getPayerUserId(), payment.getSourceAccountMasked(),
                                Masking.accountNumber(payment.getDestinationAccountNumber()),
                                payment.amount().amountText(), payment.getCurrency(), clock.instant()),
                        Destinations.PAYMENT_EVENTS, "Payment", payment.getPublicId().toString());
                log.info("Payment {} COMPLETED", payment.getPublicId());
            }
            case TransferOutcome.Rejected rejected -> {
                payment.fail(rejected.errorCode(), rejected.detail());
                outboxService.enqueue(new PaymentFailed(UUID.randomUUID(), payment.getPublicId(),
                                payment.getPayerUserId(), payment.amount().amountText(),
                                payment.getCurrency(), rejected.errorCode(), clock.instant()),
                        Destinations.PAYMENT_EVENTS, "Payment", payment.getPublicId().toString());
                log.warn("Payment {} FAILED: {}", payment.getPublicId(), rejected.errorCode());
            }
            case TransferOutcome.Unknown unknown -> {
                if (payment.getStatus() == PaymentStatus.PROCESSING) {
                    payment.markPendingVerification(clock.instant().plus(verification.firstCheckDelay()));
                } else {
                    payment.recordVerificationAttempt(clock.instant().plus(verification.firstCheckDelay()));
                }
                log.warn("Payment {} PENDING_VERIFICATION: {}", payment.getPublicId(), unknown.reason());
            }
        }
    }

    @Transactional(readOnly = true)
    public Money usedToday(UUID payerUserId, String currency) {
        // "today" is the UTC calendar day, the same for every customer and every server
        Instant startOfDay = clock.instant().atZone(ZoneOffset.UTC).toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant();
        BigDecimal used = payments.sumAmountSince(payerUserId, currency, LIMIT_STATUSES, startOfDay);
        return Money.of(used.toPlainString(), currency);
    }
}
