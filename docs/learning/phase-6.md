# Phase 6 — payment-service: what was built and what to learn from it

Phase 5 made money movement correct inside one database. Phase 6 is about what happens when a
second service and a network sit in between — where a request can be lost, delayed, duplicated,
or answered with silence.

## 1. What was built

| Endpoint | Purpose |
|---|---|
| `POST /api/v1/payments` (+ `Idempotency-Key`) | Pay from an own account to an account number |
| `GET /api/v1/payments/{id}` | One payment (404 if not yours) |
| `GET /api/v1/payments?status=&from=&to=&page=&size=` | Own payments, filtered |
| `GET /api/v1/payments/limits` | Daily limit, used today, remaining |
| `GET /actuator/circuitbreakers`, `POST /actuator/refresh` | Admin: breaker state, apply changed limits |

```
api/        PaymentController
service/    PaymentService (orchestration, no transaction), PaymentTransactions (the two transactions),
            IdempotencyService + IdempotencyStore, PaymentView
domain/     Payment, PaymentStatus, PaymentStateMachine, LimitRule + 3 strategies, LimitRules,
            RequestHasher, IdempotencyRecord
client/     AccountClient, AuthClient (Feign), AccountGateway (Resilience4j), ServiceTokenProvider
job/        PaymentVerifier, ScheduledJobs
messaging/  outbox (same pattern as auth-service)
config/     ResilienceConfig, LimitSettings (@RefreshScope), SecurityConfig, PaymentProperties
```

See [docs/diagrams/payment-flow.md](../diagrams/payment-flow.md) for the sequence diagrams.

### Numbers

| Tests | Count |
|---|---|
| Unit: domain (53), services with Mockito (26), client layer with real Resilience4j (13) | 92 |
| Integration: Oracle + ActiveMQ + WireMock (`PaymentFlowIT`) | 22 |

Coverage of `domain` + `service` from unit tests alone: **97.7 %**.

## 2. The central idea: no remote call inside a transaction

```
tx: idempotency key      INSERT … commit
     ---- remote: who owns the source account? ----
tx #1: check limits, INSERT payment PROCESSING          commit
     ---- remote: POST /internal/v1/transfers ----      (may take seconds, may never answer)
tx #2: final status + outbox event + stored response    commit
```

Why not wrap it all in one `@Transactional`?
1. **Resources** — a transaction holds a database connection (and locks). During an outage the
   remote call takes its full timeout times the retries; a few dozen waiting requests would empty
   the connection pool and take the whole service down.
2. **It would not even be correct** — a rollback undoes *our* inserts, but cannot undo the
   transfer account-service has already committed.
3. **Evidence** — committing the `PROCESSING` row first means that whatever happens next, there
   is a record saying "we were about to move money for this payment".

## 3. Idempotency at the API edge

A phone loses signal after sending "pay 250". Did it work? The app retries. Without protection the
customer pays twice.

The client sends a UUID in `Idempotency-Key`; we remember, per user, the key, a **hash of the
request** and — once finished — **the response**.

| Situation | Answer |
|---|---|
| new key | process it; 201 |
| same key, same request, finished | 200 + `Idempotent-Replayed: true` + the stored response |
| same key, same request, still running | 409 `REQUEST_IN_PROGRESS` |
| same key, different request | 422 `IDEMPOTENCY_KEY_REUSED` |

- **The lock is a unique constraint** on `(USER_ID, IDEMPOTENCY_KEY)`. Ten identical requests at
  the same instant all try to `INSERT`; the database lets one through. A Java lock would not work
  across several instances of the service. Test: `concurrentDuplicates_createOnePayment`.
- **The hash is of a canonical form** (`RequestHasher`): `250`, `250.0`, `250.00` are the same
  request; `usd` equals `USD`.
- **The response is stored in the same transaction as the final status** (`MANDATORY`), so
  "payment finished" and "answer remembered" cannot come apart.
- A request refused *before* a payment exists (limit, unknown account) frees its key.

Two layers of idempotency, for two different retries: the **Idempotency-Key** protects against
the *client* retrying; the **ledger reference** (= payment ID) protects against *payment-service*
retrying its call to account-service.

## 4. The unknown outcome

After `POST /internal/v1/transfers` there are not two possible results but three:

| What we saw | What it means | Result |
|---|---|---|
| 201 / 200 | booked | `Posted` → `COMPLETED` |
| 4xx | account-service understood and refused | `Rejected` → `FAILED` |
| timeout, connection error, 5xx, circuit open | **we do not know** | `Unknown` → `PENDING_VERIFICATION` |

A timeout can mean the request never arrived, or that it arrived, the money moved, and only the
*answer* was lost. Declaring it "failed" may leave a customer charged for a payment shown as
failed; declaring it "succeeded" may show a payment that never happened.

So the service does not guess. `PaymentVerifier` asks every 30 seconds:
`GET /internal/v1/transfers/{reference}`.
- **200** → it happened → `COMPLETED`.
- **404, payment younger than 2 minutes** → the request might still be in flight → wait.
- **404, older** → it did not arrive → send the transfer again. Safe **only** because the
  reference is idempotent: if the first request shows up late, the ledger still books once.
- **5 looks without an answer** → `FAILED(VERIFICATION_TIMEOUT)`, for a human to investigate.

`TransferOutcome` is a sealed interface with exactly these three cases, and the `switch` over it
has no default.

## 5. OpenFeign

```java
@FeignClient(name = "account-service", url = "${ledgerpay.clients.account-service.url:}",
             configuration = AccountClientConfig.class)
public interface AccountClient {
    @PostMapping("/internal/v1/transfers")
    TransferResponse transfer(@RequestBody TransferRequest request);
}
```
An interface with Spring MVC annotations; Feign generates the HTTP client. `name` is the Eureka
name (client-side load balancing); a non-empty `url` bypasses discovery (Kubernetes, tests).

Per-client configuration (`AccountClientConfig`, deliberately **not** `@Configuration`, or it
would apply to every client):
- a **`RequestInterceptor`** adds `Authorization: Bearer <service token>` and `X-Correlation-Id`;
- an **`ErrorDecoder`** turns 4xx into `AccountServiceRejection` (final) and 5xx into
  `AccountServiceUnavailableException` (retryable). This one classification drives everything else.

Timeouts: connect 1 s, read 2 s. A call without a timeout is a thread that may never come back.

## 6. Resilience4j — four protections

Composed in `AccountGateway.protect`: **`Retry( CircuitBreaker( Bulkhead( call ) ) )`**

| Pattern | Problem it solves | Setting |
|---|---|---|
| **Timeout** | waiting forever | 1 s connect, 2 s read |
| **Retry** | a momentary glitch | 3 attempts, wait 200 ms then 400 ms (exponential backoff) |
| **Circuit breaker** | hammering a service that is down; slow failures piling up | last 20 calls, opens at 50 %, stays open 10 s, 3 trial calls |
| **Bulkhead** | one slow dependency eating all threads | at most 20 concurrent calls |

### Retry rules — the part interviewers probe
- **Only retry what is safe to repeat.** The transfer is, because of the idempotent reference.
- **Only retry what might succeed next time**: I/O errors and 5xx. **Never 4xx** — "insufficient
  funds" will not change in 200 ms. Test: a 422 produces exactly one call.
- **Back off**: retrying instantly hits a struggling service at its worst moment.
- Retries multiply load (3 attempts = up to 3× the traffic), which is one reason the circuit
  breaker exists.

### What counts as a failure
5xx and I/O errors do. **A 4xx does not**: otherwise a few customers with empty accounts would
open the circuit for everyone. Test: after a 422, the breaker has recorded zero failures.

### Why Retry is outermost
Every attempt passes through the circuit breaker and is counted. When the breaker opens it throws
`CallNotPermittedException`, which is not in the retry list, so retrying stops immediately.

### Why configured in Java
See ADR-0012: the annotation style needs a Resilience4j Spring Boot starter that the Spring Cloud
release train does not provide for Boot 4. The plain API shows the order and the rules in a few lines.

## 7. Service-to-service authentication

payment-service asks auth-service for a token with HTTP Basic (client ID + secret) and gets a JWT
with `scope=internal`, valid 5 minutes. `ServiceTokenProvider` caches it and replaces it 30
seconds before expiry.

Thread safety, worth being able to explain:
- the cached token is an immutable record in a **`volatile`** field → lock-free reads;
- refresh happens under a **`ReentrantLock`** with a second check inside (**double-checked
  locking**): when the token expires and 50 requests notice at once, one fetches and 49 reuse.
  Test: 50 virtual threads, one call to auth-service;
- `ReentrantLock` rather than `synchronized` because requests run on virtual threads and the
  lock is held during a network call (on Java 21 `synchronized` pins the carrier thread);
- an `AtomicReference` would be thread-safe too, but would not prevent the 50 parallel fetches.

## 8. State machine and Strategy pattern

**`PaymentStatus`** is an enum whose `allowedNext()` returns the legal next states;
`PaymentStateMachine.requireTransition` guards every change in `Payment`. `COMPLETED` and `FAILED`
have no next state, so a finished payment is immutable *by construction*.

**`LimitRule`** is a one-method interface with three implementations
(`SelfTransferRule`, `SingleTransferMaxRule`, `DailyAmountLimitRule`). `LimitRules` runs a list of
them and returns the first objection. Adding a rule = one new class + one entry in the list —
the **Open/Closed principle** (the test adds a rule as a lambda).

## 9. Changing configuration at runtime

`LimitSettings` is `@RefreshScope`. `POST /actuator/refresh` re-reads the Config Server; a
refresh-scoped bean is then discarded and rebuilt on next use, so its constructor binds the new
values. It wraps the properties record because a record is final and cannot be proxied.

A lesson from Docker: the endpoint was **404** there although it worked in the tests. The shared
`config-repo/application.yml` sets `management.endpoints.web.exposure.include: health,info`, and
**Config Server values override the jar's own `application.yml`**. The fix is in
`config-repo/payment-service.yml`. Property precedence is not theory.

## 10. Testing with WireMock

`PaymentFlowIT` runs the real service against Oracle and ActiveMQ; WireMock plays both neighbours:

| Scenario | Stub | Expected |
|---|---|---|
| glitch | 503, 503, then 201 (a WireMock *scenario*) | `COMPLETED`, 3 requests |
| business rejection | 422 | `FAILED`, **exactly 1** request, breaker untouched |
| slow | 1.5 s delay with a 0.5 s read timeout | `PENDING_VERIFICATION` |
| outage | constant 503 | breaker `OPEN`, next payment not attempted |
| recovery | lookup 200 / 404 / 503 | `COMPLETED` / resend / `FAILED(VERIFICATION_TIMEOUT)` |

`verify(n, postRequestedFor(...))` proves how many calls really went out — the only way to test
"no retry happened". The `MutableClock` moves time for the 30 s / 2 min rules.

## 11. Common pitfalls

1. A transaction open across a remote call.
2. Retrying a non-idempotent operation; retrying 4xx; retrying without backoff.
3. Treating a timeout as a failure.
4. Counting business rejections as circuit-breaker failures.
5. Idempotency implemented as "check, then insert" without a unique constraint.
6. Storing only the key and not the response (a replay cannot answer).
7. No timeouts on HTTP clients.
8. A Feign `@Configuration` class that silently applies to all clients.
9. Fetching a token per call, or refreshing it only after it expired.
10. Assuming a property in the jar wins over the Config Server.

## 12. Ten likely interview questions, with model answers

**1. A payment call to another service times out. What do you do?**
I treat it as an unknown outcome, not a failure. The payment goes to `PENDING_VERIFICATION` and a
job asks the other service by an idempotent reference whether the transfer exists. If it does, I
complete; if not after a grace period, I resend with the same reference; after a few attempts I
fail it for manual review.

**2. How do you make a POST idempotent?**
The client sends an `Idempotency-Key`. I insert it with a hash of the request under a unique
constraint, so only one concurrent request proceeds. I store the response with the key in the
same transaction as the final state and replay it on retries; a different body with the same key is a 422.

**3. Why must there be no remote call inside a database transaction?**
It holds a connection and locks for the duration of an unbounded network call, which exhausts the
pool during an outage, and the rollback gives a false sense of atomicity because the remote side
may already have committed.

**4. Explain the circuit breaker and what you count as a failure.**
Closed: calls pass and are measured. At 50 % failures over the last 20 calls it opens and fails
fast for 10 seconds, then half-open with 3 trial calls. I count 5xx and I/O errors; 4xx responses
are business answers from a healthy service and are ignored.

**5. When is it safe to retry?**
When the operation is idempotent and the error is transient. I retry I/O errors and 5xx up to
three times with exponential backoff, never 4xx. The transfer is safe to retry because the ledger
accepts a reference only once.

**6. What is a bulkhead?**
A limit on concurrent calls to one dependency, so a slow dependency can only occupy that many
threads and the rest of the service keeps working — like watertight compartments in a ship.

**7. How do services authenticate to each other?**
With short-lived JWTs carrying a scope. payment-service exchanges client credentials for a
5-minute token, caches it, refreshes it before expiry and sends it as a bearer token;
account-service requires `SCOPE_internal` on its internal endpoints.

**8. How did you make the token cache thread-safe?**
An immutable record in a volatile field for lock-free reads, and a `ReentrantLock` with
double-checked locking for refresh so that only one thread fetches. I avoided `synchronized`
because the code runs on virtual threads and blocks on I/O inside the lock.

**9. Where did you use design patterns?**
Strategy for limit rules behind a `LimitRule` interface; a state machine for payment status;
transactional outbox for events; and sealed result types instead of exceptions for expected outcomes.

**10. How do you change a limit in production without a restart?**
The limits come from Spring Cloud Config. After changing the file I call `/actuator/refresh`; a
`@RefreshScope` bean holding the settings is rebuilt and the next payment uses the new values.

## 13. Try it yourself

1. `.\scripts\build-images.ps1`, `.\scripts\up.ps1 infra platform apps`, `.\scripts\verify-apps.ps1`.
2. Run `http/payments.http` (environment `gateway`).
3. **Outage demo:** `docker stop ledgerpay-account-service`, send payments: after a few you get
   `503`, and `GET http://localhost:8083/actuator/circuitbreakers` (admin token) shows `OPEN`.
   `docker start ledgerpay-account-service`; within about a minute pending payments become `COMPLETED`.
4. **Refresh demo:** change `daily-amount` in `config-repo/payment-service.yml`,
   `POST http://localhost:8083/actuator/refresh` with an admin token, then `GET /api/v1/payments/limits`.
5. In `ResilienceConfig.isServiceFailure`, also return true for `AccountServiceRejection` and run
   `PaymentFlowIT` — see which tests fail and think about why.
6. Remove the unique constraint's role: in `IdempotencyService.begin`, look up first and insert
   second, then run `concurrentDuplicates_createOnePayment` a few times.

## 14. Study before Phase 7

Phase 7 is notification-service: the consuming side of messaging.
- JMS concepts: queue vs topic, producer, consumer, message properties.
- Acknowledgement modes and transacted sessions; redelivery; dead-letter queues.
- Idempotent consumer.
- JMS (broker with queues) vs Kafka (partitioned log) — what differs and when to use which.
