package com.ledgerpay.gateway.config;

import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

/** Typed, validated configuration of the gateway (block {@code ledgerpay.gateway} in application.yml). */
public final class GatewayProperties {

    private GatewayProperties() {
        // holder for the nested records
    }

    /** Which browser origins may call the API. */
    @ConfigurationProperties("ledgerpay.gateway.cors")
    @Validated
    public record CorsProperties(@NotEmpty List<String> allowedOrigins) {
    }

    /**
     * Settings of the circuit breaker in front of each backend service.
     *
     * @param slidingWindowSize              how many recent calls are looked at
     * @param failureRateThreshold           percentage of failed calls at which the breaker opens
     * @param waitDurationInOpenState        how long it stays open before letting test calls through
     * @param permittedCallsInHalfOpenState  how many test calls decide between closing and reopening
     * @param timeout                        a call slower than this counts as a failure
     */
    @ConfigurationProperties("ledgerpay.gateway.circuit-breaker")
    @Validated
    public record CircuitBreakerProperties(
            @Min(1) int slidingWindowSize,
            @Min(1) @Max(100) int failureRateThreshold,
            @NotNull Duration waitDurationInOpenState,
            @Min(1) int permittedCallsInHalfOpenState,
            @NotNull Duration timeout) {
    }
}
