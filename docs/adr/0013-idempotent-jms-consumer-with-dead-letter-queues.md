# ADR-0013: Idempotent JMS consumer, send-then-record, per-queue dead-letter queues

- Status: Accepted
- Date: 2026-11-30
- Phase: 7

## Context

notification-service consumes `payment.events`, `statement.events` and `user.events` and sends
e-mails. Three things cannot be avoided:

1. The broker delivers **at least once**. Duplicates happen (consumer crash before commit,
   outbox publishing twice).
2. Sending a mail (SMTP) and writing to Oracle are two systems. They cannot commit together
   without XA, which the spec does not use.
3. Some messages fail for a while (mail server down), some forever (broken JSON).

## Decision

- **Transacted JMS sessions.** A listener that throws rolls the session back; the message is
  redelivered. Commit happens only after the handler returned.
- **Idempotency by event ID.** `PROCESSED_MESSAGES.EVENT_ID` is a primary key. It is inserted in
  the same database transaction as the `NOTIFICATIONS` history row. A check before the work
  avoids most duplicates; the primary key catches the rest.
- **Send first, record second.** A crash between the two produces a duplicate mail on
  redelivery, never a missing one. The SMTP call stays outside any database transaction.
- **Redelivery: 3 times with exponential backoff (1 s, 2 s, 4 s)**, configured on the ActiveMQ
  connection factory. Then the broker moves the message to **`DLQ.<queue>`** (individual
  dead-letter strategy in `infra/activemq/activemq.xml`).
- **On the last failed attempt a `FAILED` history row is written**, so administrators see failed
  mails through `GET /api/v1/admin/notifications/failed` without opening the broker console.
- **Contact details come from `UserRegistered` events** (table `USER_CONTACTS`), not from a call
  to auth-service. An event for a user whose contact has not arrived yet is treated as transient.

## Consequences

- A mail can, rarely, be sent twice. Accepted; the opposite (silently missing) is worse.
- Poison messages are also retried 3 times before they are dead-lettered. ActiveMQ's client-side
  redelivery policy has no per-message "do not retry". With a 1 s start delay this costs 7 s.
- An event for a user that was registered before this service existed and whose `UserRegistered`
  message is gone would end in the DLQ. Queues are durable and the outbox republishes, so this
  needs a lost broker volume to happen; the fix is to replay `user.events` from auth-service's outbox.
- Nothing consumes the dead-letter queues automatically. Moving messages back is a manual
  operator action (ActiveMQ console). Deliberate: a human should look at the cause first.

## Alternatives considered

- **XA / JTA across broker and database**: exactly-once processing, but heavy, slow and out of scope.
- **Record first, then send**: no duplicate mails, but a crash loses a mail without a trace.
- **Fetch the e-mail address from auth-service by REST**: always current, but couples the
  consumer to another service's availability — the thing messaging is meant to avoid.
- **One shared `ActiveMQ.DLQ`**: simpler, but mixes all streams and hides where the problem is.
