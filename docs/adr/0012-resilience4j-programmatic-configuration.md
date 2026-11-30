# ADR-0012: Resilience4j is used through its core API, not through annotations

- **Status:** Accepted
- **Date:** 2026-11-30
- **Phase:** 6

## Context

The spec asks for a circuit breaker, retry, timeouts and a bulkhead around the Feign calls to
account-service, with settings under `resilience4j.*`, and adds: *"If annotation-based
Resilience4j isn't available for Boot 4, wrap calls programmatically … document whichever
approach is used."*

Findings at build time:

- `spring-cloud-starter-circuitbreaker-resilience4j` 5.0.3 brings the Resilience4j **core**
  modules (2.3.0). Its Spring Boot integration, `resilience4j-spring-boot3`, is only an optional
  dependency and targets Spring Boot 3.
- A `resilience4j-spring-boot4` artifact exists on Maven Central, but it is not managed by the
  Spring Cloud 2025.1.5 BOM and was not evaluated.

## Decision

1. payment-service depends on `resilience4j-circuitbreaker`, `-retry` and `-bulkhead` (versions
   from the Spring Cloud BOM) and builds the objects in `ResilienceConfig` from a validated
   properties record, `ledgerpay.resilience.account-service.*`.
2. `AccountGateway.protect` composes them explicitly:
   `Retry( CircuitBreaker( Bulkhead( call ) ) )`.
3. Timeouts are Feign's HTTP timeouts (connect 1 s, read 2 s) rather than a `TimeLimiter`.
4. **Failure classification** is one predicate: HTTP 5xx (`AccountServiceUnavailableException`)
   and I/O errors (`feign.RetryableException`) are retried and counted by the circuit breaker;
   HTTP 4xx (`AccountServiceRejection`) is neither.
5. A small custom actuator endpoint, `GET /actuator/circuitbreakers`, shows the breaker states.
6. The gateway (Phase 4) uses Spring Cloud CircuitBreaker's `Customizer` for the same reason.

Values: retry 3 attempts with 200 ms × 2 backoff; circuit breaker window 20, 50 %, open 10 s,
3 half-open calls; bulkhead 20 concurrent calls.

## Alternatives considered

| Option | Why not |
|---|---|
| `@CircuitBreaker` / `@Retry` annotations with `resilience4j.*` YAML | Needs a Resilience4j Spring Boot starter for Boot 4; not provided by the Spring Cloud release train in use. Adding an unmanaged starter would be a technology decision outside the spec. |
| `spring.cloud.openfeign.circuitbreaker.enabled=true` | Wraps each Feign method in a circuit breaker with a fallback. It gives no explicit place to say "4xx is not a failure" and "retry only these errors", which is the heart of this service. |
| Spring Retry | Covers retry only. |
| A `TimeLimiter` | It needs the call to run on another thread; an HTTP read timeout achieves the same bound with less machinery. |

## Consequences

- **Good:** the order of the decorators and the classification of failures are visible in a few
  lines of plain Java, with no proxy and no annotation processing — easy to explain and to unit-test
  with real Resilience4j objects (`ClientLayerTest`).
- **Good:** only artifacts managed by the Spring Cloud BOM are used.
- **Bad:** the property names differ from the well-known `resilience4j.*` ones (a deviation
  from the spec's wording), and there are no Micrometer metrics for the breakers.
- **Bad:** the custom endpoint shows less than Resilience4j's own actuator endpoints would.
- **Follow-up:** evaluate `resilience4j-spring-boot4` once the Spring Cloud release train manages it.
