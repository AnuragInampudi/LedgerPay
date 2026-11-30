# Payment flow

How `POST /api/v1/payments` is processed. The numbered steps match the comments in
`PaymentService.pay`. The key property: **no database transaction is open while a remote call is
in flight.**

```mermaid
sequenceDiagram
    autonumber
    actor C as Client
    participant GW as api-gateway
    participant P as payment-service
    participant DB as PAYMENT schema
    participant A as account-service
    participant MQ as ActiveMQ

    C->>GW: POST /api/v1/payments<br/>Authorization: Bearer JWT<br/>Idempotency-Key: K
    GW->>GW: verify JWT, add X-Correlation-Id
    GW->>P: forward (lb://payment-service)

    rect rgb(235, 245, 255)
    note over P,DB: Step 1 - idempotency (own transaction)
    P->>DB: INSERT IDEMPOTENCY_KEYS (user, K, hash, IN_PROGRESS)
    alt key already used
        DB-->>P: unique constraint violation
        P->>DB: SELECT the existing row
        alt same hash, COMPLETED
            P-->>C: 200 + Idempotent-Replayed: true (stored response)
        else same hash, IN_PROGRESS
            P-->>C: 409 REQUEST_IN_PROGRESS
        else different hash
            P-->>C: 422 IDEMPOTENCY_KEY_REUSED
        end
    end
    end

    note over P,A: Step 2 - no transaction
    P->>A: GET /internal/v1/accounts/{id}/owner (service token)
    A-->>P: owner, currency, account number
    P->>P: owner == JWT sub? otherwise 404

    rect rgb(235, 245, 255)
    note over P,DB: Step 3 - transaction #1
    P->>DB: SUM of today's payments
    P->>P: LimitRules (self transfer, single max, daily limit)
    P->>DB: INSERT PAYMENTS (status PROCESSING)
    P->>DB: COMMIT
    end

    note over P,A: Step 4 - no transaction. Retry / circuit breaker / bulkhead / timeouts
    P->>A: POST /internal/v1/transfers (reference = payment id)
    alt 201 or 200
        A-->>P: POSTED
    else 4xx business rejection
        A-->>P: 422 INSUFFICIENT_FUNDS (not retried)
    else timeout, 5xx after 3 attempts, circuit open
        A--xP: no usable answer -> outcome UNKNOWN
    end

    rect rgb(235, 245, 255)
    note over P,DB: Step 5 - transaction #2
    alt POSTED
        P->>DB: UPDATE PAYMENTS -> COMPLETED
        P->>DB: INSERT OUTBOX_EVENTS (PaymentCompleted)
    else rejected
        P->>DB: UPDATE PAYMENTS -> FAILED (failure code)
        P->>DB: INSERT OUTBOX_EVENTS (PaymentFailed)
    else unknown
        P->>DB: UPDATE PAYMENTS -> PENDING_VERIFICATION (next check in 30 s)
    end
    P->>DB: UPDATE IDEMPOTENCY_KEYS -> COMPLETED + response body
    P->>DB: COMMIT
    end

    P-->>C: 201 payment (COMPLETED | FAILED | PENDING_VERIFICATION)

    note over P,MQ: later, every second - OutboxPublisher
    P->>DB: SELECT NEW events FOR UPDATE SKIP LOCKED
    P->>MQ: send to payment.events (eventId, eventType, correlationId)
    P->>DB: UPDATE OUTBOX_EVENTS -> PUBLISHED
```

## Recovery of an unknown outcome

Runs every 30 seconds (`PaymentVerifier`). It never guesses; it asks.

```mermaid
sequenceDiagram
    autonumber
    participant J as PaymentVerifier
    participant DB as PAYMENT schema
    participant A as account-service

    J->>DB: payments PENDING_VERIFICATION that are due
    loop each payment
        J->>A: GET /internal/v1/transfers/{reference}
        alt 200 - it was booked
            J->>DB: COMPLETED + PaymentCompleted event
        else 404 and older than 2 minutes
            J->>A: POST /internal/v1/transfers (same reference - idempotent)
            A-->>J: POSTED or rejection
            J->>DB: COMPLETED or FAILED + event
        else 404 and young, or account-service unreachable
            J->>DB: attempts + 1, next check in 30 s
        else 5th look without an answer
            J->>DB: FAILED (VERIFICATION_TIMEOUT) + PaymentFailed event
        end
    end
```

## State machine

```mermaid
stateDiagram-v2
    [*] --> INITIATED
    INITIATED --> PROCESSING
    PROCESSING --> COMPLETED: transfer posted
    PROCESSING --> FAILED: business rejection
    PROCESSING --> PENDING_VERIFICATION: outcome unknown
    PENDING_VERIFICATION --> COMPLETED: verification found the transfer
    PENDING_VERIFICATION --> FAILED: rejected on resend, or gave up
    COMPLETED --> [*]
    FAILED --> [*]
```
