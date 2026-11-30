package com.ledgerpay.payment.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.ledgerpay.common.money.Money;
import com.ledgerpay.payment.client.AccountClient.AccountInfo;
import com.ledgerpay.payment.client.AccountClient.TransferRequest;
import com.ledgerpay.payment.client.AccountClient.TransferResponse;
import com.ledgerpay.payment.client.AccountGateway.LookupResult;
import com.ledgerpay.payment.client.AccountGateway.TransferOutcome;
import com.ledgerpay.payment.client.AuthClient.ServiceTokenResponse;
import com.ledgerpay.payment.domain.Payment;
import com.ledgerpay.payment.support.MutableClock;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;

/** Unit tests of the client layer with a mocked Feign client and REAL Resilience4j objects. */
class ClientLayerTest {

    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");

    @Nested
    @DisplayName("ServiceTokenProvider")
    class Tokens {

        private final AuthClient authClient = mock(AuthClient.class);
        private final MutableClock clock = new MutableClock(NOW);
        private final ServiceTokenProvider provider = new ServiceTokenProvider(authClient, clock);

        @Test
        void firstCall_fetchesAToken_laterCallsReuseIt() {
            when(authClient.serviceToken()).thenReturn(new ServiceTokenResponse("token-1", 300));

            assertThat(provider.token()).isEqualTo("token-1");
            clock.advance(Duration.ofSeconds(60));
            assertThat(provider.token()).isEqualTo("token-1");

            verify(authClient, times(1)).serviceToken();
        }

        @Test
        @DisplayName("the token is replaced 30 seconds BEFORE it expires, not after")
        void refreshHappens30SecondsBeforeExpiry() {
            when(authClient.serviceToken())
                    .thenReturn(new ServiceTokenResponse("token-1", 300), new ServiceTokenResponse("token-2", 300));
            provider.token();

            clock.advance(Duration.ofSeconds(269));      // 31 s of life left: still used
            assertThat(provider.token()).isEqualTo("token-1");

            clock.advance(Duration.ofSeconds(1));        // 30 s left: time to refresh
            assertThat(provider.token()).isEqualTo("token-2");

            verify(authClient, times(2)).serviceToken();
        }

        @Test
        void failedFetch_isPropagated_andTheNextCallTriesAgain() {
            when(authClient.serviceToken())
                    .thenThrow(new IllegalStateException("auth-service down"))
                    .thenReturn(new ServiceTokenResponse("token-1", 300));

            assertThatThrownBy(provider::token).isInstanceOf(IllegalStateException.class);
            assertThat(provider.token()).isEqualTo("token-1"); // the lock was released in finally
        }

        @Test
        @DisplayName("50 threads needing a token at the same moment cause ONE call to auth-service")
        void concurrentCallers_shareOneFetch() throws Exception {
            when(authClient.serviceToken()).thenAnswer(call -> {
                Thread.onSpinWait();
                return new ServiceTokenResponse("token-1", 300);
            });
            CountDownLatch start = new CountDownLatch(1);
            List<Future<String>> results = new ArrayList<>();

            try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
                for (int i = 0; i < 50; i++) {
                    Callable<String> task = () -> {
                        start.await();
                        return provider.token();
                    };
                    results.add(executor.submit(task));
                }
                start.countDown();
                for (Future<String> result : results) {
                    assertThat(result.get()).isEqualTo("token-1");
                }
            }

            verify(authClient, times(1)).serviceToken();
        }

        @Test
        void tokenResponse_toStringHidesTheToken() {
            assertThat(new ServiceTokenResponse("secret-token", 300).toString()).doesNotContain("secret-token");
        }
    }

    @Nested
    @DisplayName("AccountGateway")
    class Gateway {

        private final AccountClient client = mock(AccountClient.class);
        private CircuitBreaker circuitBreaker;
        private AccountGateway gateway;
        private final Payment payment = Payment.initiate(UUID.randomUUID(), UUID.randomUUID(), "********1236",
                "223456781235", Money.of("250", "USD"), "rent");

        private static boolean isServiceFailure(Throwable failure) {
            return failure instanceof AccountServiceUnavailableException;
        }

        @BeforeEach
        void setUp() {
            circuitBreaker = CircuitBreaker.of("test", CircuitBreakerConfig.custom()
                    .slidingWindowSize(4).minimumNumberOfCalls(4).failureRateThreshold(50)
                    .recordException(Gateway::isServiceFailure).build());
            Retry retry = Retry.of("test", RetryConfig.custom().maxAttempts(3).waitDuration(Duration.ofMillis(1))
                    .retryOnException(Gateway::isServiceFailure).build());
            Bulkhead bulkhead = Bulkhead.of("test", BulkheadConfig.custom().maxConcurrentCalls(5).build());
            gateway = new AccountGateway(client, circuitBreaker, retry, bulkhead);
        }

        @Test
        void success_isPosted_andTheRequestCarriesTheReferenceAndATwoDecimalAmount() {
            UUID journal = UUID.randomUUID();
            when(client.transfer(any())).thenReturn(new TransferResponse(journal, "ref", "POSTED"));

            assertThat(gateway.transfer(payment)).isEqualTo(new TransferOutcome.Posted(journal));

            verify(client).transfer(new TransferRequest(payment.getLedgerReference(), payment.getSourceAccountId(),
                    "223456781235", "250.00", "USD", payment.getPayerUserId(), "rent"));
        }

        @Test
        @DisplayName("5xx twice, then success: retried and Posted")
        void temporaryFailure_isRetried() {
            when(client.transfer(any()))
                    .thenThrow(new AccountServiceUnavailableException("503"))
                    .thenThrow(new AccountServiceUnavailableException("503"))
                    .thenReturn(new TransferResponse(UUID.randomUUID(), "ref", "POSTED"));

            assertThat(gateway.transfer(payment)).isInstanceOf(TransferOutcome.Posted.class);
            verify(client, times(3)).transfer(any());
        }

        @Test
        @DisplayName("a 4xx rejection is final: ONE call, no retry, not counted by the circuit breaker")
        void rejection_isNotRetried() {
            when(client.transfer(any())).thenThrow(new AccountServiceRejection(422, "INSUFFICIENT_FUNDS", "not enough"));

            assertThat(gateway.transfer(payment)).isEqualTo(new TransferOutcome.Rejected("INSUFFICIENT_FUNDS", "not enough"));

            verify(client, times(1)).transfer(any());
            assertThat(circuitBreaker.getMetrics().getNumberOfFailedCalls()).isZero();
        }

        @Test
        void persistentFailure_isUnknownAfterThreeAttempts() {
            when(client.transfer(any())).thenThrow(new AccountServiceUnavailableException("503"));

            assertThat(gateway.transfer(payment)).isInstanceOf(TransferOutcome.Unknown.class);
            verify(client, times(3)).transfer(any());
        }

        @Test
        @DisplayName("once the circuit is open, the outcome is Unknown WITHOUT calling account-service")
        void openCircuit_failsFast() {
            when(client.transfer(any())).thenThrow(new AccountServiceUnavailableException("503"));
            gateway.transfer(payment);   // 3 failed attempts
            gateway.transfer(payment);   // the 4th failure fills the window and opens the circuit
            assertThat(circuitBreaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
            int callsSoFar = org.mockito.Mockito.mockingDetails(client).getInvocations().size();

            assertThat(gateway.transfer(payment)).isEqualTo(new TransferOutcome.Unknown("CIRCUIT_OPEN"));

            assertThat(org.mockito.Mockito.mockingDetails(client).getInvocations()).hasSize(callsSoFar);
        }

        @Test
        void unexpectedException_isUnknown_neverThrown() {
            when(client.transfer(any())).thenThrow(new IllegalStateException("connection reset"));

            assertThat(gateway.transfer(payment)).isEqualTo(new TransferOutcome.Unknown("IllegalStateException"));
        }

        @Test
        void lookup_found_notFound_unavailable() {
            when(client.findTransfer("a")).thenReturn(new TransferResponse(UUID.randomUUID(), "a", "POSTED"));
            when(client.findTransfer("b")).thenThrow(new AccountServiceRejection(404, "TRANSFER_NOT_FOUND", "no"));
            when(client.findTransfer("c")).thenThrow(new AccountServiceUnavailableException("503"));
            when(client.findTransfer("d")).thenThrow(new AccountServiceRejection(403, "ACCESS_DENIED", "no"));

            assertThat(gateway.lookup("a")).isEqualTo(LookupResult.FOUND);
            assertThat(gateway.lookup("b")).isEqualTo(LookupResult.NOT_FOUND);
            assertThat(gateway.lookup("c")).isEqualTo(LookupResult.UNAVAILABLE);
            assertThat(gateway.lookup("d")).isEqualTo(LookupResult.UNAVAILABLE);
        }

        @Test
        void accountInfo_found_missing_otherRejection_unavailable() {
            UUID known = UUID.randomUUID();
            UUID missing = UUID.randomUUID();
            UUID forbidden = UUID.randomUUID();
            UUID down = UUID.randomUUID();
            AccountInfo info = new AccountInfo(known, UUID.randomUUID(), "USD", "ACTIVE", "123456781236");
            when(client.accountInfo(known)).thenReturn(info);
            when(client.accountInfo(missing)).thenThrow(new AccountServiceRejection(404, "ACCOUNT_NOT_FOUND", "no"));
            when(client.accountInfo(forbidden)).thenThrow(new AccountServiceRejection(403, "ACCESS_DENIED", "no"));
            when(client.accountInfo(down)).thenThrow(new AccountServiceUnavailableException("503"));

            assertThat(gateway.accountInfo(known)).contains(info);
            assertThat(gateway.accountInfo(missing)).isEqualTo(Optional.empty());
            assertThatThrownBy(() -> gateway.accountInfo(forbidden)).isInstanceOf(AccountServiceRejection.class);
            // unreachable: the caller only needs to know it failed (the last attempt may also be
            // refused by the circuit breaker, which has seen enough failures by then)
            assertThatThrownBy(() -> gateway.accountInfo(down)).isInstanceOf(RuntimeException.class)
                    .isNotInstanceOf(AccountServiceRejection.class);
        }
    }
}
