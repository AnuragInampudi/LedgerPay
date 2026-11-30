package com.ledgerpay.payment.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/** Typed, validated configuration of payment-service. One nested record per block of application.yml. */
public final class PaymentProperties {

    private PaymentProperties() {
        // holder for the nested records
    }

    /** How payment-service identifies itself to auth-service. The secret comes from the environment. */
    @ConfigurationProperties("ledgerpay.clients.service-client")
    @Validated
    public record ServiceClientProperties(@NotBlank String clientId, @NotBlank String clientSecret) {

        @Override
        public String toString() {
            return "ServiceClientProperties[clientId=" + clientId + ", clientSecret=***]";
        }
    }

    /**
     * Protection around calls to account-service.
     *
     * @param retryMaxAttempts          attempts in total, including the first
     * @param retryInitialWait          pause before the second attempt; doubled before each further one
     * @param circuitSlidingWindowSize  how many recent calls the circuit breaker judges
     * @param circuitFailureRatePercent share of failed calls that opens the circuit
     * @param circuitOpenDuration       how long the circuit stays open before test calls are allowed
     * @param circuitHalfOpenCalls      number of test calls
     * @param bulkheadMaxConcurrent     calls allowed at the same time
     */
    @ConfigurationProperties("ledgerpay.resilience.account-service")
    @Validated
    public record ResilienceProperties(
            @Min(1) int retryMaxAttempts,
            @NotNull Duration retryInitialWait,
            @Min(1) int circuitSlidingWindowSize,
            @Min(1) @Max(100) int circuitFailureRatePercent,
            @NotNull Duration circuitOpenDuration,
            @Min(1) int circuitHalfOpenCalls,
            @Min(1) int bulkheadMaxConcurrent) {
    }

    /**
     * Recovery of payments whose outcome is unknown.
     *
     * @param firstCheckDelay    wait before the first look, and between looks
     * @param maxAttempts        looks before the payment is given up as FAILED(VERIFICATION_TIMEOUT)
     * @param retryTransferAfter age of a payment after which "not found" leads to sending the transfer again
     */
    @ConfigurationProperties("ledgerpay.payments.verification")
    @Validated
    public record VerificationProperties(@NotNull Duration firstCheckDelay, @Min(1) int maxAttempts,
                                         @NotNull Duration retryTransferAfter) {
    }

    /** How long an Idempotency-Key is remembered. */
    @ConfigurationProperties("ledgerpay.payments.idempotency")
    @Validated
    public record IdempotencyProperties(@NotNull Duration timeToLive) {
    }

    /** The outbox poller: events per run, and failed sends before an event is given up. */
    @ConfigurationProperties("ledgerpay.outbox")
    @Validated
    public record OutboxProperties(@Min(1) int batchSize, @Min(1) int maxAttempts) {
    }
}
