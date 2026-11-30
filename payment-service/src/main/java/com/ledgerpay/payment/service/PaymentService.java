package com.ledgerpay.payment.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ledgerpay.common.api.PageResponse;
import com.ledgerpay.common.error.LedgerPayException;
import com.ledgerpay.common.error.NotFoundException;
import com.ledgerpay.common.money.Money;
import com.ledgerpay.payment.client.AccountClient.AccountInfo;
import com.ledgerpay.payment.client.AccountGateway;
import com.ledgerpay.payment.client.AccountGateway.TransferOutcome;
import com.ledgerpay.payment.client.AccountServiceRejection;
import com.ledgerpay.payment.config.LimitSettings;
import com.ledgerpay.payment.domain.Payment;
import com.ledgerpay.payment.domain.PaymentStatus;
import com.ledgerpay.payment.domain.RequestHasher;
import com.ledgerpay.payment.repository.PaymentRepository;
import com.ledgerpay.payment.service.IdempotencyService.Begin;
import com.ledgerpay.payment.service.PaymentTransactions.NewPayment;

import tools.jackson.databind.json.JsonMapper;

/**
 * Carries out a payment, step by step. This class holds no transaction of its own: it calls
 * short transactions and, between them, the remote service.
 *
 * <pre>
 * 1. idempotency: have we seen this key?            (own transaction)
 * 2. look up the source account, check ownership    (remote call, no transaction)
 * 3. check limits, store the payment as PROCESSING  (transaction #1)
 * 4. ask account-service to move the money          (remote call, no transaction)
 * 5. store the outcome, the event, the response     (transaction #2)
 * </pre>
 */
@Service
public class PaymentService {

    /** What the customer sends. Amount and currency are still text here; validated by the controller. */
    public record PaymentCommand(UUID sourceAccountId, String destinationAccountNumber, String amount,
                                 String currency, String description) {
    }

    /** @param replayed true if this is the stored answer to an earlier request with the same key */
    public record PaymentResult(PaymentView payment, boolean replayed) {
    }

    public record LimitsView(Money dailyLimit, Money usedToday, Money remaining) {
    }

    /** 503 for the customer when we cannot even look at the source account. Nothing was started. */
    static class AccountServiceDownException extends LedgerPayException {
        AccountServiceDownException() {
            super("SERVICE_UNAVAILABLE", HttpStatus.SERVICE_UNAVAILABLE,
                    "Payments are temporarily unavailable. Nothing was charged; please try again shortly");
        }
    }

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    private final IdempotencyService idempotency;
    private final PaymentTransactions transactions;
    private final AccountGateway accountGateway;
    private final PaymentRepository payments;
    private final LimitSettings limitSettings;
    private final JsonMapper jsonMapper;
    private final Clock clock;

    public PaymentService(IdempotencyService idempotency, PaymentTransactions transactions,
                          AccountGateway accountGateway, PaymentRepository payments, LimitSettings limitSettings,
                          JsonMapper jsonMapper, Clock clock) {
        this.idempotency = idempotency;
        this.transactions = transactions;
        this.accountGateway = accountGateway;
        this.payments = payments;
        this.limitSettings = limitSettings;
        this.jsonMapper = jsonMapper;
        this.clock = clock;
    }

    public PaymentResult pay(UUID userId, UUID idempotencyKey, PaymentCommand command) {
        // Step 1
        String requestHash = RequestHasher.hash(command.sourceAccountId(), command.destinationAccountNumber(),
                command.amount(), command.currency(), command.description());
        Begin begin = idempotency.begin(userId, idempotencyKey, requestHash);
        if (begin instanceof Begin.Replay replay) {
            log.info("Replaying the stored response for an idempotency key");
            return new PaymentResult(jsonMapper.readValue(replay.body(), PaymentView.class), true);
        }
        Long recordId = ((Begin.Started) begin).recordId();

        // Steps 2 and 3. If either refuses the request, no payment exists - free the key so the
        // customer can correct the request and send it again with the same key.
        Payment payment;
        try {
            AccountInfo source = sourceAccountOf(userId, command.sourceAccountId());
            payment = transactions.create(new NewPayment(userId, command.sourceAccountId(), source.accountNumber(),
                    command.destinationAccountNumber(), Money.of(command.amount(), command.currency()),
                    command.description()));
        } catch (RuntimeException refused) {
            idempotency.release(recordId);
            throw refused;
        }

        // Step 4 - never throws: every failure becomes an outcome, including "we do not know"
        TransferOutcome outcome = accountGateway.transfer(payment);

        // Step 5
        PaymentView view = transactions.finish(payment.getId(), outcome, recordId);
        return new PaymentResult(view, false);
    }

    /** The source account must exist and belong to the caller. Both failures look the same: 404. */
    private AccountInfo sourceAccountOf(UUID userId, UUID accountId) {
        Optional<AccountInfo> found;
        try {
            found = accountGateway.accountInfo(accountId);
        } catch (AccountServiceRejection rejected) {
            throw accountNotFound();
        } catch (RuntimeException unreachable) {
            log.warn("Could not check the source account: {}", unreachable.toString());
            throw new AccountServiceDownException();
        }
        AccountInfo account = found.orElseThrow(PaymentService::accountNotFound);
        if (!userId.equals(account.ownerUserId())) {
            throw accountNotFound();
        }
        return account;
    }

    @Transactional(readOnly = true)
    public PaymentView get(UUID paymentId, UUID userId) {
        return payments.findByPublicId(paymentId)
                .filter(payment -> payment.isPaidBy(userId))
                .map(PaymentView::of)
                // somebody else's payment and a missing payment are indistinguishable
                .orElseThrow(() -> new NotFoundException("PAYMENT_NOT_FOUND", "Payment not found"));
    }

    @Transactional(readOnly = true)
    public PageResponse<PaymentView> list(UUID userId, PaymentStatus status, Instant from, Instant to, int page, int size) {
        Instant start = from != null ? from : Instant.EPOCH;
        Instant end = to != null ? to : clock.instant().plusSeconds(1);
        PageRequest pageRequest = PageRequest.of(page, size, Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id")));

        Page<Payment> result = status == null
                ? payments.findByPayerUserIdAndCreatedAtGreaterThanEqualAndCreatedAtLessThan(userId, start, end, pageRequest)
                : payments.findByPayerUserIdAndStatusAndCreatedAtGreaterThanEqualAndCreatedAtLessThan(userId, status, start, end, pageRequest);

        return PageResponse.of(result.getContent().stream().map(PaymentView::of).toList(), page, size,
                result.getTotalElements());
    }

    public LimitsView limits(UUID userId, String currency) {
        Money used = transactions.usedToday(userId, currency);
        BigDecimal limit = limitSettings.current().dailyAmount();
        Money dailyLimit = Money.of(limit.toPlainString(), currency);
        Money remaining = Money.of(limit.subtract(used.amount()).max(BigDecimal.ZERO).toPlainString(), currency);
        return new LimitsView(dailyLimit, used, remaining);
    }

    private static NotFoundException accountNotFound() {
        return new NotFoundException("ACCOUNT_NOT_FOUND", "Account not found");
    }
}
