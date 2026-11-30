# Phase 9 — End-to-end test and following one request through the system

## What was built

- `e2e-tests`: one REST Assured scenario (`LedgerPayE2EIT`, 9 ordered steps) that uses the
  running Docker Compose stack **only through the API gateway**, like a real client.
- `scripts/e2e.sh` / `scripts/e2e.ps1`: start the stack, wait for it, run the scenario, then
  follow the payment's correlation ID through the logs of four services.

```
register -> login -> open 2 accounts -> deposit 1000 -> pay 250 (+ the same request again)
         -> balances 750 / 250 -> welcome mail + payment mail in Mailpit -> notification history
         -> customer may not start jobs -> admin runs reconciliation -> 0 mismatches
```

Run it:

```powershell
.\scripts\build-images.ps1     # once, or after code changes
.\scripts\e2e.ps1
```

## Where this test sits in the pyramid

| Level | Example here | Starts | Speed | Finds |
|---|---|---|---|---|
| Unit | `StatementCalculator`, `PaymentStateMachine` | nothing | milliseconds | logic mistakes |
| Slice | `@WebMvcTest`, `@DataJpaTest` | part of one Spring context | seconds | wiring of one layer |
| Integration (`*IT`) | `PaymentFlowIT`, `ReconciliationJobIT` | one service + containers + WireMock | tens of seconds | one service against real infrastructure |
| End-to-end | `LedgerPayE2EIT` | **everything** | minutes (mostly start-up) | what only shows when the real services talk to each other |

There are ~650 tests below and **one** scenario on top. That is deliberate. An end-to-end test is
slow, needs the whole stack, and when it fails it only says "something between the gateway and
Mailpit is broken". So it checks the *joins* — routing, tokens accepted across services, the
real ledger schema, real queues — and leaves the rules (limits, lockout, idempotency edge cases)
to the faster levels.

Things only this level proved:

- the gateway routes of all five business services work with a real JWT;
- payment-service's Feign call to account-service works with a real service token;
- batch-service can read account-service's real tables (its own ITs use a copy);
- an event written by one service really becomes an e-mail sent by another.

## How the test is written

**Plain HTTP client, no Spring.** The module has no `@SpringBootTest`. REST Assured reads like a
sentence:

```java
asCustomer().header("Idempotency-Key", key).header("X-Correlation-Id", CORRELATION_ID).body(body)
        .when().post("/api/v1/payments")
        .then().statusCode(201)
        .body("status", equalTo("COMPLETED"))
        .header("X-Correlation-Id", equalTo(CORRELATION_ID));
```

`given()` = prepare the request, `when()` = send it, `then()` = check the answer. `body("status", ...)`
takes a path into the JSON and a Hamcrest matcher.

**Ordered steps, shared state.** Unit tests must be independent. Here the steps are one story:
the payment needs the accounts, the accounts need the login. So the class uses
`@TestMethodOrder(OrderAnnotation.class)` and static fields — an exception that is right for a
scenario and wrong everywhere else.

**Repeatable.** Every run registers a new user (`e2e-<random>@example.com`) and adds a `runTag`
to the job parameters, so nothing has to be cleaned up and the test can run against the same
stack again and again.

**Asynchronous parts wait, they do not sleep.** The mail arrives some hundred milliseconds
after the payment. `await().atMost(90 s).untilAsserted(...)` polls Mailpit's API and passes as
soon as the mail is there.

**No secrets in the repository.** The customer password is generated in the test. The
administrator password is read by the script from the gitignored `infra/.env` and handed to the
test as the environment variable `E2E_ADMIN_PASSWORD`.

**One thing learned the hard way:** REST Assured is written in Groovy. Spring Boot 4 manages
Groovy 5; REST Assured 5.5 needs Groovy 4 and failed with a `NullPointerException` deep inside
Groovy on every GET. REST Assured 6.3.0 is built for Groovy 5. When a library throws from its own
internals, look at the versions of what it depends on (`mvnw dependency:tree`).

## Following one request: the correlation-ID walkthrough

The test sends its payment with the header `X-Correlation-Id: e2e-<uuid>`. That one ID is written
into every log line the request causes, in every service. This is the real trail of one run
(taken from `docker logs`, times in UTC):

| Time | Service | Logger | Message |
|---|---|---|---|
| 14:04:10.122 | account-service | `LedgerPostingService` | Posted TRANSFER e8f64ff6-… : `********0934` -> `********7826` |
| 14:04:10.126 | payment-service | `PaymentTransactions` | Payment e8f64ff6-… COMPLETED |
| 14:04:10.131 | api-gateway | `RequestLoggingFilter` | POST /api/v1/payments -> 201 (38 ms) |
| 14:04:10.901 | payment-service | `OutboxPublisher` | Published PaymentCompleted to payment.events |
| 14:04:10.907 | notification-service | `EmailSender` | Sent PAYMENT_COMPLETED e-mail to `e**@example.com` |

Read it top to bottom and you see the design:

1. The innermost call finishes first (account-service books the transfer), then payment-service
   marks the payment, then the gateway logs the whole request: **38 ms**, and the customer has
   the answer.
2. **770 ms later** — after the response — the outbox poller publishes the event and
   notification-service sends the mail 6 ms after that. The customer never waited for the e-mail.
3. Account numbers and the e-mail address are masked in the logs.

### How the ID travels

| Hop | Mechanism | Class |
|---|---|---|
| client → gateway | header `X-Correlation-Id`; created if missing or malformed | `CorrelationIdFilter` (platform-common) |
| inside a service | SLF4J **MDC**: a per-thread map that the log encoder prints with every line | `MdcKeys`, `logback-base.xml` |
| gateway → service | the gateway forwards the header | `CorrelationIdForwardingFilter` |
| payment → account (Feign) | a request interceptor copies the MDC value into the outgoing header | `AccountClientConfig` |
| service → queue | stored in the `OUTBOX_EVENTS` row, sent as JMS property `correlationId` | `OutboxPublisher` |
| queue → notification | the listener puts the property back into the MDC | `EventListeners` + `MdcScope` |

The outbox row is the interesting one: the poller runs on a scheduler thread long after the
HTTP request's thread (and its MDC) is gone. The ID survives because it was **saved with the
event**, not kept in memory.

### Do it yourself

```powershell
.\scripts\e2e.ps1
$id = Get-Content e2e-tests\target\e2e-correlation-id.txt
foreach ($s in 'api-gateway','payment-service','account-service','notification-service') {
    cmd /c "docker logs ledgerpay-$s 2>&1" | Select-String -SimpleMatch $id
}
```

```bash
id=$(cat e2e-tests/target/e2e-correlation-id.txt)
for s in api-gateway payment-service account-service notification-service; do
  docker logs ledgerpay-$s 2>&1 | grep -F "$id"
done
```

Each line is one JSON object (ECS format) with `@timestamp`, `service.name`, `log.logger`,
`message`, `correlationId`, and `userId` or `eventId` where they apply — which is what a log
platform such as Elasticsearch or Loki would index. Searching one field then gives this trail
across all services at once.

## Interview questions

1. **What is an end-to-end test, and why do you have so few?**
   It drives the deployed system from the outside. It is slow, needs everything running and gives a vague failure; so one scenario for the joins, hundreds of fast tests for the rules.
2. **What did the end-to-end test find that the integration tests could not?**
   Whether the real services fit together: gateway routes, tokens accepted by other services, batch reading the real ledger tables, an event really ending as a mail.
3. **What is a correlation ID?**
   One ID per incoming request, passed along every call and message and written into every log line, so the work of many services for one request can be found together.
4. **What is the MDC?**
   A per-thread map in the logging framework. Values put there are added to every log line of that thread. It must be cleared, or a pooled thread carries them into the next request.
5. **How does the ID survive an asynchronous hop?**
   It is not in memory any more by then. It is stored in the outbox row, sent as a JMS property, and the listener puts it back into the MDC.
6. **Why JSON logs?**
   A machine can index fields. "All lines with correlationId X" is one query instead of a regular expression over free text.
7. **How do you test something asynchronous without `Thread.sleep`?**
   Awaitility: poll a condition until it holds or a timeout expires. Fast when the system is fast, patient when it is slow.
8. **Your end-to-end test fails in CI but passes locally. What do you look at?**
   Timing first (services healthy but not yet in the gateway's registry — the script waits for that), then leftover data (the test uses fresh users), then the logs by correlation ID.
