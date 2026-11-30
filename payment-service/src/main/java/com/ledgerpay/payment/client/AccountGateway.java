package com.ledgerpay.payment.client;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.ledgerpay.payment.client.AccountClient.AccountInfo;
import com.ledgerpay.payment.client.AccountClient.TransferRequest;
import com.ledgerpay.payment.client.AccountClient.TransferResponse;
import com.ledgerpay.payment.domain.Payment;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.retry.Retry;

/**
 * Every call from payment-service to account-service goes through here. The class wraps the
 * Feign client in three protections (configured in {@code ResilienceConfig}) and turns whatever
 * happens into a small, closed set of outcomes the rest of the service can reason about.
 *
 * <pre>
 *   Retry( CircuitBreaker( Bulkhead( HTTP call with connect/read timeouts ) ) )
 * </pre>
 * <ul>
 *   <li><b>Timeouts</b> (Feign: 1 s connect, 2 s read) - never wait forever.</li>
 *   <li><b>Bulkhead</b> - at most 20 calls to account-service at once; the 21st is refused
 *       immediately instead of piling up threads behind a slow service.</li>
 *   <li><b>Circuit breaker</b> - after too many failures, stop calling for a while and fail fast.</li>
 *   <li><b>Retry</b> - up to 3 attempts with growing pauses, for failures that may be momentary.
 *       It is outermost, so every attempt is seen by the circuit breaker.</li>
 * </ul>
 *
 * <p><strong>Why retrying a money transfer is safe here:</strong> every attempt sends the same
 * {@code reference}, and account-service books a reference only once. Without that guarantee a
 * retry after a timeout could move the money twice.
 */
@Component
public class AccountGateway {

    /**
     * What we know after trying to move the money. Sealed: these three are all there is.
     * {@code Unknown} is the important one - "we do not know" is a real outcome in a distributed
     * system, and pretending it is either success or failure is how money gets lost.
     */
    public sealed interface TransferOutcome {

        record Posted(UUID journalId) implements TransferOutcome {
        }

        /** account-service said no. Final. */
        record Rejected(String errorCode, String detail) implements TransferOutcome {
        }

        /** Timeout, connection error, 5xx after all retries, or the circuit is open. */
        record Unknown(String reason) implements TransferOutcome {
        }
    }

    /** Answer to "did the transfer with this reference happen?" */
    public enum LookupResult {
        FOUND,
        NOT_FOUND,
        /** account-service could not be asked; try again later. */
        UNAVAILABLE
    }

    private static final Logger log = LoggerFactory.getLogger(AccountGateway.class);

    private final AccountClient accountClient;
    private final CircuitBreaker circuitBreaker;
    private final Retry retry;
    private final Bulkhead bulkhead;

    public AccountGateway(AccountClient accountClient, CircuitBreaker accountCircuitBreaker, Retry accountRetry,
                          Bulkhead accountBulkhead) {
        this.accountClient = accountClient;
        this.circuitBreaker = accountCircuitBreaker;
        this.retry = accountRetry;
        this.bulkhead = accountBulkhead;
    }

    public TransferOutcome transfer(Payment payment) {
        TransferRequest request = new TransferRequest(
                payment.getLedgerReference(), payment.getSourceAccountId(), payment.getDestinationAccountNumber(),
                payment.amount().amountText(), payment.getCurrency(), payment.getPayerUserId(),
                payment.getDescription());
        try {
            TransferResponse response = protect(() -> accountClient.transfer(request));
            return new TransferOutcome.Posted(response.journalId());
        } catch (AccountServiceRejection rejection) {
            return new TransferOutcome.Rejected(rejection.getErrorCode(), rejection.getDetail());
        } catch (CallNotPermittedException circuitOpen) {
            log.warn("Transfer {} not attempted: circuit breaker is open", payment.getLedgerReference());
            return new TransferOutcome.Unknown("CIRCUIT_OPEN");
        } catch (BulkheadFullException full) {
            log.warn("Transfer {} not attempted: too many concurrent calls", payment.getLedgerReference());
            return new TransferOutcome.Unknown("BULKHEAD_FULL");
        } catch (RuntimeException failure) {
            // timeout, connection refused, 5xx after retries: the request may or may not have arrived
            log.warn("Transfer {} has an unknown outcome: {}", payment.getLedgerReference(), failure.toString());
            return new TransferOutcome.Unknown(failure.getClass().getSimpleName());
        }
    }

    public LookupResult lookup(String reference) {
        try {
            protect(() -> accountClient.findTransfer(reference));
            return LookupResult.FOUND;
        } catch (AccountServiceRejection rejection) {
            return rejection.getStatus() == 404 ? LookupResult.NOT_FOUND : LookupResult.UNAVAILABLE;
        } catch (RuntimeException failure) {
            log.warn("Could not look up transfer {}: {}", reference, failure.toString());
            return LookupResult.UNAVAILABLE;
        }
    }

    /**
     * Owner, currency and number of an account, for the checks before a payment is created.
     *
     * @return empty if the account does not exist
     * @throws RuntimeException if account-service cannot be reached - the caller answers 503
     */
    public Optional<AccountInfo> accountInfo(UUID accountId) {
        try {
            return Optional.of(protect(() -> accountClient.accountInfo(accountId)));
        } catch (AccountServiceRejection rejection) {
            if (rejection.getStatus() == 404) {
                return Optional.empty();
            }
            throw rejection;
        }
    }

    /** Applies bulkhead, circuit breaker and retry (innermost to outermost) to one call. */
    private <T> T protect(Supplier<T> call) {
        Supplier<T> guarded = Bulkhead.decorateSupplier(bulkhead, call);
        guarded = CircuitBreaker.decorateSupplier(circuitBreaker, guarded);
        guarded = Retry.decorateSupplier(retry, guarded);
        return guarded.get();
    }
}
