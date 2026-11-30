# LedgerPay — Progress

Last updated: 2026-11-30

## Phases

- [x] **Phase 0 — Repository bootstrap** — done 2026-11-29
- [x] **Phase 1 — `platform-common` + `event-contracts` (TDD)** — done 2026-11-29
- [x] **Phase 2 — `config-server` + `discovery-server`** — done 2026-11-29
- [x] **Phase 3 — `auth-service`** — done 2026-11-29
- [x] **Phase 4 — `api-gateway`** — done 2026-11-29
- [x] **Phase 5 — `account-service`** — done 2026-11-30
- [x] **Phase 6 — `payment-service`** — done 2026-11-30
- [x] **Phase 7 — `notification-service`** — done 2026-11-30
- [x] **Phase 8 — `batch-service`** — done 2026-11-30
- [x] **Phase 9 — End-to-end + observability polish** — done 2026-11-30
- [x] **Phase 10 — Jenkins CI/CD** — done 2026-11-30
- [x] **Phase 11 — Kubernetes (kind + Helm)** — done 2026-11-30
- [x] **Phase 12 — Docs & interview prep** — done 2026-11-30, tagged `v1.0.0`

## Phase 0 — Definition of Done (all met, 2026-11-29)

| DoD item | Status | Evidence |
|---|---|---|
| `./mvnw -B verify` green | **Done** | 11 reactor modules SUCCESS, 8 context-load tests pass, JaCoCo check passes; `-P it,e2e` also green (12 modules) |
| `docker compose --profile infra up -d` → Oracle healthy | **Done** | `ledgerpay-oracle` healthy, ~1.1 GB of its 2 GB limit |
| 5 schemas exist (verified by a script) | **Done** | `verify-infra` prints `5 schemas exist: ACCOUNT AUTH BATCH NOTIFY PAYMENT` |
| ActiveMQ console reachable | **Done** | HTTP 401 (login required) on :8161, container healthy, ~170 MB |
| Mailpit UI reachable | **Done** | HTTP 200 on :8025 |

Both `scripts/verify-infra.ps1` and `scripts/verify-infra.sh` (Git Bash) print `Infra verified.`
Docker Desktop 29.9.3 (WSL2), 16 GB assigned to Docker.

### Fixed while verifying
- `verify-infra.ps1`: piping SQL from PowerShell into `docker exec` prepended a byte-order mark that SQL*Plus rejected. The query file is now copied into the container (`docker cp`) and run there.
- `verify-infra.sh`: Git Bash rewrote the `/` in `sqlplus / as sysdba` into a Windows path. The script now sets `MSYS_NO_PATHCONV=1`.
- `.ps1` scripts use `Push-Location` / `Pop-Location`, so they no longer leave your terminal in `infra`.
- The three assumptions that were unverified (Oracle user names, env placeholders in `activemq.xml`, healthchecks) all held.

## Phase 1 — Definition of Done (all met, 2026-11-29)

| DoD item | Status | Evidence |
|---|---|---|
| ≥ 90 % coverage on both modules | **Done** | `platform-common` 98.2 % lines (215 / 219), `event-contracts` 100 % (14 / 14); the JaCoCo gate for these modules is set to 0.90 over all classes |
| Red → green commits for `Money` and Luhn | **Done** | `test(common): add failing tests for Money…` → `feat(common): implement Money…`; same pair for Luhn + masking |
| Learning notes | **Done** | `docs/learning/phase-1.md` (records, sealed types, BigDecimal pitfalls, equals/hashCode, 10 interview questions) |
| Build | **Done** | `./mvnw -B clean verify -Pit` green: 176 tests in `platform-common`, 20 in `event-contracts`, 8 context-load tests |

ADRs added: 0002 (shared `event-contracts` module), 0003 (Money as `BigDecimal`, string in JSON).

### Phase 1 decisions and deviations
1. **`platform-common` depends on Spring MVC, Bean Validation, the OAuth2 resource-server starter and `spring-tx`** (not optional). Every service that uses the library is a servlet resource server, so optional dependencies would only add conditional code. `config-server` and `discovery-server` do not use the library.
2. **Starter name:** `spring-boot-starter-security-oauth2-resource-server`. The older `spring-boot-starter-oauth2-resource-server` still exists in Boot 4.0 but is marked deprecated in its POM.
3. **Jackson 3 API** confirmed against the jars: `tools.jackson.databind.ValueSerializer` / `ValueDeserializer`, `JsonGenerator.writeStringProperty`, `JsonNode.isString()` / `stringValue()`.
4. **Structured logs:** Spring Boot's built-in `StructuredLogEncoder` with the `ecs` format, selected inside `logback-base.xml` for the `docker` and `k8s` profiles. No extra JSON-encoder library.
5. **`PageResponse<T>` has no Spring Data dependency.** Services build it from a `Page` themselves, which keeps the library free of JPA.
6. **`UserIdMdcFilter` is not auto-registered.** It must run after authentication, so each service adds it to its own security filter chain (Phase 3 onward).
7. **Money JSON rejects numeric amounts** (`"amount": 10.5` → 400). Stricter than the spec's "amounts are strings", on purpose.
8. **`CorrelationIdFilter` only accepts `[A-Za-z0-9._-]{1,64}`** from the incoming header and otherwise generates a UUID, to prevent log injection.
9. **Not in Phase 1, moved to Phase 3:** ProblemDetail responses for errors raised *inside the security filter chain* (missing or invalid token → 401/403). Controller-level `AccessDeniedException` / `AuthenticationException` are already handled.
10. **Feign and JMS correlation-ID propagation** (spec 6.2) are added with their technologies in Phases 6 and 3/7.

## Phase 2 — Definition of Done (all met, 2026-11-29)

| DoD item | Status | Evidence |
|---|---|---|
| Both start via Compose `platform` profile | **Done** | `ledgerpay-config-server` and `ledgerpay-discovery-server` healthy (~205 MB and ~233 MB of 512 MB) |
| A sample client fetches config | **Done** | discovery-server is the client: its `/actuator/info` shows `info.config.source=config-server` and `file=discovery-server.yml`, values that exist only in `config-repo/` |
| Tests green | **Done** | `config-server` 5 tests (incl. `GET /payment-service/default` returns `ledgerpay.limits.*`, 401 without login), `discovery-server` 3 tests |
| Verified by script | **Done** | `scripts/verify-platform.ps1` and `.sh` both print `Platform verified.` |

ADRs added: 0004 (native Config Server, config first), 0005 (Dockerfile with layered jars).

### Phase 2 decisions and deviations
1. **Images: one root `Dockerfile` with layered jars**, not `spring-boot:build-image` (spec 11 says pick one). The jar is built on the host first; `scripts/build-images` does both steps. See ADR-0005.
2. **Config first:** services find the Config Server by `CONFIG_SERVER_URL`; the Config Server does not register with Eureka. See ADR-0004.
3. **`spring.config.import` is `optional:`**, so services and tests start without a Config Server. `/actuator/info` shows whether configuration really came from it.
4. **The "sample client" is discovery-server itself**, not a throw-away module.
5. **Config Server credentials have no default** (`CONFIG_SERVER_USER` / `CONFIG_SERVER_PASSWORD`); it will not start without them. `scripts/run` loads `infra/.env` for local runs.
6. **Eureka is not password-protected.** The spec does not ask for it; its port is published on `127.0.0.1` only. Listed as a hardening item for the interview notes.
7. **Per-service files in `config-repo/`** for services not built yet contain only an `info.config.file` marker; each phase fills in its own file. `payment-service.yml` already has the limits the spec's Config Server test asks for.
8. **JSON logs for these two services** come from `logging.structured.format.console=ecs` under the `docker`/`k8s` profiles (they do not use `platform-common`, so not from `logback-base.xml`).
9. **`discovery-server` test uses a real port and the JDK `HttpClient`**: Eureka's REST API is served by Jersey, which MockMvc cannot reach.

## Phase 3 — Definition of Done (all met, 2026-11-29)

| DoD item | Status | Evidence |
|---|---|---|
| Everything in spec 8.4 | **Done** | six endpoints, two security filter chains, `JwtTokenService`, `RsaKeyProperties`, `UserService`, `LoginAttemptService`, `@StrongPassword`, Flyway V1–V3, seeding, `UserRegistered` through the outbox to JMS |
| All listed tests green | **Done** | password policy (parameterized), lockout after 5 failures + auto-unlock with a controlled `Clock`, token claims + verification against JWKS, duplicate e-mail → 409, `@WebMvcTest` validation errors, `@DataJpaTest` on Testcontainers Oracle incl. unique constraint |
| `.http` file | **Done** | `http/auth.http`: register, login, me, service-token, lockout, admin unlock |
| Learning notes | **Done** | `docs/learning/phase-3.md` (filter chain, RS256 vs HS256, BCrypt, method security, transactions) |
| Build | **Done** | `./mvnw -B clean verify -Pit` green: auth-service 77 unit/slice tests + 21 integration tests on Oracle and ActiveMQ containers; `domain`+`service` line coverage 94.4 % from unit tests alone |
| Runs in Docker | **Done** | `scripts/verify-apps.ps1` and `.sh`: 11 checks pass (healthy, registered in Eureka, config from Config Server, register/login/me, JWKS, admin login, service token) |

ADRs added: 0006 (RS256 JWT + JWKS), 0007 (transactional outbox).

### Phase 3 decisions and deviations
1. **Lockout answers HTTP 423 `ACCOUNT_LOCKED`**; a disabled account answers 403 `ACCOUNT_DISABLED`; wrong e-mail and wrong password both answer 401 `INVALID_CREDENTIALS`. The spec names no status codes for these.
2. **Seeding is an `ApplicationRunner`** (`DataSeeder`), on in the `local`, `docker` and `k8s` profiles, off in tests. Passwords come from `AUTH_ADMIN_PASSWORD`, `AUTH_DEMO_CUSTOMER_PASSWORD`, `PAYMENT_SERVICE_CLIENT_SECRET` with no defaults. Demo customers: `alice@ledgerpay.dev`, `bob@ledgerpay.dev`.
3. **`SERVICE_CLIENTS.ENABLED` is an Oracle 23ai `BOOLEAN`**, not `NUMBER(1)`: Hibernate 7 expects the native type and schema validation rejected `NUMBER(1)`.
4. **`hibernate.type.preferred_instant_jdbc_type=TIMESTAMP`** so `Instant` maps to `TIMESTAMP(6)` (UTC) as the spec requires, not `TIMESTAMP WITH TIME ZONE`.
5. **Public IDs (UUID) are stored as `VARCHAR2(36)`**, readable in SQL tools.
6. **`OUTBOX_EVENTS` has two extra columns**, `CORRELATION_ID` and `OCCURRED_AT`, needed for the JMS properties.
7. **The outbox publisher sends JMS inside its database transaction** — the one documented exception to "no remote calls inside a transaction". Reason and limits are in ADR-0007.
8. **Outbox code is per service** (auth now; payment and batch get their own copies), not in `platform-common`. See ADR-0007.
9. **BCrypt strength is configurable** (`ledgerpay.security.password.bcrypt-strength`, 12 by default, 4 in tests).
10. **No private key in the repository, not even for tests**: tests generate a key pair at run time.
11. **`platform-common` gained `SecurityProblemHandler` and `ProblemDetailFactory`** (the item moved here from Phase 1): 401/403 raised inside the filter chain now use the ProblemDetail format.
12. **`scripts/build-images` now always builds every service image**; the per-profile argument produced an invalid Compose project when a service's dependencies were in another profile.
13. **Registration through the outbox also covers seeded users**, so notification-service will learn their contact details.

### Phase 3 known limitations (also in ADR-0006)
- A JWT cannot be revoked before it expires (15 min). No refresh tokens (not in the spec).
- The lockout counter is not protected against many *simultaneous* wrong guesses; gateway rate limiting would be the fix.
- One signing key; rotation is possible by design (`kid`) but not implemented.
- The 401 for a failed service-token request sends `WWW-Authenticate: Bearer` although that endpoint uses Basic.
- auth-service uses about 400 MB of its 512 MB container limit at idle. It runs, but there is little headroom.

## Phase 4 — Definition of Done (all met, 2026-11-29)

| DoD item | Status | Evidence |
|---|---|---|
| Login through gateway works | **Done** | `scripts/verify-apps` (PowerShell and Git Bash): login and `/me` through port 8080 in Docker, via Eureka `lb://` routing |
| Tests from spec 8.3 green | **Done** | `ApiGatewayTest`, 28 tests with WireMock backends on a real port: routing, `/internal/**` blocked, missing JWT → 401, fallback → 503 ProblemDetail, plus forged/expired tokens, admin 403, correlation ID, circuit breaker opening, CORS |
| Routes, JWT validation, correlation, fallbacks, CORS, Swagger aggregation | **Done** | see `api-gateway/`; aggregated Swagger UI lists auth-service so far |
| Build | **Done** | `./mvnw -B clean verify -Pit` green |

ADR added: 0008 (gateway, edge security, allowlisted routes).

### Phase 4 decisions and deviations
1. **The auth route is an allowlist** (`/register`, `/login`, `/me`), not `/api/v1/auth/**` as in the spec table. A test showed the wildcard exposed `/api/v1/auth/service-token`.
2. **`/api/v1/auth/service-token` answers 404 at the gateway**, like `/internal/**`. Services call auth-service directly for service tokens.
3. **Admin routes are split by owner**, not only `/api/v1/admin/jobs/**`: `/admin/users` → auth, `/admin/accounts` → account, `/admin/notifications` → notification, `/admin/jobs` and `/admin/recon` → batch. The gateway requires `ADMIN` for all of `/api/v1/admin/**`.
4. **Circuit breakers are configured in Java** (`Customizer<Resilience4JCircuitBreakerFactory>`) from `ledgerpay.gateway.circuit-breaker.*`, not with `resilience4j.*` YAML. `resilience4j-spring-boot3` is only an optional dependency of Spring Cloud CircuitBreaker 5.0.3 and targets Boot 3. (A `resilience4j-spring-boot4` artifact exists on Maven Central; to be evaluated in Phase 6, where `/actuator/circuitbreakers` is needed.)
5. **Routes live in the gateway jar**, with only targets and CORS origins overridable from `config-repo`. `config-repo/api-gateway-k8s.yml` replaces the `lb://` targets with service DNS names.
6. **Gateway timeout is 10 s** per backend call (1 s in tests).
7. **Hop-by-hop headers** are stripped by Gateway MVC's built-in filters; no custom code.
8. **`platform-common` gained the shared `JwtDecoder`** (`ledgerpay.security.resource-server.jwk-set-uri`); auth-service reuses its claim validator.
9. **WireMock 3.13.2** (`wiremock-standalone`, test scope) added, as named in the spec.

### Phase 4 known limitations
- No rate limiting at the gateway.
- Aggregated Swagger UI: "Try it out" calls the service address written in each document, not the gateway.
- Memory at idle: gateway about 260 MB, auth-service about 435 MB of a 512 MB limit.

## Phase 5 — Definition of Done (all met, 2026-11-30)

| DoD item | Status | Evidence |
|---|---|---|
| Concurrency IT proves no negative balance and no deadlocks | **Done** | `LedgerIT` on Oracle: 100 parallel transfers of 10.00 from 1000.00 → 100 posted, balance exactly 0; 150 parallel → exactly 100 posted and 50 refused; 50 A→B + 50 B→A at once → 100 posted, no deadlock |
| Ledger invariant holds | **Done** | SQL checks in `LedgerIT`: no unbalanced journal, no account whose balance differs from its ledger sum, sum of all balances = 0 |
| Idempotency IT | **Done** | same reference 20× concurrently → one journal, 20 identical results |
| N+1 test | **Done** | statement page of 20 lines: 3 SQL statements with the entity graph, 22 without (Hibernate statistics) |
| Security slice tests | **Done** | other user's account → 404; missing scope on `/internal/**` → 403; customer on admin endpoints → 403 |
| Everything in spec 8.5 | **Done** | 9 endpoints, sealed `TransferResult`, ordered pessimistic locks, `REQUIRES_NEW` audit, optimistic `If-Match`, Flyway V1–V3 |
| Learning notes | **Done** | `docs/learning/phase-5.md` |
| Build | **Done** | `./mvnw -B clean verify -Pit` green: account-service 95 unit/slice tests + 20 integration tests; `domain`+`service` coverage 94.4 % from unit tests alone, 96.2 % with integration tests |
| Runs in Docker | **Done** | `scripts/verify-apps` (both shells): 25 checks incl. deposit, idempotent replay, internal transfer with a service token, statement through the gateway |

ADRs added: 0009 (double-entry ledger), 0010 (locking and idempotency).

### Phase 5 decisions and deviations
1. **The transactional method is `LedgerPostingService.transfer`**; `TransferService` (the name in the spec) wraps it without a transaction to recover from the duplicate-reference race and to audit rejections after the locks are released.
2. **Rejection audit is written after the posting transaction ends**, still in `REQUIRES_NEW`. Writing it while holding row locks could exhaust the connection pool under load (ADR-0010).
3. **Two extra `TransferResult` outcomes**: `SourceAccountNotFound` and `DestinationAccountNotFound`. `NotOwner` and `SourceAccountNotFound` both map to the same 404; an unknown destination is 422.
4. **A reference reused with a different amount answers 409 `REFERENCE_REUSED`** instead of being treated as a replay.
5. **Deposits use the journal reference for idempotency** (`DEP-<Idempotency-Key>`); there is no separate idempotency table in this service.
6. **`ACCOUNT_NUMBER` and `CURRENCY` are `VARCHAR2`, not `CHAR`** (padding breaks schema validation for `String`).
7. **System funding accounts are seeded by Flyway `V2`** with fixed, Luhn-valid numbers `900000000019/27/35`; customer numbers start with 1–8.
8. **`V3` grants `SELECT` to `BATCH` only if that user exists**, so the same migration runs in the test database.
9. **Admin `GET /api/v1/admin/accounts/{id}`** was added (not in the spec) so an administrator can read the version needed for `If-Match`; it is returned as an `ETag`.
10. **Money in responses is `{"amount": "…", "currency": "…"}`**; requests take flat `amount` and `currency` strings as in the spec. Amounts must match `^\d{1,13}(\.\d{1,2})?$`.
11. **Page size is capped at 100.**
12. **account-service has no JMS dependency**: it publishes no events.

### Phase 5 known limitations
- "Max 5 accounts" is a count check without a lock; two simultaneous opens could exceed it.
- Transfers on one account are serialised by the row lock; a very hot account is a bottleneck.
- No `REVERSAL` endpoint yet (the journal type exists).
- account-service uses about 410 MB of its 512 MB container limit at idle.

## Phase 6 — Definition of Done (all met, 2026-11-30)

| DoD item | Status | Evidence |
|---|---|---|
| All WireMock resilience scenarios green | **Done** | `PaymentFlowIT`: 503, 503, 201 → `COMPLETED` after 3 requests; constant 503 → circuit `OPEN`, next payment not attempted; slow answer → read timeout → `PENDING_VERIFICATION`; 422 → `FAILED` with exactly 1 request |
| Idempotency concurrency test green | **Done** | 10 identical requests at once → 1 payment, 1 transfer call; replay returns the same body with `Idempotent-Replayed: true`; different body → 422 |
| Outbox IT with ActiveMQ | **Done** | `PaymentCompleted` / `PaymentFailed` arrive on `payment.events` with `eventType`, `eventId`, `correlationId` |
| Verification job IT | **Done** | lookup 200 → `COMPLETED`; 404 after 2 min → transfer resent with the same reference; 5 looks → `FAILED(VERIFICATION_TIMEOUT)` |
| Config refresh IT | **Done** | changed `ledgerpay.limits.daily-amount` + `ContextRefresher.refresh()` → limits endpoint shows the new value |
| Mermaid sequence diagram | **Done** | `docs/diagrams/payment-flow.md` (payment flow, recovery, state machine) |
| Unit tests (TDD) | **Done** | state machine legal/illegal transitions (parameterized), each `LimitRule`, request-hash canonicalisation, `ServiceTokenProvider` refresh timing with a controlled clock |
| Learning notes | **Done** | `docs/learning/phase-6.md` |
| Build | **Done** | `./mvnw -B clean verify -Pit` green: payment-service 92 unit tests + 22 integration tests; `domain`+`service` coverage 97.7 % from unit tests alone |
| Runs in Docker | **Done** | `scripts/verify-apps` (both shells): 31 checks incl. a payment through the gateway, its replay, the resulting balance, limits and the circuit-breaker endpoint |

ADRs added: 0011 (payment orchestration, unknown outcome), 0012 (Resilience4j through its core API).

### Phase 6 decisions and deviations
1. **Resilience4j is configured in Java** from `ledgerpay.resilience.account-service.*`, not with `resilience4j.*` properties and annotations (the case the spec allows for; ADR-0012). `GET /actuator/circuitbreakers` is a small custom endpoint.
2. **HTTP timeouts are Feign's** (connect 1 s, read 2 s); there is no separate `TimeLimiter`.
3. **A new payment always answers 201**, also when its status is `FAILED` or `PENDING_VERIFICATION`; refusals before a payment exists are 4xx and release the idempotency key.
4. **The source account is looked up before the payment is created** (`GET /internal/v1/accounts/{id}/owner`): not found or not the caller's → 404; account-service unreachable → 503 and nothing is stored. account-service's owner response gained `accountNumber` for the self-transfer rule.
5. **`LimitProperties` has two values** (`daily-amount`, `single-transfer-max`); "max accounts per customer" lives in account-service.
6. **Limits are refreshed through a `@RefreshScope` holder (`LimitSettings`)**, because a record cannot be proxied.
7. **Payment list filtering uses two derived queries** (with and without status) instead of a `Specification`.
8. **`PAYMENTS` has an extra column `SOURCE_ACCOUNT_MASKED`**; the full source account number is not stored in this service.
9. **`Money.amountText()`** was added to `platform-common`: amounts read back from Oracle lose trailing zeros, and events must say `250.00`, not `250`.
10. **`config-repo/payment-service.yml` exposes `refresh` and `circuitbreakers`**: the shared `application.yml` from the Config Server overrides the exposure list packaged in the jar.
11. **`ServiceTokenProvider` uses a `volatile` cached record plus a `ReentrantLock`** (not `synchronized`: virtual threads; not only `AtomicReference`: it would not prevent parallel fetches).

### Phase 6 known limitations
- **A crash between transaction #1 and #2 leaves a payment in `PROCESSING`** and its key `IN_PROGRESS` until the key expires. No job sweeps stale `PROCESSING` rows yet.
- The daily-limit check is a `SUM` without a lock; two simultaneous payments can together exceed the limit slightly.
- Scheduled jobs run on every instance (idempotent, but wasteful); ShedLock is future work.
- No metrics for the circuit breaker beyond the custom endpoint.
- The live-refresh flow (edit `config-repo`, `POST /actuator/refresh`) is covered by an integration test but was **not** exercised by hand against the Docker stack.
- **One native JVM crash** (Windows exit code `0xC0000005`) occurred once in a Failsafe run of `PaymentFlowIT`; an immediate re-run and all later runs passed. Cause unknown.
- payment-service uses about 405 MB of its 512 MB container limit at idle.

## Phase 7 — Definition of Done (all met, 2026-11-30)

| DoD item | Status | Evidence |
|---|---|---|
| Listeners for the three queues | **Done** | `EventListeners`: `payment.events`, `statement.events`, `user.events`; transacted sessions, concurrency 2-5 |
| E-mails through SMTP | **Done** | four templates (welcome, payment completed, payment failed, statement); Mailpit receives them in the IT and in Docker |
| Idempotent consumer | **Done** | `PROCESSED_MESSAGES` (primary key = event ID) written with the history row in one transaction; IT: the same event twice → one row, one mail |
| Redelivery and DLQ | **Done** | 3 redeliveries with exponential backoff, then `DLQ.<queue>`; IT against the repository's own `activemq.xml`: broken JSON and unknown type end in the DLQ with cause `Delivery[4] exceeds redelivery policy limit` |
| History API | **Done** | `GET /api/v1/notifications` (own, paged, recipient masked), `GET /api/v1/admin/notifications/failed` (ADMIN) |
| `.http` file | **Done** | `http/notifications.http` |
| Learning notes | **Done** | `docs/learning/phase-7.md` (queue vs topic, ack modes, transacted sessions, DLQ, idempotent consumer, JMS vs Kafka, 11 interview questions) |
| Build | **Done** | `./mvnw -B clean verify -Pit` green: notification-service 24 unit tests + 8 integration tests (Oracle, ActiveMQ, Mailpit containers); `domain`+`service` line coverage 93.1 % |
| Runs in Docker | **Done** | `scripts/verify-apps` (both shells): 36 checks, incl. the welcome mail and the payment mail in Mailpit and the history through the gateway |

ADR added: 0013 (idempotent JMS consumer, send-then-record, per-queue dead-letter queues).

### Phase 7 decisions and deviations
1. **The e-mail address comes from `UserRegistered` events** (table `USER_CONTACTS`), not from a REST call to auth-service. An event for a user whose contact has not arrived yet is retried (queues are independent, so a payment event can overtake the registration event; seen once during verification, the redelivery succeeded).
2. **Send first, record second**: a crash in between gives a duplicate mail on redelivery, never a missing one (ADR-0013).
3. **Poison messages are retried too** before they reach the DLQ: ActiveMQ's client-side redelivery policy cannot skip retries per message. They are only logged differently (ERROR instead of WARN).
4. **`spring.jms.cache.enabled=false`**: listeners use ActiveMQ's connection factory directly; Spring's caching wrapper interferes with redelivery after a rollback.
5. **Mails are plain text** (`SimpleMailMessage`); templates are Java text blocks in `EmailTemplates`, no template engine (none is in the spec).
6. **On the last failed delivery a `FAILED` history row is written** so administrators can see it through the API.
7. **The IT asserts `dlqDeliveryFailureCause`, not `JMSXDeliveryCount`**: the broker's dead-letter copy starts its delivery counter again at 1.
8. **Gateway**: the notification routes existed since Phase 4; this phase added the `/docs/notification-service/**` route and the Swagger dropdown entry.

### Phase 7 known limitations
- Nothing consumes the dead-letter queues; moving messages back is a manual action in the ActiveMQ console.
- "Mail server down → `FAILED` row + DLQ" is covered by unit tests only; it was **not** exercised with a stopped Mailpit container, neither in the IT nor by hand.
- A `FAILED` row is written only when sending failed, not for poison messages or a missing contact (there is no recipient to record).
- `USER_CONTACTS` is never updated after registration (auth-service has no "change e-mail" feature).
- notification-service uses about 390 MB of its 512 MB container limit at idle.

## Phase 8 — Definition of Done (all met, 2026-11-30)

| DoD item | Status | Evidence |
|---|---|---|
| Reconciliation detects seeded corruption | **Done** | `ReconciliationJobIT`: balance changed by 5.00 → exactly 1 `BALANCE_MISMATCH` with difference 5.00; clean data → 0; journal with an extra credit → 1 `UNBALANCED_JOURNAL` |
| Statement job correct and idempotent | **Done** | `StatementJobIT`: 3 accounts with known entries → opening / closing / totals / entry count as calculated by hand; rerun of the same period → same 3 rows, no new event |
| Partitioned step on virtual threads | **Done** | step executions `statementWorker:partition0..n`, read counts add up to the number of accounts |
| `StatementGenerated` through the outbox | **Done** | 3 messages on `statement.events`, statements marked `PUBLISHED` |
| Restart demonstrated | **Done** | `failedRun_isRestartedWhereItStopped`: last step fails → `FAILED`; `jobOperator.restart` → new execution runs only `finishRun`, nothing duplicated, `COMPLETED` |
| Admin API | **Done** | `JobAdminApiIT`: start → 202, status with step counters, restart, recon result; 401 / 403 / 404 / 409 / 422 as ProblemDetail |
| Spring Batch 6 specifics | **Done** | `spring-boot-starter-batch-jdbc`, `JobOperator` (asynchronous through `@BatchTaskExecutor`), `spring.batch.job.enabled=false`, `BATCH_*` tables by Flyway `V1__spring_batch_schema.sql` |
| `.http` file | **Done** | `http/batch.http` |
| Learning notes | **Done** | `docs/learning/phase-8.md` (chunk vs tasklet, reader/processor/writer, partitioning, restartability, JobRepository, 12 interview questions) |
| Build | **Done** | `./mvnw -B clean verify -Pit` green: batch-service 42 unit tests + 14 integration tests; `domain`+`service` line coverage 98.8 % |
| Runs in Docker | **Done** | `scripts/verify-apps` (both shells): 43 checks; reconciliation of the real ledger: `33 accounts checked, no discrepancies`; statement mail arrives in Mailpit |

ADR added: 0014 (batch jobs read the ledger directly, JDBC, restartable and idempotent steps).

### Phase 8 decisions and deviations
1. **Reconciliation takes movements after the cut-off off the stored balance** before comparing. The spec compares the *current* stored balance with the ledger *up to the business date*, which would flag every account that moved after midnight. Both numbers and the stored balance come from one SQL statement per account (consistent read).
2. **`RECON_DISCREPANCIES` has an extra column `JOURNAL_ID`** (which journal is unbalanced) and its `ACCOUNT_ID` / balance columns are nullable for that type.
3. **Statement files are named `{accountPublicId}.csv`**, not `{accountNumberMasked}.csv`: masked numbers can collide and contain `*`, which Windows does not allow in file names. The masked number is inside the file.
4. **No JPA in batch-service**: `JdbcTemplate` everywhere, including the outbox (`StatementOutboxPublisher`, same pattern as payment-service). IDs come from identity columns.
5. **`STATEMENTS` has an extra `CURRENCY` column**; `RECON_RUNS.STATUS` is `RUNNING` / `COMPLETED` / `FAILED`.
6. **Jobs run asynchronously** (`@BatchTaskExecutor` with virtual threads), so `POST …/runs` can answer 202 at once. Tests wait with Awaitility. `@SpringBatchTest` / `JobOperatorTestUtils` are **not** used: with two `Job` beans and an asynchronous operator the tests start jobs through `JobOperator` directly.
7. **All parameters are identifying strings.** The same parameters after `COMPLETED` → 409 `JOB_ALREADY_COMPLETED`; an optional `runTag` makes a new instance (used by `verify-apps`).
8. **Invalid job parameters answer 422** `INVALID_JOB_PARAMETERS`; unknown job or execution 404. The JDBC job repository of Spring Batch 6 throws `EmptyResultDataAccessException` for an unknown execution ID (found by the IT), which is mapped to 404.
9. **`publishStatements` does not fail the job when the broker is down**: events stay in the outbox and a scheduled publisher (every 30 s) sends them later.
10. **CSV reports are written with `java.nio`** (the spec allows either that or `FlatFileItemWriter`), under `BATCH_OUTPUT_DIR` (`/tmp/batch-output` in Docker).
11. **Integration tests keep a copy of the three ledger tables** (`src/test/resources/db/testdata`), because the test database has a single user; `ledgerpay.batch.ledger-schema` points the SQL at it.
12. **Statements are generated for accounts without movements too** (opening = closing), but not for system accounts or accounts opened after the month.

### Phase 8 known limitations
- "Restart" is demonstrated with a failure in the **last tasklet step**. A restart *in the middle of the chunk step* (continuing after the last committed chunk) relies on the reader state Spring Batch saves and is **not** covered by a test; nor was a `docker kill` in mid-run tried by hand.
- The retry / skip configuration of `reconcileBalances` is declared but no test provokes a transient database error.
- "Broker down → events stay in the outbox → scheduled publisher sends them later" is **not** tested.
- The copy of the ledger tables in the batch tests can drift from the real schema of account-service; only `scripts/verify-apps` (and the Phase 9 end-to-end test) exercise the real tables.
- CSV files are inside the container and are lost when it is removed; there is no download endpoint.
- No leader election for the schedules: every instance tries, the JobRepository lets one win.
- `JobScheduler` has no test and the cron triggers were not waited for; the jobs were only started through the API.
- batch-service uses about 330 MB of its 512 MB container limit at idle.

## Phase 9 — Definition of Done (all met, 2026-11-30)

| DoD item | Status | Evidence |
|---|---|---|
| `e2e-tests` module (REST Assured) for the full demo flow | **Done** | `LedgerPayE2EIT`, 9 ordered steps through the gateway: register → login → 2 accounts → deposit → pay (+ replay) → balances → mails in Mailpit → notification history → reconciliation job as administrator → 0 mismatches |
| `./scripts/e2e.sh` green against the full Compose stack | **Done** | `scripts/e2e.sh` and `scripts/e2e.ps1` both print `End-to-end test passed.` (8 services healthy, 5 gateway routes, scenario, 4 log checks) |
| One correlation ID traceable gateway → payment → account → JMS → notification | **Done** | the script greps the payment's `X-Correlation-Id` in the JSON logs of the four containers; real trail and mechanism per hop in `docs/learning/phase-9.md` |
| JSON logs across services | **Done** | every container logs ECS JSON with `correlationId`, `userId` / `eventId` |
| Learning notes | **Done** | `docs/learning/phase-9.md` (test pyramid, REST Assured, correlation-ID walkthrough, 8 interview questions) |
| Build | **Done** | `./mvnw -B clean verify -Pit` green (unchanged counts); `-Pe2e -pl e2e-tests verify`: 9 tests |

No new ADR: this phase adds tests and scripts, no design decision beyond those already recorded.

### Phase 9 decisions and deviations
1. **REST Assured 6.3.0**, version set in the parent POM (Spring Boot 4 does not manage it). 5.5.7 fails with a `NullPointerException` inside Groovy because Boot 4 manages Groovy 5 and REST Assured 5.5 needs Groovy 4; 7.0.0 (the newest) has a new module layout and no longer brings its JSON path classes along.
2. **The scenario is one ordered test class with shared static state**, an intended exception to "tests are independent": the steps are one story.
3. **Request bodies are JSON text**, not objects serialised by REST Assured, so the module needs no JSON mapper of its own.
4. **The administrator password reaches the test as `E2E_ADMIN_PASSWORD`**, read by the script from the gitignored `infra/.env`. Run from the IDE without it, step 9 fails with a message saying so.
5. **`scripts/e2e` does not build images**; run `scripts/build-images` first. It starts the stack if needed and leaves it running.
6. **The script waits for the gateway routes**, not only for container health: a healthy service is unknown to the gateway (503) until its registry copy is refreshed.

### Phase 9 known limitations
- The end-to-end test does not run the statement job (covered by `scripts/verify-apps`) and tests no failure path (service down, broker down).
- The log check only counts lines containing the ID per container; it does not assert their order or content.
- auth-service is not part of the traced request (a payment does not pass through it; token checks use the cached JWKS).
- No tracing system (spans, timings per hop): correlation by log field only, as the spec asks.

## Phase 10 — Definition of Done (all met, 2026-11-30)

| DoD item | Status | Evidence |
|---|---|---|
| Jenkins image, plugins, JCasC | **Done** | `ci/jenkins/Dockerfile` (`jenkins/jenkins:lts-jdk21` + Docker client with BuildKit, kubectl v1.37.3, Helm v4.3.2, kind v0.33.0), `plugins.txt`, `casc.yaml` (admin user, security, `ledgerpay` pipeline job by Job DSL) |
| `Jenkinsfile` per spec 12 | **Done** | Checkout, Build & Unit Tests, Integration Tests, Coverage Gate, Package Images, Deploy to kind, Smoke Test, Post; poll SCM every 5 minutes; deploy stages behind the `DEPLOY` parameter |
| Pipeline green through Package Images | **Done** | builds #2 (started with `jenkins-build.sh`) and #3 (`jenkins-build.ps1`) of the local Jenkins: every stage up to Package Images `SUCCESS` (about 52 s unit, 224 s integration, 65 s images) |
| JUnit visible in Jenkins | **Done** | 665 tests, 0 failed, 0 skipped in the build's Test Result |
| Coverage visible in Jenkins | **Done** | "JaCoCo coverage" on the build: 93.0 % lines, 82.8 % branches, with source files |
| Images in the local registry | **Done** | `localhost:5001/ledgerpay/<8 services>:e079602` |
| Learning notes | **Done** | `docs/learning/phase-10.md` (pipeline stages, pipeline as code, Docker from inside a container, 11 interview questions) |

ADR added: 0015 (local Jenkins with the host's Docker socket, polling, coverage gate in Maven).

### Phase 10 decisions and deviations
1. **GitHub instead of Bitbucket**, as instructed; the repository is public, so Jenkins has **no credentials** for it.
2. **Jenkins listens on port 8090** (8080 is the API gateway). The registry container is named `kind-registry` on port 5001, ready for Phase 11.
3. **Two more plugins than the spec lists**: `configuration-as-code` and `job-dsl` (needed for JCasC to create the job). Plugin versions are not pinned.
4. **`docker-buildx-plugin` is installed**: with the legacy builder the build context was empty because it reads `.dockerignore` (`**` + `!*/target/*.jar`) differently.
5. **Images are built with `docker build --build-arg MODULE=…`**, not with Compose: the Compose file requires the application's `.env`, which Jenkins does not have.
6. **Testcontainers in Jenkins**: `TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal`, Ryuk disabled, leftover test containers removed in `post`.
7. **The coverage gate is Maven's**; the Jenkins stage only publishes. No second threshold in Jenkins.
8. **`scripts/jenkins-build`** starts a build through the Jenkins REST API and prints stages and test counts, so the pipeline can be checked without the browser.
9. **Pull request checklist** as `.github/pull_request_template.md`; branch rules in the README.

### Phase 10 known limitations
- The green run was made from the branch `feature/phase-10-jenkins` (the job's branch is a setting); after the merge the job builds `main`.
- **Polling itself was not observed**: the builds were started through the API. Whether a push triggers a build within 5 minutes was not waited for.
- The post-build clean-up removes every container labelled by Testcontainers on the machine, also those of a test run you started by hand at the same time.
- Mounting the Docker socket gives builds control of the host (ADR-0015). Lab only.
- One executor, no agents; a build and the running application stack compete for memory (the app stack was stopped for the measured run).

## Phase 11 — Definition of Done (all met, 2026-11-30)

| DoD item | Status | Evidence |
|---|---|---|
| kind config, local registry | **Done** | `deploy/kind-config.yaml` (1 control-plane + 1 worker, Kubernetes v1.37.0, NodePort 30080 → `localhost:8080`); registry `kind-registry` on `localhost:5001`, wired by `scripts/k8s-up` |
| Helm chart per spec 13 | **Done** | `deploy/helm/ledgerpay`: generic service template driven by `values.yaml` (7 services), probes (startup / liveness / readiness), requests 256Mi/100m and limit 512Mi, `SPRING_PROFILES_ACTIVE=k8s`, Secret through `envFrom`, config-repo ConfigMap in config-server, JWT keys mounted only in auth-service, Oracle StatefulSet + PVC, ActiveMQ, Mailpit behind flags |
| `helm install` → all pods Ready | **Done** | clean install through `scripts/k8s-deploy.sh`: 10 pods `1/1 Running`, 0 restarts, 62 s (images already in the registry) |
| Smoke test through NodePort | **Done** | `scripts/k8s-smoke.sh` and `.ps1`: 8 checks pass (health, register, login, accounts, deposit, payment COMPLETED, balance, mail in Mailpit) |
| Full pipeline green end to end | **Done** | Jenkins build #5 with `DEPLOY=true`: all 8 stages `SUCCESS` (unit 53 s, integration 245 s, images 67 s, deploy 18 s, smoke 7 s); the cluster then ran the images tagged with the built commit (`d2537ff`), Helm revision 2 |
| Eureka disabled in k8s (ADR) | **Done** | discovery-server is not deployed; gateway routes and Feign clients use Service DNS names (ADR-0016) |
| README "Deploy to local Kubernetes in 5 commands" | **Done** | README section of that name |
| Learning notes | **Done** | `docs/learning/phase-11.md` (objects, probes, Helm, registry wiring, four problems solved, 12 interview questions) |

ADR added: 0016 (kind, one generic Helm template, no Eureka, secrets created outside the chart).

### Phase 11 decisions and deviations
1. **kind and Helm were installed on the host with winget** (kind v0.33.0, Helm v4.3.2); `kubectl` is the one that ships with Docker Desktop. Docker Desktop's own Kubernetes stays off.
2. **7 services are deployed, not 8**: no discovery-server in Kubernetes (the spec's own rule: Eureka disabled there).
3. **Secrets and three ConfigMaps are created by `scripts/k8s-deploy`**, not by the chart: secrets must not be in Git or in Helm values, and Helm cannot read files outside the chart directory (`config-repo/`, `infra/oracle/init`, `infra/activemq`). The chart refers to them by name.
4. **Init containers wait for dependencies** (Config Server, Oracle, ActiveMQ; batch-service also for account-service). Not in the spec; Kubernetes has no `depends_on`, and `optional:configserver` would otherwise let a service start without its configuration.
5. **`enableServiceLinks: false`** on every service pod: Kubernetes' generated `ORACLE_PORT=tcp://…` variables would override the applications' own `ORACLE_PORT` / `ACTIVEMQ_PORT` / `MAIL_PORT`.
6. **Oracle memory limit is 3Gi, not the 2g of Docker Compose**: with 2Gi the container was OOM-killed 14 s after start (shared memory counts against the limit). An init container copies the database files of the image into the empty volume, and the exec probes have a 30 s timeout.
7. **Mailpit is published too** (NodePort 30025 → `localhost:8025`) so the smoke test can look for the mail.
8. **Jenkins reaches the cluster over the Docker network `kind`** with a kubeconfig from `kind get kubeconfig --internal`, and the NodePorts at `ledgerpay-control-plane:30080`. `scripts/k8s-up` sets this up.
9. **The `DEPLOY` parameter is also declared in the JCasC job definition**: after a Jenkins restart the re-created job did not know the parameter and silently ran without deploying.
10. **`scripts/k8s-deploy` without an argument tags images `local-<timestamp>`**; with an argument (the pipeline) it deploys an existing tag.
11. **The smoke test is a curl script**, one of the two options the spec gives, so the pipeline needs no Maven for it.

### Phase 11 known limitations
- **Every pod receives every secret** (one Secret, `envFrom`). Not least privilege.
- Jenkins cannot create the Secrets; the first deployment must be made from the developer machine.
- If a container of the Oracle pod is killed, its restart fails (`ORA-01081`, leftover shared memory in the pod); the pod has to be deleted. Not automated.
- A StatefulSet does not replace a pod that never became Ready when its template changes; that also needed a manual `kubectl delete pod` once.
- One replica of everything on one worker node: no high availability, no test of scaling or of a rolling update under load.
- `helm rollback` and `kubectl rollout undo` are described in the notes but were not exercised.
- No Ingress, no TLS, no NetworkPolicies, no resource quotas; no metrics server (`kubectl top` does not work).
- The worker node container uses about 5.8 GB with everything running; with Jenkins and a build on top, 16 GB for Docker is needed.
- `scripts/k8s-down` was not run (the cluster is still up).

## Phase 12 — Definition of Done (met, 2026-11-30; one item not independently checked)

| DoD item | Status | Evidence |
|---|---|---|
| Final README with diagrams + demo script | **Done** | README: quick start in 5 steps, a 10-minute demo script, documentation map, architecture diagram, measured numbers |
| All ADRs | **Done** | `docs/adr/0001` – `0016` |
| `INTERVIEW_NOTES.md` | **Done** | pitch, architecture walkthrough, five "hardest problem" stories, decisions table, measured numbers, expected questions, what is missing |
| Measured numbers (spec 18) | **Done** except one | payments: 239.5/s, p95 334 ms at 50 users; concurrency: 100 / 150 parallel transfers, 0 anomalies in 7,224 load-test payments; N+1: 3 vs 22 SQL statements; reconciliation: 100,000 entries in 1.4 s; recovery: 35 s and 48 s; tests and coverage per module. **Not measured: latency of the transactions list before vs after the N+1 fix** (only the statement count) |
| Resume bullets with real numbers | **Done** | `docs/INTERVIEW_NOTES.md` section 6, with a note on what each number is |
| `perf/` folder with a simple load script | **Done** | `perf/PaymentLoad.java` (single file, JDK only), `perf/recovery.sh`, `BatchThroughputPerf`, `perf/README.md` |
| A stranger can clone, follow README and run the demo | **Not independently checked** | every command of the quick start was run on this machine during the project, but **not from a fresh clone on a clean machine** |
| Build | **Done** | `./mvnw -B clean verify -Pit` green: 665 tests; `scripts/e2e` green |
| Tag | **Done** | `v1.0.0` on `main` |

### Phase 12 decisions and deviations
1. **The load test is a single Java file** run with `java perf/PaymentLoad.java` (JDK HTTP client, virtual threads), not k6 or JMeter: nothing to install, and readable in an interview.
2. **Recovery time is measured with `docker pause`** on the Docker stack. The moment between the owner check and the transfer call is a few milliseconds wide, so `perf/recovery.sh` retries until it hits it. There is no PowerShell version of that script.
3. **Batch throughput is measured against Testcontainers Oracle** with data generated in the database (`CONNECT BY LEVEL`), by a class the normal build does not run (`BatchThroughputPerf`).
4. **Coverage figures are unit and integration tests together** (93.0 % lines overall). Earlier phases also quoted unit-only figures for `domain` + `service`.
5. **`scripts/e2e` now waits for the gateway by fetching each service's public OpenAPI document** through it. The earlier check (any answer other than 503 on a protected path) passed on the gateway's own 401 and did not prove the service was reachable; a run right after start-up failed because of it.
6. **The laptop has 32 GB RAM** (16 GB of it is given to Docker Desktop). The numbers state the real hardware.

### Phase 12 known limitations
- Every measurement is a single run (two for recovery) on one laptop that also ran the database and the load generator. No confidence intervals, no long-running test.
- The load test uses 50 users with their own accounts; it does not hammer one hot account (that is what `LedgerIT` does, with 150 threads).
- The quick start was not tried on macOS or Linux; the `.sh` scripts were run in Git Bash on Windows only.

## Versions pinned (verified on Maven Central / Docker Hub, 2026-11-29)

| Component | Version | Note |
|---|---|---|
| Java | 21 (Temurin 21.0.13) | enforced `[21,22)` |
| Maven (wrapper) | 3.9.16, wrapper 3.3.4 | `only-script` wrapper: no jar committed |
| Spring Boot | 4.0.10 | latest patch of the 4.0 line |
| Spring Cloud | 2025.1.5 (Oakwood) | |
| Testcontainers BOM | 2.0.5 | |
| springdoc-openapi | 3.0.3 | see deviation 2 |
| JaCoCo | 0.8.16 | |
| ActiveMQ Classic image | 6.2.0 | |
| Spring Batch | 6.0.6 | managed by Spring Boot 4.0.10 |
| REST Assured | 6.3.0 | not managed by Boot; 5.5.x needs Groovy 4, Boot 4 manages Groovy 5 (Phase 9) |
| Jenkins image | `jenkins/jenkins:lts-jdk21` | plugins unpinned (Phase 10) |
| kubectl / Helm / kind | v1.37.3 / v4.3.2 / v0.33.0 | in the Jenkins image; kind node image Kubernetes v1.37.0 (Phase 11) |

Starter names confirmed to exist for Boot 4.0.10: `spring-boot-starter-webmvc`, `-webmvc-test`, `-actuator`, `-data-jpa`, `-flyway`, `-validation`, `-activemq`, `-batch-jdbc`, `-oauth2-resource-server`.
Spring Cloud artifacts confirmed: `spring-cloud-config-server`, `spring-cloud-starter-config`, `spring-cloud-starter-netflix-eureka-server` / `-client`, `spring-cloud-starter-gateway-server-webmvc`.

## Deviations from the spec and decisions

1. **Spring Boot stays on 4.0.x although 4.1.x and 4.2.0 exist.** The spec pins the 4.0 line; Spring Cloud 2026.0.0 also exists but the spec pins Oakwood (2025.1.x). Upgrading is a decision for you, not something done silently.
2. **springdoc 3.0.3, not the newest 3.2.1.** springdoc 3.1.x is built against Boot 4.1 and 3.2.x against Boot 4.2; 3.0.x is the line built against Boot 4.0.
3. **`infra/oracle/init/01-create-schemas.sh` instead of `.sql`.** Passwords must come from environment variables and SQL*Plus cannot read them; a shell script expands them. Same content, different extension.
4. **Failsafe (`*IT`) only runs with `-Pit`.** Plain `./mvnw verify` runs unit tests only, so it works without Docker. CI will always pass `-Pit`.
5. **JaCoCo gate has nothing to measure yet.** It checks `**/domain/**` and `**/service/**`, and no such classes exist in Phase 0, so it passes trivially. It starts to bite in Phase 1. Phase 1 needs ≥ 90 % on `platform-common` / `event-contracts`, whose packages are not named `domain`/`service` — those two modules will get their own stricter rule then.
6. **Base packages:** `com.ledgerpay.{configserver, discovery, gateway, auth, account, payment, notification, batch, common, events, e2e}`.
7. **Service skeletons are plain Spring MVC + Actuator apps.** `@EnableConfigServer`, Eureka, gateway routes, databases etc. are added in their own phases, so every skeleton starts today without infrastructure.
8. **Compose ports bind to `127.0.0.1` only**, so the dev database and broker are not reachable from the network.
9. **`scripts/e2e.*` not created yet** — there is nothing to run until Phase 9. The Compose `platform`, `apps` and `ci` profiles are added in the phases that create those containers.

## Known issues

- Build prints a Mockito "self-attaching agent" warning on JDK 21. Harmless on JDK 21; the proper fix (Mockito as a `-javaagent`) is still open.

## Repository

- GitHub: https://github.com/anurag-gr/ledgerpay (public). Commits use the GitHub `noreply` address because the account blocks pushes that expose a private e-mail.
- Flow per phase: `feature/phase-N-*` branch → pull request → merge commit into `main` → branch deleted. There is no CI on GitHub (Jenkins arrives in Phase 10), so "green" means the local `./mvnw -B clean verify -Pit`.

## Next steps

All 12 phases are done. Ideas for what to build next are in `docs/INTERVIEW_NOTES.md`, section 8.
