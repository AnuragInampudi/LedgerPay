# ADR-0007: Publish events through a transactional outbox

- **Status:** Accepted
- **Date:** 2026-11-29
- **Phase:** 3 (spec §3.3 decisions 5 and 6; reused in Phases 6 and 8)

## Context

Some business changes must be announced to other services: a user registered, a payment
completed, a statement was generated. The change is a database write; the announcement is a JMS
message. These are two systems, and a process can crash between any two lines of code:

- send the message first, then the commit fails → an event about something that never happened;
- commit first, then the send fails → the event is lost.

No ordering of "write" and "send" is safe. This is the *dual-write problem*.

## Decision

1. The service inserts the event as a row into its own `OUTBOX_EVENTS` table **in the same
   database transaction** as the business change. `OutboxService.enqueue` is declared with
   `Propagation.MANDATORY`, so calling it outside a transaction fails immediately.
2. A scheduled `OutboxPublisher` (every second) reads the oldest `NEW` rows, locks them with
   `SELECT … FOR UPDATE SKIP LOCKED`, sends each as a JMS text message with the properties
   `eventId`, `eventType`, `eventVersion`, `correlationId`, `occurredAt`, and marks it `PUBLISHED`.
3. A failed send increments `ATTEMPTS`; after 10 attempts the row becomes `FAILED` and an ERROR is logged.
4. Delivery is **at least once**. Consumers must be idempotent and de-duplicate on `eventId`.
5. Each service that publishes events has **its own copy** of these classes and its own table.

## Alternatives considered

| Option | Why not |
|---|---|
| XA / two-phase commit across Oracle and ActiveMQ | One atomic transaction over both, but it needs a transaction manager, is slow, blocks on coordinator failure and is exactly what the spec rules out ("No XA/2PC"). |
| Send after commit (`@TransactionalEventListener(AFTER_COMMIT)`) | Simple, but a crash right after the commit loses the event with no trace. |
| Change data capture (Debezium reading the redo log) | Removes polling and is the industrial solution. Extra infrastructure not in the spec. |
| Outbox code in `platform-common` | Avoids three copies, but would pull JPA and JMS into a library used by services that need neither, and hide the mechanism this project is meant to teach. |

## The documented exception to "no remote calls inside a database transaction"

The JMS send happens **inside** the publisher's transaction. The row locks from
`FOR UPDATE SKIP LOCKED` last only as long as the transaction, and they are what prevents two
publishers from sending the same rows. The rule exists to avoid holding locks on *business* rows
while waiting for a slow service. Here only outbox rows are locked — no user request touches
them — and a batch is at most 50 rows. The risk is accepted and limited by the batch size.

## Consequences

- **Good:** an event exists if and only if the business change was committed. A broker outage
  delays events instead of losing them.
- **Bad:** duplicates are possible (crash between "sent" and "marked PUBLISHED"), so every
  consumer needs de-duplication.
- **Bad:** events arrive up to about a second late, and ordering across events is not guaranteed.
- **Bad:** published rows accumulate; a cleanup job is future work.
- **Bad:** with several instances every instance polls. `SKIP LOCKED` keeps that correct but it
  is wasteful; ShedLock or leader election would be the next step.
- **Oracle detail:** `FOR UPDATE` cannot be combined with `FETCH FIRST n ROWS`, so the publisher
  first reads the IDs of the oldest rows and then locks those IDs in a second query.
