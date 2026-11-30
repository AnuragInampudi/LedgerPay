package com.ledgerpay.payment.job;

import java.time.Clock;
import java.time.Duration;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import com.ledgerpay.payment.client.AccountGateway;
import com.ledgerpay.payment.client.AccountGateway.LookupResult;
import com.ledgerpay.payment.client.AccountGateway.TransferOutcome;
import com.ledgerpay.payment.config.PaymentProperties.VerificationProperties;
import com.ledgerpay.payment.domain.Payment;
import com.ledgerpay.payment.domain.PaymentStatus;
import com.ledgerpay.payment.repository.PaymentRepository;
import com.ledgerpay.payment.service.PaymentTransactions;

/**
 * Resolves payments whose outcome is unknown.
 *
 * <p><strong>The "unknown outcome" problem.</strong> We sent a transfer request and got a timeout.
 * Three things may have happened: the request never arrived; it arrived and failed; it arrived,
 * the money moved, and only the answer got lost. From here they look identical. Guessing
 * "failed" may leave the customer charged for a payment we report as failed; guessing "success"
 * may report a payment that never happened.
 *
 * <p>So we do not guess. The payment is parked as PENDING_VERIFICATION and this job asks
 * account-service: "is there a transfer with this reference?"
 * <ul>
 *   <li>yes: it happened - COMPLETED;</li>
 *   <li>no, and the payment is young: maybe the request is still on its way - look again later;</li>
 *   <li>no, and the payment is older than 2 minutes: it did not arrive. Send the transfer again.
 *       This is safe only because the reference is idempotent: if the first request does turn
 *       up after all, the ledger books it once;</li>
 *   <li>still unresolved after 5 looks: FAILED with code VERIFICATION_TIMEOUT, for a human.</li>
 * </ul>
 */
@Service
public class PaymentVerifier {

    private static final Logger log = LoggerFactory.getLogger(PaymentVerifier.class);
    private static final int BATCH_SIZE = 50;

    private final PaymentRepository payments;
    private final AccountGateway accountGateway;
    private final PaymentTransactions transactions;
    private final VerificationProperties properties;
    private final Clock clock;

    public PaymentVerifier(PaymentRepository payments, AccountGateway accountGateway, PaymentTransactions transactions,
                           VerificationProperties properties, Clock clock) {
        this.payments = payments;
        this.accountGateway = accountGateway;
        this.transactions = transactions;
        this.properties = properties;
        this.clock = clock;
    }

    /** One run of the job. Returns how many payments reached a final status. */
    public int verifyDuePayments() {
        List<Long> due = payments.findDueForVerification(clock.instant(), PageRequest.of(0, BATCH_SIZE));
        int resolved = 0;
        for (Long paymentId : due) {
            try {
                if (verify(paymentId).isTerminal()) {
                    resolved++;
                }
            } catch (RuntimeException e) {
                // one broken payment must not stop the others
                log.error("Verification of payment row {} failed", paymentId, e);
            }
        }
        return resolved;
    }

    /** No transaction here: the remote calls happen between short transactions, as everywhere else. */
    private PaymentStatus verify(Long paymentId) {
        Payment payment = payments.findById(paymentId).orElseThrow();
        if (payment.getStatus() != PaymentStatus.PENDING_VERIFICATION) {
            return payment.getStatus();
        }

        LookupResult lookup = accountGateway.lookup(payment.getLedgerReference());
        if (lookup == LookupResult.FOUND) {
            log.info("Payment {} was booked after all", payment.getPublicId());
            return transactions.resolve(paymentId, new TransferOutcome.Posted(null));
        }

        // +1: this look counts as an attempt
        if (payment.getAttempts() + 1 >= properties.maxAttempts()) {
            log.error("Payment {} still unresolved after {} attempts; marking FAILED", payment.getPublicId(),
                    properties.maxAttempts());
            return transactions.resolve(paymentId, new TransferOutcome.Rejected("VERIFICATION_TIMEOUT",
                    "The outcome of the transfer could not be determined"));
        }

        Duration age = Duration.between(payment.getCreatedAt(), clock.instant());
        if (lookup == LookupResult.NOT_FOUND && age.compareTo(properties.retryTransferAfter()) > 0) {
            log.info("Payment {} was never booked; sending the transfer again", payment.getPublicId());
            TransferOutcome outcome = accountGateway.transfer(payment);
            return transactions.resolve(paymentId, outcome);
        }

        transactions.reschedule(paymentId);
        return PaymentStatus.PENDING_VERIFICATION;
    }
}
