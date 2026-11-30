package com.ledgerpay.gateway.config;

import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JCircuitBreakerFactory;
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JConfigBuilder;
import org.springframework.cloud.client.circuitbreaker.Customizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.ledgerpay.gateway.config.GatewayProperties.CircuitBreakerProperties;

import io.github.resilience4j.timelimiter.TimeLimiterConfig;

/**
 * Configures the circuit breakers used by the {@code CircuitBreaker} route filters.
 *
 * <p>A circuit breaker watches the calls to one backend and has three states:
 * <ul>
 *   <li><b>CLOSED</b> - normal; calls go through and their outcomes are recorded;</li>
 *   <li><b>OPEN</b> - too many recent calls failed; for a while calls are not even attempted,
 *       the fallback answers at once. This protects the caller (no threads stuck waiting) and
 *       gives the sick service room to recover;</li>
 *   <li><b>HALF_OPEN</b> - after the wait, a few test calls are let through. If they succeed the
 *       breaker closes, otherwise it opens again.</li>
 * </ul>
 *
 * <p>The breakers are created by Spring Cloud CircuitBreaker's factory. A {@link Customizer}
 * bean is that factory's extension point: Spring calls it once and we set the default
 * configuration for every breaker ID (each route names its own ID, so each backend has its own
 * breaker and one failing service does not trip the others).
 */
@Configuration
public class CircuitBreakerConfig {

    @Bean
    Customizer<Resilience4JCircuitBreakerFactory> gatewayCircuitBreakerDefaults(CircuitBreakerProperties properties) {
        return factory -> factory.configureDefault(id -> new Resilience4JConfigBuilder(id)
                .circuitBreakerConfig(io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.custom()
                        .slidingWindowSize(properties.slidingWindowSize())
                        // do not judge on fewer calls than the window: one early failure would be "100 %"
                        .minimumNumberOfCalls(properties.slidingWindowSize())
                        .failureRateThreshold(properties.failureRateThreshold())
                        .waitDurationInOpenState(properties.waitDurationInOpenState())
                        .permittedNumberOfCallsInHalfOpenState(properties.permittedCallsInHalfOpenState())
                        .build())
                .timeLimiterConfig(TimeLimiterConfig.custom()
                        .timeoutDuration(properties.timeout())
                        .build())
                .build());
    }
}
