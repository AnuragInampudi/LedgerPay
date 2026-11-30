# ADR-0011: Payments use two short transactions around the remote call, and never guess an unknown outcome

- **Status:** Accepted
- **Date:** 2026-11-30
- **Phase:** 6 (spec §3.3 decisions 4, 7 and 8)

## Context

A payment touches two services with two databases: payment-service records the payment,
account-service moves the money. The call between them can fail in a way that leaves the caller
ignorant: a timeout means "the request may or may not have been processed". Clients of
payment-service have the same problem one level up and will retry their `POST`.

## Decision

1. **No remote call inside a database transaction.** `PaymentService.pay` holds no transaction.
   It runs: idempotency check (own transaction) → owner lookup (remote) → **transaction #1**
   (limits, insert payment as `PROCESSING`) → transfer (remote) → **transaction #2** (final
   status, outbox event, stored response).
2. **An `Idempotency-Key` header is mandatory.** The key is stored per user with a SHA-256 of the
   canonical request. The unique constraint `(USER_ID, IDEMPOTENCY_KEY)` is the lock.
   Same key + same request → the stored response (HTTP 200, `Idempotent-Replayed: true`);
   still running → 409; different request → 422. Keys are deleted after 24 hours.
3. **The ledger reference is the payment's public ID**, fixed at creation and sent on every
   attempt. account-service books a reference at most once, which makes retries safe.
4. **Three outcomes, not two.** `TransferOutcome` is `Posted`, `Rejected` or `Unknown`.
   A 4xx is a final business answer. A timeout, connection error, 5xx after retries, an open
   circuit or a full bulkhead is `Unknown`.
5. **Unknown → `PENDING_VERIFICATION`.** A job asks account-service by reference every 30 seconds:
   found → `COMPLETED`; not found and older than 2 minutes → send the transfer again (idempotent);
   unresolved after 5 looks → `FAILED(VERIFICATION_TIMEOUT)`.
6. **A new payment always answers 201**; the body's `status` says `COMPLETED`, `FAILED` or
   `PENDING_VERIFICATION`. Refusals before a payment exists (validation, limits, unknown account)
   are 4xx and free the key.
7. **Pending payments count towards the daily limit**, so an unknown outcome cannot be used to exceed it.

## Alternatives considered

| Option | Why not |
|---|---|
| One transaction around everything | Holds a connection and locks for the duration of a remote call; a rollback cannot undo a transfer that account-service already committed. |
| Treat a timeout as failure | The customer may have been charged for a payment we report as failed. |
| Treat a timeout as success | We may report a payment that never happened. |
| Saga with compensation (reverse the transfer on failure) | Needed when several services each make a change. Here one service moves money and the other only records, so asking "did it happen?" is simpler than undoing. |
| Distributed transaction (XA) | Not available over REST, and ruled out by the spec. |
| Store only the key, not the response | A replay could not return the original answer; the client would have to fetch the payment separately. |

## Consequences

- **Good:** money moves at most once per payment even with client retries, service retries,
  timeouts and crashes; every state a payment can be in is explicit and tested with WireMock.
- **Bad:** a customer can receive `PENDING_VERIFICATION` and must check again later; resolution
  takes at least 30 seconds.
- **Bad:** a crash between transaction #1 and #2 leaves a payment `PROCESSING` forever and its key
  `IN_PROGRESS` until it expires. A job that sweeps stale `PROCESSING` rows into
  `PENDING_VERIFICATION` is future work; the row itself is the evidence needed to do it.
- **Bad:** the daily-limit check is a `SUM` without a lock: two simultaneous payments can each see
  room and together exceed the limit slightly.
- **Bad:** the verification and cleanup jobs run on every instance. They are idempotent, so this
  is wasteful rather than wrong; ShedLock would fix it.
- **Detail:** amounts read back from Oracle lose trailing zeros; `Money.amountText()` formats
  them for events and requests.
