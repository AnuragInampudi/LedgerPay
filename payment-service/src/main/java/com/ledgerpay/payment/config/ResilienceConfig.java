package com.ledgerpay.payment.config;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Component;

import com.ledgerpay.payment.client.AccountServiceUnavailableException;
import com.ledgerpay.payment.config.PaymentProperties.ResilienceProperties;

import feign.RetryableException;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;

/**
 * Builds the Resilience4j objects that {@code AccountGateway} wraps around its calls.
 *
 * <p>They are created in code with the Resilience4j core library, from a validated properties
 * record. (The annotation style, {@code @CircuitBreaker} on a method, needs a Resilience4j Spring
 * Boot starter; Spring Cloud CircuitBreaker 5.0 only ships the one for Spring Boot 3 as an
 * optional dependency. The spec allows the programmatic form for exactly this case. A side
 * benefit: nothing is hidden behind an annotation and a proxy.)
 *
 * <p>The key decision in this class is WHICH failures count:
 * <ul>
 *   <li>{@link AccountServiceUnavailableException} (HTTP 5xx) and Feign's
 *       {@link RetryableException} (connect or read timeout, connection refused) - the service is
 *       in trouble: retry, and count towards opening the circuit.</li>
 *   <li>{@code AccountServiceRejection} (HTTP 4xx) - a business answer from a healthy service:
 *       never retried, never counted. Otherwise a few customers with empty accounts could open
 *       the circuit for everybody.</li>
 * </ul>
 */
@Configuration
public class ResilienceConfig {

    static final String ACCOUNT_SERVICE = "account-service";

    private static boolean isServiceFailure(Throwable failure) {
        return failure instanceof AccountServiceUnavailableException || failure instanceof RetryableException;
    }

    /** A registry holds named circuit breakers; the actuator endpoint below lists what is in it. */
    @Bean
    CircuitBreakerRegistry circuitBreakerRegistry(ResilienceProperties properties) {
        return CircuitBreakerRegistry.of(CircuitBreakerConfig.custom()
                .slidingWindowSize(properties.circuitSlidingWindowSize())
                // judge only once the window is full; one early failure must not be "100 %"
                .minimumNumberOfCalls(properties.circuitSlidingWindowSize())
                .failureRateThreshold(properties.circuitFailureRatePercent())
                .waitDurationInOpenState(properties.circuitOpenDuration())
                .permittedNumberOfCallsInHalfOpenState(properties.circuitHalfOpenCalls())
                // move from OPEN to HALF_OPEN by itself when the wait is over
                .automaticTransitionFromOpenToHalfOpenEnabled(true)
                .recordException(ResilienceConfig::isServiceFailure)
                .build());
    }

    @Bean
    CircuitBreaker accountCircuitBreaker(CircuitBreakerRegistry registry) {
        return registry.circuitBreaker(ACCOUNT_SERVICE);
    }

    /**
     * Exponential backoff: wait 200 ms, then 400 ms. Retrying at once would hit a struggling
     * service at its worst moment; growing pauses give it room.
     */
    @Bean
    Retry accountRetry(ResilienceProperties properties) {
        return Retry.of(ACCOUNT_SERVICE, RetryConfig.custom()
                .maxAttempts(properties.retryMaxAttempts())
                .intervalFunction(IntervalFunction.ofExponentialBackoff(properties.retryInitialWait(), 2.0))
                .retryOnException(ResilienceConfig::isServiceFailure)
                .build());
    }

    /** A semaphore: at most N calls in flight; a further call fails immediately instead of queueing. */
    @Bean
    Bulkhead accountBulkhead(ResilienceProperties properties) {
        return Bulkhead.of(ACCOUNT_SERVICE, BulkheadConfig.custom()
                .maxConcurrentCalls(properties.bulkheadMaxConcurrent())
                .build());
    }

    /**
     * {@code GET /actuator/circuitbreakers}: the state of every circuit breaker, for the demo
     * ("stop account-service and watch it go OPEN"). A custom actuator endpoint is just a bean
     * with {@code @Endpoint} and a {@code @ReadOperation} method.
     */
    @Component
    @Endpoint(id = "circuitbreakers")
    public static class CircuitBreakersEndpoint {

        private final CircuitBreakerRegistry registry;

        public CircuitBreakersEndpoint(CircuitBreakerRegistry registry) {
            this.registry = registry;
        }

        @ReadOperation
        public Map<String, Object> circuitBreakers() {
            Map<String, Object> result = new LinkedHashMap<>();
            for (CircuitBreaker breaker : registry.getAllCircuitBreakers()) {
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("state", breaker.getState().name());
                details.put("failureRate", breaker.getMetrics().getFailureRate());
                details.put("bufferedCalls", breaker.getMetrics().getNumberOfBufferedCalls());
                details.put("failedCalls", breaker.getMetrics().getNumberOfFailedCalls());
                details.put("notPermittedCalls", breaker.getMetrics().getNumberOfNotPermittedCalls());
                result.put(breaker.getName(), details);
            }
            return result;
        }
    }
}
