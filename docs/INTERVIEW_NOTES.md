# LedgerPay — interview notes

Everything here can be shown in the repository. Numbers are measured on my laptop (hardware in
section 5); where something was **not** measured or tested, it says so. Do not round them up.

## 1. The two-minute pitch

> LedgerPay is a digital-wallet and payments back end that I built to learn how real payment
> systems stay correct. It is eight Spring Boot 4 services on Java 21 behind a Spring Cloud
> Gateway: authentication, accounts with a double-entry ledger, payments, notifications and
> batch jobs, plus a Config Server and Eureka.
>
> The interesting part is not the CRUD, it is what happens when things go wrong. Money moves
> through a ledger where every transfer is a balanced pair of entries, protected by ordered
> pessimistic locks and unique references, so a hundred parallel transfers cannot overdraw an
> account or deadlock. A client that retries gets the same answer back instead of paying twice,
> because of idempotency keys. If the ledger service times out, the payment is not guessed to be
> failed or successful: it becomes "pending verification" and a job finds out what really
> happened. Events leave each service through a transactional outbox to ActiveMQ, and the
> consumer is idempotent, so an e-mail is neither lost nor a payment announced that never happened.
> A nightly Spring Batch job re-adds the whole ledger and compares it with the stored balances.
>
> It has 665 automated tests with Testcontainers against a real Oracle and ActiveMQ, a Jenkins
> pipeline that builds, tests, builds images and deploys with Helm to a local Kubernetes cluster,
> and I can explain every line of it.

## 2. Architecture walkthrough (draw this)

```
                       ┌────────────── config-server (config from Git-style files)
 client ──HTTPS──> api-gateway ───────── discovery-server (Eureka; replaced by DNS in Kubernetes)
   JWT (RS256)        │  validates the JWT, adds a correlation ID, circuit breaker per route
                      ├──> auth-service ───────────> AUTH schema       issues JWTs, publishes JWKS
                      ├──> account-service ────────> ACCOUNT schema    accounts + double-entry ledger
                      ├──> payment-service ────────> PAYMENT schema    orchestrates a payment
                      │        │ Feign + retry + circuit breaker + service token
                      │        └──────> account-service /internal/v1/transfers
                      ├──> notification-service ───> NOTIFY schema     e-mails, history
                      └──> batch-service ──────────> BATCH schema      reconciliation, statements
                                                     (reads ACCOUNT tables, SELECT only)

 auth / payment / batch ──outbox──> ActiveMQ queues ──> notification-service ──SMTP──> Mailpit
```

Follow one payment (`docs/diagrams/payment-flow.md` has the sequence diagram):

1. `POST /api/v1/payments` with a JWT and an `Idempotency-Key` reaches the gateway. The gateway
   checks the token signature against auth-service's public key (JWKS) and forwards the request
   with an `X-Correlation-Id`.
2. payment-service stores the key (`IN_PROGRESS`) — a second request with the same key waits or
   replays; checks ownership of the source account and the limits; stores the payment `PROCESSING`
   and commits. **No remote call happens inside a database transaction.**
3. It calls account-service with a short-lived *service token* and the payment ID as `reference`.
4. account-service locks both accounts **in ascending ID order**, checks the balance, writes a
   journal with a DEBIT and a CREDIT entry and updates both balances — one transaction. The
   unique `reference` makes a repeated call return the first result.
5. payment-service stores the outcome and, in the same transaction, a `PaymentCompleted` row in
   its **outbox**. The client gets `201 COMPLETED`.
6. A poller publishes the outbox row to ActiveMQ. notification-service receives it, checks that
   it has not processed this event ID before, sends the mail and records it.
7. At night batch-service adds up every account's ledger entries and compares with the balance.

## 3. The hardest problems (STAR stories)

### 3.1 Concurrent transfers: no lost updates, no negative balance, no deadlock

- **Situation.** Two transfers from the same account at the same moment both read "balance 100",
  both subtract 80. Classic lost update; the account ends at 20 instead of being refused.
- **What I did.** `SELECT ... FOR UPDATE` on the account rows inside the transfer transaction
  (pessimistic lock), so the second transfer waits and then sees the new balance. That creates
  a new problem: A→B and B→A at the same time lock in opposite order and deadlock. So both
  accounts are always locked **in ascending ID order**, whatever the direction of the transfer.
  A database `CHECK` constraint (customer balance ≥ 0) is the last line of defence, and `@Version`
  guards the places that update without a lock.
- **Result.** Integration tests on a real Oracle: 100 parallel transfers of 10.00 from an account
  holding 1000.00 → all succeed, balance exactly 0; 150 parallel → exactly 100 succeed, 50 are
  refused, never negative; opposite-direction transfers in parallel → no deadlock. Under load:
  7,224 payments by 50 concurrent users, 0 balance anomalies. (ADR-0010)
- **Why not optimistic locking only?** With many writers on one hot account most attempts would
  fail and retry. Pessimistic locking queues them. Optimistic is right where conflicts are rare.

### 3.2 Idempotency: a retry must not pay twice

- **Situation.** The client's connection drops after it sent the payment. Did it go through? It
  retries. Without protection the customer pays twice.
- **What I did.** Two layers. (1) At the API: the client sends an `Idempotency-Key`; the key,
  a hash of the request body and later the stored response live in `IDEMPOTENCY_KEYS` with a
  unique constraint on (user, key). Same key + same body → the stored response, with header
  `Idempotent-Replayed: true`. Same key + different body → 422. Parallel duplicates: the unique
  constraint lets exactly one insert win. (2) At the ledger: the payment ID is the journal's
  unique `reference`, so even payment-service's own retries cannot book twice.
- **Result.** Test: 10 identical requests at once → 1 payment, 1 transfer call, 10 equal answers.
- **Detail worth mentioning.** A request that is refused *before* a payment exists (validation,
  limit) releases the key, so the client can correct and retry.

### 3.3 The unknown outcome: a timeout is not a failure

- **Situation.** payment-service calls account-service and gets a read timeout. The transfer may
  or may not have been booked. Marking the payment FAILED could be wrong (money moved);
  marking it COMPLETED could be wrong too.
- **What I did.** A third state: `PENDING_VERIFICATION`. A scheduled job asks account-service
  "is there a journal with this reference?". Found → `COMPLETED`. Not found after a waiting time
  → the transfer is sent again **with the same reference** (safe, see 3.2). Still unresolved
  after 5 looks → `FAILED(VERIFICATION_TIMEOUT)` for a human. Around the call: retry with
  backoff only for errors that are safe to retry, a circuit breaker, and Feign timeouts
  (connect 1 s, read 2 s). (ADR-0011, ADR-0012)
- **Result.** Measured on the Docker stack by freezing account-service in the middle of a
  payment (`perf/recovery.sh`): the payment was `PENDING_VERIFICATION`, and `COMPLETED` **35 s and
  48 s** (two runs) after account-service came back, with the money moved exactly once. The
  time is set by configuration: first check after 30 s, job every 30 s.
- **Known gap.** If payment-service itself dies between "payment stored" and "outcome stored",
  the payment stays `PROCESSING`; no job sweeps those yet.

### 3.4 Events without lies: the transactional outbox

- **Situation.** "Update the database and send a message" are two systems. Send first and the
  commit fails → an event about something that never happened. Commit first and the send fails →
  a lost event.
- **What I did.** The event is a row in an `OUTBOX_EVENTS` table written in the **same
  transaction** as the business change. A poller publishes rows to ActiveMQ and marks them
  (`FOR UPDATE SKIP LOCKED`, so two instances do not send the same row). That gives at-least-once
  delivery, so the consumer is idempotent: `PROCESSED_MESSAGES` has the event ID as primary key.
  Failing messages are redelivered 3 times with exponential backoff, then go to a dead-letter
  queue per queue. (ADR-0007, ADR-0013)
- **Trade-off I chose.** The consumer sends the mail first and records it second: a crash in
  between gives a duplicate mail, never a missing one.

### 3.5 A bug that only the real environment showed (Kubernetes)

Oracle kept restarting in the cluster with `ORA-01081: cannot start already-running ORACLE`.
That message was a consequence, not the cause. The first failure, visible only in the pod's
`lastState`, was `OOMKilled` 14 seconds after start: the same 2 GiB limit that works in Docker
Compose is too small in Kubernetes, which counts Oracle's 1.6 GB of shared memory against it.
Lesson: find the *first* error. (docs/learning/phase-11.md has three more of these.)

## 4. Design decisions I can defend (ADRs in `docs/adr/`)

| Decision | Why | Cost |
|---|---|---|
| Double-entry ledger, append-only | every amount is traceable; balance can be re-derived | more rows, a cached balance to keep right |
| `BigDecimal` / `Money`, amounts as JSON strings | `double` cannot represent 0.10; JSON numbers lose precision in some clients | a little more code |
| RS256 JWT + JWKS | services verify with the public key and cannot issue tokens | key distribution, no instant revocation |
| Outbox instead of sending in the transaction | no lost or phantom events | a poller, a delay under a second, duplicates to handle |
| Queues (JMS) for notifications | per-message retry and DLQ for free; payments do not wait for e-mail | no replay of history (Kafka would give that) |
| Resilience4j configured in Java | every setting visible in one class | no annotations, a bit more wiring |
| Batch reads the ledger tables directly | one HTTP call per account would not scale | coupling to another service's schema |
| No Eureka in Kubernetes | the platform already does discovery | two mechanisms, selected by profile |
| Flyway owns the schema, Hibernate validates | schema changes are reviewed SQL, never a surprise | must write migrations by hand |

## 5. Numbers I measured

**Hardware:** one laptop, Intel Core Ultra 9 275HX (24 cores), 32 GB RAM, Windows 11, Docker
Desktop 29.9 with 16 GB assigned. Everything — Oracle, ActiveMQ, 8 services and the load
generator — ran on that one machine. These are laptop numbers, useful for comparing, not a
capacity statement.

| What | Result | How |
|---|---|---|
| `POST /api/v1/payments`, 50 concurrent users | **239.5 payments/s**, p50 189 ms, **p95 334 ms**, p99 414 ms, max 518 ms; 7,224 requests, 0 failed | `perf/PaymentLoad.java`, 30 s after a 5 s warm-up, through the gateway, Docker Compose stack, one run |
| Balance anomalies under that load | **0** in 7,224 completed payments (A + B = 1000.00 for every user, never negative) | same run, checked at the end |
| Parallel transfers, one account | **100** parallel transfers of 10.00 from 1000.00: all succeed, balance exactly 0. **150** parallel: exactly 100 succeed, 50 refused | `LedgerIT` on Testcontainers Oracle |
| Identical payment requests at once | 10 → 1 payment, 1 transfer | `PaymentFlowIT` |
| Statement page of 20 lines: SQL statements | **3** with the entity graph, **22** without (the N+1 problem) | Hibernate statistics in `account-service` test. Latency before/after was **not** measured |
| Reconciliation job | 2,001 accounts / **100,000 ledger entries in 1.4 s** (step `reconcileBalances` 1.2 s ≈ 1,680 accounts/s); found a balance corrupted by 0.01 | `BatchThroughputPerf`, Testcontainers Oracle, chunk 500 |
| Statement job | 2,000 statements (50,000 entries) in **15.8 s** ≈ 127 statements/s, 4 partitions | same |
| Recovery of a `PENDING_VERIFICATION` payment | **35 s** and **48 s** after account-service came back (two runs) | `perf/recovery.sh` on the Docker stack |
| One payment end to end | gateway logged 38 ms for `POST /payments`; the mail was sent 0.8 s after the response | correlation-ID trail, `docs/learning/phase-9.md` |
| Tests | **665** (580 unit/slice + 85 integration) + 9 end-to-end steps; 0 skipped | `./mvnw -B clean verify -Pit`, Jenkins test report |
| Coverage | **93.0 % lines** overall (2,604 of 2,799), 82.8 % branches; gate: 80 % lines on `domain` + `service` | JaCoCo, unit and integration tests together |
| Jenkins pipeline | unit 53 s, integration 245 s, images 67 s, deploy 18 s, smoke 7 s | build #5, warm cache |
| Kubernetes clean install | 10 pods Ready in 62 s, 0 restarts | `scripts/k8s-deploy.sh`, images already in the registry |

Tests and line coverage per module (unit + integration together):

| Module | Unit / slice | Integration | Lines | `domain` + `service` |
|---|---|---|---|---|
| platform-common | 194 | – | 98.5 % | – |
| event-contracts | 20 | – | 100 % | – |
| config-server | 5 | – | 83.3 % | – |
| discovery-server | 3 | – | 33.3 % (one main class) | – |
| api-gateway | 28 | – | 95.9 % | – |
| auth-service | 77 | 21 | 85.5 % | 96.7 % |
| account-service | 95 | 20 | 94.1 % | 96.2 % |
| payment-service | 92 | 22 | 93.5 % | 97.7 % |
| notification-service | 24 | 8 | 94.6 % | 93.1 % |
| batch-service | 42 | 14 | 94.5 % | 98.8 % |

## 6. Resume entry (filled in with the measured values)

**LedgerPay – Digital Wallet & Payments Platform** | Java 21, Spring Boot 4, Spring Cloud, Spring Security, JPA/Hibernate, Oracle, ActiveMQ/JMS, Spring Batch, Docker, Kubernetes, Jenkins

- Built a microservices payments platform (8 Spring Boot services behind Spring Cloud Gateway with Eureka and Config Server) using a double-entry ledger on Oracle with `BigDecimal` money handling and Flyway-managed schemas.
- Made money movement safe under concurrency with idempotency keys, unique ledger references and ordered pessimistic locking; a 150-thread concurrency test showed zero negative balances or deadlocks, and a 50-user load test completed 7,224 payments (240/s, p95 334 ms on a laptop) with zero balance anomalies.
- Secured services with Spring Security 7 as OAuth2 resource servers validating RS256 JWTs via JWKS, with role-based method security and scoped service-to-service tokens.
- Added Resilience4j circuit breakers, retries and timeouts on OpenFeign calls plus an "unknown outcome" verification job, recovering in-flight payments within 48 s after a downstream outage.
- Published domain events through a transactional outbox to ActiveMQ, with idempotent JMS consumers, exponential redelivery and dead-letter queues.
- Implemented Spring Batch jobs for nightly ledger reconciliation and partitioned monthly statements, processing 100,000 ledger entries in 1.4 s.
- Practiced TDD with JUnit, Mockito, Testcontainers (Oracle, ActiveMQ) and WireMock (665 tests, 93% line coverage), and shipped through a Jenkins pipeline that builds images and deploys to Kubernetes (kind) with Helm.

Notes on honesty: "150-thread" is the larger of the two `LedgerIT` tests (150 parallel transfers).
"within 48 s" is the slower of two measured runs and depends on the configured 30 s intervals.
"240/s" is a single 30-second run on one laptop that also ran the database.

## 7. Questions I should expect — short answers

- **Why microservices for a project this size?** I would not, for a real product of this size.
  A modular monolith would be simpler. I split it to practise the problems that only appear
  across services: partial failure, service-to-service security, eventual consistency.
- **What happens if ActiveMQ is down?** Payments still work. Events stay in the outbox as `NEW`
  and are published when the broker is back.
- **What happens if account-service is down?** Payments fail fast with 503 once the circuit is
  open; a payment that was in flight becomes `PENDING_VERIFICATION` and is resolved later.
- **What if Oracle is down?** Readiness fails, the gateway's circuit breaker answers 503.
  Nothing is processed; nothing is lost that was acknowledged.
- **How would you scale it?** Stateless services scale horizontally (the outbox poller already
  uses `SKIP LOCKED`). The hot spot is one busy account's row lock; that needs a design change
  (e.g. per-account queues), not more pods.
- **How do you rotate the JWT key?** Publish the new public key in JWKS next to the old one
  (two `kid`s), switch signing, remove the old one after the token lifetime. **Not implemented**:
  there is one key today.
- **What is missing for production?** See section 8.

## 8. What I would do next (and what is not done)

- A sweeper for payments stuck in `PROCESSING`; an operator view for `PENDING_VERIFICATION`.
- Per-service Kubernetes Secrets, TLS, an Ingress, NetworkPolicies; a managed database.
- Metrics and tracing (Micrometer, OpenTelemetry) — today there are logs with a correlation ID only.
- ShedLock or leader election for scheduled jobs; today every instance runs them (idempotently).
- JWT key rotation; refresh tokens; rate limiting at the gateway.
- Things written but not exercised: broker-down behaviour of the batch outbox, retry/skip of the
  batch job, a restart in the middle of a chunk step, Helm rollback, Jenkins SCM polling.
- The full list of deviations from the spec and of untested paths, per phase, is in `PROGRESS.md`.
