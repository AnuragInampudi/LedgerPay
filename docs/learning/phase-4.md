# Phase 4 — API gateway: what was built and what to learn from it

## 1. What was built

| Piece | Where | Purpose |
|---|---|---|
| Routes | `api-gateway/src/main/resources/application.yml` | Path → service, with a circuit breaker each |
| Edge security | `config/SecurityConfig` | JWT check, admin area, public paths, CORS |
| Circuit breakers | `config/CircuitBreakerConfig`, `GatewayProperties` | One breaker per backend, 503 fallback |
| Filters | `filter/CorrelationIdForwardingFilter`, `filter/RequestLoggingFilter`, `config/FilterConfig` | Correlation ID to backends; access log |
| Own endpoints | `api/GatewayEndpoints` | `/fallback/{service}` and the blocked paths |
| Shared decoder | `platform-common`: `LedgerPayJwtDecoders`, `ResourceServerProperties` | The same token checks in every service |
| Tests | `ApiGatewayTest` (28), `LedgerPayJwtDecodersTest` (9) | WireMock backends, real port, real JWT verification |

Verified in Docker: login **through the gateway** (port 8080) works; `scripts/verify-apps` runs 17 checks.

## 2. What an API gateway is for

Without one, a client must know five host:port pairs, every service must handle CORS and be
reachable from outside, and there is no single place to stop bad requests.

A gateway is a **reverse proxy with application knowledge**: clients talk to one address, and it

1. **routes** by path to the right service;
2. handles **cross-cutting concerns** once: authentication, CORS, correlation IDs, access logging;
3. **hides** what must not be public;
4. **protects** clients from failing services (timeouts, circuit breaker, fallback).

It must stay *thin*: no business rules, no database. "Is this your account?" needs data, so it
belongs to account-service.

## 3. Spring Cloud Gateway Server Web MVC

There are two flavours of Spring Cloud Gateway: the original on WebFlux (reactive, non-blocking)
and **Server Web MVC** on the servlet stack. We use the second: ordinary blocking code, the same
`Filter` and Spring Security model as every other service, and — with
`spring.threads.virtual.enabled=true` — a cheap virtual thread per request instead of a scarce
platform thread.

### A route = predicates + filters + URI

```yaml
- id: account-service
  uri: ${ledgerpay.gateway.targets.account-service}     # lb://account-service
  predicates:
    - Path=/api/v1/accounts/**,/api/v1/admin/accounts/**
  filters:
    - name: CircuitBreaker
      args:
        id: account-service
        fallbackUri: forward:/fallback/account-service
```

- **Predicate**: *does this request belong to the route?* (`Path`, `Method`, `Header`, …)
- **Filter**: change the request or response, or wrap the call (`StripPrefix`, `CircuitBreaker`, …)
- **URI**: where to send it. `lb://account-service` means "ask the load balancer for an instance
  of the service with that Eureka name".

Routes are tried top to bottom; the first match wins.

### Client-side load balancing
The gateway holds a copy of the Eureka registry. For `lb://account-service` Spring Cloud
LoadBalancer picks one registered instance (round-robin by default) and the request goes
straight to it. No central load balancer is involved. The copy is refreshed every 30 s, so right
after a service starts the gateway may not know it yet — `verify-apps` retries for that reason.

### What is forwarded
All request headers except *hop-by-hop* headers (`Connection`, `Keep-Alive`,
`Transfer-Encoding`, `Upgrade`, …), which describe one network connection and are removed by the
gateway's built-in filters. The `Authorization` header goes through, so the service can verify
the token itself.

## 4. Security at the edge

### Two layers, on purpose
The gateway verifies the JWT and applies coarse rules; each service verifies it **again**.
If the gateway were the only check, anyone who can reach a service directly (another container,
a misconfigured network) would be unauthenticated. This is *defence in depth*.

### The shared `JwtDecoder`
`ledgerpay.security.resource-server.jwk-set-uri` switches on a `JwtDecoder` bean from
`platform-common`. It downloads auth-service's public key **lazily** — on the first token, not
at start-up — and caches it, so the gateway starts even when auth-service is down. Validators
check `exp`, `iss` and `aud`. The gateway test covers: no token, garbage, expired, another
audience, and a token **signed by a different key that claims our key ID** (what a forger can produce).

### 401 vs 404 for hidden paths
`/internal/**` answers **404**, even to an administrator. 401 or 403 would confirm that
something exists there. The same choice is made later for "someone else's account".

### The finding of this phase: allowlist your routes
The first auth route was `Path=/api/v1/auth/**`. A test expected
`POST /api/v1/auth/service-token` to give 404 and got **200**: the wildcard route matched before
the controller meant to block it. The route now lists `/register`, `/login`, `/me` explicitly.
A wildcard exposes whatever the service has now *and whatever is added later*. This is a good
story for "tell me about a bug your tests caught".

## 5. CORS

**CORS is enforced by browsers, not servers.** A script loaded from origin A may read a response
from origin B only if B's response headers allow A. An origin is scheme + host + port, so
`http://localhost:3000` (a front end) and `http://localhost:8080` (the gateway) differ.

For non-trivial requests (custom headers such as `Authorization`, JSON bodies) the browser first
sends a **pre-flight**: `OPTIONS` with `Origin`, `Access-Control-Request-Method` and
`Access-Control-Request-Headers`. The server answers with `Access-Control-Allow-*` headers and
only then does the browser send the real request.

- Configured in **one place**, the gateway (`corsConfigurationSource`).
- Pre-flights carry no token, so `OPTIONS /**` is permitted in the security rules.
- CORS protects *users of browsers*; `curl` ignores it. It is not an authentication mechanism.
- `allowedOrigins` is an explicit list. `*` together with credentials is forbidden by the standard.

## 6. Circuit breaker, timeout, fallback

### The problem
If payment-service hangs, every request to it holds a thread and a connection until some
timeout. Enough of those and the gateway cannot serve *anything* — a failure in one service
spreads ("cascading failure").

### The three states
```
            failure rate >= 50 % of the last 20 calls
  CLOSED ─────────────────────────────────────────────► OPEN
    ▲                                                     │ after 10 s
    │  test calls succeed                                 ▼
    └────────────────────────────────────────────────  HALF_OPEN ──(test calls fail)──► OPEN
```
- **CLOSED** — calls pass, outcomes are recorded in a sliding window.
- **OPEN** — calls are *not attempted*; the fallback answers immediately. The caller is
  protected and the sick service gets room to recover.
- **HALF_OPEN** — a few test calls decide whether to close or re-open.

A **time limiter** (10 s here) turns "too slow" into a failure. The **fallback** is a
`forward:/fallback/{service}` to a controller returning `503 SERVICE_UNAVAILABLE` as ProblemDetail.

Details worth knowing:
- One breaker **per backend**, so a dead notification-service does not block payments (tested).
- A backend answering **4xx is not a failure**: a 401 from login passes through untouched (tested).
- `minimumNumberOfCalls` equals the window size: without it, one failure out of one call is "100 %".
- After the forward the original path is in the request attribute
  `RequestDispatcher.FORWARD_REQUEST_URI`; the fallback reports that, not `/fallback/...`.

### Why configured in Java
Spring Cloud CircuitBreaker creates the breakers through a factory; a `Customizer` bean sets the
defaults. The more familiar `resilience4j.*` YAML properties come from a separate Resilience4j
starter built for Spring Boot 3, which is only an optional dependency here. See ADR-0008.

## 7. Servlet filter order

```
HIGHEST_PRECEDENCE       CorrelationIdFilter            decide the ID, put it in the MDC, echo it
HIGHEST_PRECEDENCE + 1   RequestLoggingFilter           one access-log line, in a finally block
HIGHEST_PRECEDENCE + 2   CorrelationIdForwardingFilter  expose the ID as a request header
-100                     Spring Security filter chain
                         DispatcherServlet → gateway route → backend
```

`CorrelationIdForwardingFilter` exists because an `HttpServletRequest` is read-only: a generated
ID is in the MDC but not in the request headers the proxy copies. The filter wraps the request
in an `HttpServletRequestWrapper` whose `getHeader` answers with the ID — the standard way to
"add" a header to a servlet request. Test: the ID in the client's response equals the one the
backend received.

## 8. Testing a gateway with WireMock

- `@SpringBootTest(webEnvironment = RANDOM_PORT)` + the JDK `HttpClient`: real HTTP in, real HTTP out.
- **WireMock** plays every backend. `stubFor(...)` defines answers; `verify(...)` asserts what
  the backend received — including `verify(0, ...)`: "this request must never have arrived".
- `@DynamicPropertySource` points each route target at WireMock's random port.
- Failure simulation: `withFault(Fault.CONNECTION_RESET_BY_PEER)`, `withFixedDelay(4000)`, and a
  target on port 1 (nothing listens there).
- WireMock also serves the JWKS, and `TestTokens` signs tokens with a key generated for the run —
  so the gateway's real verification path is tested, with no key in the repository.

## 9. Common pitfalls

1. Wildcard routes that expose more than intended.
2. Trusting the gateway alone and skipping verification in services.
3. Configuring CORS in every service (duplicated headers break browsers) or with `*`.
4. Forgetting that pre-flight `OPTIONS` requests have no token.
5. No timeout: a circuit breaker without a time limiter does not help against *slow* services.
6. Counting 4xx responses as failures and opening the breaker on user errors.
7. Business logic creeping into the gateway.
8. Logging query strings or headers at the edge.
9. Expecting a newly started service to be routable instantly (registry caches).

## 10. Ten likely interview questions, with model answers

**1. Why put an API gateway in front of microservices?**
One entry point for clients; authentication, CORS, correlation IDs and access logging done once;
internal endpoints hidden; and resilience at the edge with timeouts and circuit breakers. The
cost is an extra hop and a component that must be highly available.

**2. How does a request get from the gateway to a service instance?**
A route's path predicate matches; its URI is `lb://service-name`. Spring Cloud LoadBalancer looks
up the instances registered in Eureka (from a local cache) and picks one, and the gateway proxies
the request there, forwarding headers except hop-by-hop ones.

**3. If the gateway validates the JWT, why do services validate it again?**
Defence in depth. Services may be reachable without passing the gateway. Each one also needs
the claims — the user ID for ownership checks — and must not accept them unverified.

**4. Explain the circuit breaker states.**
Closed: calls pass and are measured. Open: after the failure rate crosses the threshold, calls
fail fast to a fallback for a wait period. Half-open: a limited number of trial calls; success
closes it, failure re-opens it.

**5. What is the difference between a timeout, a retry and a circuit breaker?**
A timeout bounds one call. A retry repeats a failed call, which is only safe for idempotent
operations. A circuit breaker stops calling a dependency that keeps failing. They combine:
timeouts produce failures, retries absorb blips, the breaker handles sustained outages.

**6. What is CORS and where do you configure it?**
A browser rule: cross-origin responses are readable only if the server allows the calling
origin, checked with a pre-flight `OPTIONS` for non-simple requests. I configure it once, at the
gateway, with an explicit origin list.

**7. How do you keep internal endpoints from being exposed?**
The gateway has no route for `/internal/**` and answers 404 itself; routes are allowlists of
exact paths; and the services additionally require a service token with scope `internal`.

**8. Tell me about a bug your tests found.**
My auth route was `/api/v1/auth/**`. A test asserting that the service-token endpoint returns
404 through the gateway got 200 — the wildcard was routing it. I changed the route to list the
three public paths and kept the test.

**9. Why the MVC flavour of Spring Cloud Gateway and not the reactive one?**
The whole system is servlet-based, so filters, security and error handling are shared with the
other services. With virtual threads, blocking I/O no longer ties up platform threads, which
removes the main scalability argument for going reactive here.

**10. How do you trace one request across services?**
The first filter at the edge takes or creates a correlation ID, puts it in the logging MDC,
returns it to the client and forwards it as a header. Every service does the same, and events
carry it as a JMS property, so one ID finds all log lines.

## 11. Try it yourself

1. `.\scripts\build-images.ps1`, `.\scripts\up.ps1 infra platform apps`, `.\scripts\verify-apps.ps1`.
2. In `http/auth.http` switch the environment to `gateway` and run the requests against port 8080.
3. `docker stop ledgerpay-auth-service`, then log in through the gateway: a 503 ProblemDetail.
   Repeat 20 times and watch the answers become instant (breaker open). Start it again and wait 10 s.
4. `docker logs ledgerpay-api-gateway` — find the access-log lines and their correlation IDs,
   then find the same ID in `docker logs ledgerpay-auth-service`.
5. Open http://localhost:8080/swagger-ui.html.
6. Change the auth route back to `Path=/api/v1/auth/**` and run `ApiGatewayTest`.

## 12. Study before Phase 5

Phase 5 is the ledger — the heart of the project.
- Double-entry bookkeeping: debit, credit, journal, why every journal sums to zero.
- Database transactions and isolation levels; what Oracle's default (`READ COMMITTED`) allows.
- Pessimistic locking (`SELECT … FOR UPDATE`) vs optimistic locking (`@Version`).
- Deadlocks, and why locking rows in a fixed order prevents them.
- Transaction propagation, especially `REQUIRES_NEW`.
- The N+1 select problem, `JOIN FETCH` and `@EntityGraph`.
