# ADR-0008: One API gateway that verifies tokens, with allowlisted routes

- **Status:** Accepted
- **Date:** 2026-11-29
- **Phase:** 4

## Context

Five business services run on five ports. A client should not need to know them, an
unauthenticated request should not reach any of them, and the service-to-service endpoints
(`/internal/**`, service tokens) must not be reachable from outside at all.

## Decision

1. **All external traffic enters through `api-gateway`** (Spring Cloud Gateway Server Web MVC,
   port 8080). Routes are declared in its `application.yml`; targets are `lb://service` URIs
   resolved through Eureka, replaceable by plain URLs per profile (Kubernetes).
2. **The gateway is an OAuth2 resource server.** It verifies the JWT (signature via JWKS, expiry,
   issuer, audience) and applies coarse rules: public paths, "authenticated", and `ADMIN` for
   `/api/v1/admin/**`. **Services verify the token again** and apply the fine-grained rules
   that need data (ownership). This is defence in depth, not duplication by accident.
3. **Routes are allowlists.** The auth route names `/register`, `/login` and `/me` — not
   `/api/v1/auth/**`.
4. **`/internal/**` and `/api/v1/auth/service-token` answer 404** from the gateway itself, with
   or without a token.
5. **One circuit breaker per backend** with a forward fallback that returns
   `503 SERVICE_UNAVAILABLE` as ProblemDetail. Window 20 calls, 50 % failure threshold, 10 s open,
   3 half-open calls, 10 s timeout — configured in Java through Spring Cloud CircuitBreaker's
   `Customizer`, from a validated properties record.
6. **CORS is configured only here** (default: `http://localhost:3000`).
7. The gateway forwards the correlation ID and the `Authorization` header, and logs one line per
   request (method, path, status, duration) without query string, headers or bodies.

## Why the allowlist (a finding from the tests)

The first version used `Path=/api/v1/auth/**`. The gateway test
`serviceTokenEndpoint_returns404` failed: the route matched before the controller that was
meant to block the path, so the service-token endpoint was exposed. A wildcard route exposes
everything a service has today *and everything it gains tomorrow*. Listing exact paths makes
exposure a deliberate act.

## Alternatives considered

| Option | Why not |
|---|---|
| Reactive Spring Cloud Gateway (WebFlux) | The better-known flavour and more scalable per thread. It needs the reactive stack; the spec asks for the Web MVC flavour, and with virtual threads the blocking model is easy to reason about. |
| No gateway; clients call services directly | Every service would need CORS, would be exposed, and `/internal` would be protected only by scope checks. |
| Gateway verifies tokens, services trust it blindly | Less work per request, but anyone who reaches a service directly inside the network is then unauthenticated. |
| Routes in the Config Server | Could be changed without rebuilding. But routes define what is exposed, and the tests must run against the same routes that ship; they stay in the jar. Only targets and CORS origins are overridable. |
| Resilience4j via `resilience4j-spring-boot` properties | That starter is an optional dependency in Spring Cloud CircuitBreaker 5.0.3 and targets Spring Boot 3. The `Customizer` approach uses only what the Spring Cloud starter guarantees. |

## Consequences

- **Good:** one address for clients; unauthenticated traffic stops at the edge; internal
  endpoints are invisible; a failing service yields a fast, well-formed 503 instead of hanging requests.
- **Bad:** the gateway is a single point of failure and adds a network hop. In Kubernetes it
  would run with several replicas.
- **Bad:** every new public endpoint needs a line in the gateway's route list — by design, but
  it is one more place to change.
- **Bad:** the token is verified twice per request (gateway and service). The cost is a
  signature check with a cached key.
- **Bad:** no rate limiting yet. It belongs here and would also close the login-lockout race
  noted in ADR-0006.
- **Limitation:** the aggregated Swagger UI shows each service's document, but "Try it out"
  uses the server URL inside that document (the service's own address), not the gateway's.
- **Follow-up:** Swagger entries and routes for the other services are added as they are built.
