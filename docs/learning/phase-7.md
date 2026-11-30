# Phase 7 — notification-service: messaging done properly

## What was built

`notification-service` (port 8084, schema `NOTIFY`) is the **asynchronous end** of LedgerPay.
Nobody calls it to send an e-mail. It listens to three queues, turns each event into an e-mail,
sends it through SMTP (Mailpit in development) and keeps a history.

```
auth-service ──outbox──> user.events ──────┐
payment-service ─outbox─> payment.events ──┼──> notification-service ──SMTP──> Mailpit
batch-service ──outbox──> statement.events ┘         │
                                                     └──> NOTIFY schema (history, processed IDs, contacts)
```

| Package | Class | Job |
|---|---|---|
| `messaging` | `EventListeners` | three `@JmsListener` methods, one per queue |
| `messaging` | `LedgerPayEventMessageConverter` | JMS text message → the right event record |
| `messaging` | `JmsConfig` | redelivery policy, transacted listener factory, error logging |
| `service` | `NotificationHandler` | the flow: already done? → who and what → send → record |
| `service` | `NotificationRecorder` | every database access, each method its own transaction |
| `service` | `EmailSender` | wraps `JavaMailSender`, turns a mail failure into "try again" |
| `domain` | `EmailTemplates` | the four mail texts, pure functions |
| `domain` | `Notification`, `ProcessedMessage`, `UserContact` | the three tables |
| `api` | `NotificationController` | `GET /api/v1/notifications`, `GET /api/v1/admin/notifications/failed` |

## The core ideas

### 1. Why messaging at all

payment-service could call notification-service over HTTP. Then a slow mail server would make
payments slow, and a notification outage would make payments fail. With a queue in between,
payment-service only writes an event (through its outbox) and is finished. If this service is
down for an hour, the messages wait in the broker and the mails go out when it is back.
That is **temporal decoupling**: sender and receiver do not have to be up at the same time.

### 2. Queue vs topic

- **Queue** (point-to-point): each message goes to exactly ONE consumer. Several consumers on one
  queue share the work (competing consumers). LedgerPay uses queues.
- **Topic** (publish/subscribe): each message goes to EVERY subscriber. Good when several
  different services each need their own copy.

We use queues because today there is one kind of consumer per event stream. If a second service
needed payment events too, ActiveMQ's virtual topics (a topic that fans out into one queue per
consumer group) would be the next step.

### 3. Acknowledgement modes and the transacted session

The broker must know when it may forget a message.

| Mode | When the message is acknowledged | Risk |
|---|---|---|
| `AUTO_ACKNOWLEDGE` | when the listener method returns | simple; little control |
| `CLIENT_ACKNOWLEDGE` | when the code calls `message.acknowledge()` | easy to forget |
| `DUPS_OK_ACKNOWLEDGE` | lazily, in batches | duplicates |
| **transacted session** | when the session **commits** | what we use |

`factory.setSessionTransacted(true)` in `JmsConfig` means: the listener method returns normally →
commit → the message is gone. The method throws → **rollback** → the broker's client hands the
same message out again. So "throw an exception" is how the code says "I could not do this, give
it to me again".

Note this is a *JMS-local* transaction. It is not joined with the database transaction (that
would need XA / two-phase commit, which the spec avoids). The gap between the two is closed by
idempotency — see point 5.

### 4. Redelivery and the dead-letter queue (DLQ)

`JmsConfig.redeliveryPolicyCustomizer` sets: 3 redeliveries, first after 1 s, then doubled
(1 s, 2 s, 4 s — *exponential backoff*, so a struggling mail server is not hammered).
After delivery number 4 fails, the broker moves the message to a dead-letter queue.

`infra/activemq/activemq.xml` uses an *individual* dead-letter strategy, so the message goes to
`DLQ.payment.events`, not into one shared `ActiveMQ.DLQ` for everything. An operator can then see
which stream has a problem, fix the cause, and move the messages back.

Two kinds of failure, two exception types:

| Exception | Meaning | Example |
|---|---|---|
| `TransientNotificationException` | may work later | mail server down; contact details not here yet |
| `PoisonMessageException` | will never work | broken JSON, unknown event type |

Both end in the DLQ after the redeliveries (ActiveMQ's client cannot skip the retries per
message). They differ in how they are logged — WARN vs ERROR — and in what you do afterwards.

A detail worth knowing: a payment event can **overtake** the `UserRegistered` event of the same
user, because they travel on different queues. The handler then has no e-mail address yet. It
throws the transient exception; a second later the contact is there and the redelivery succeeds.
This really happened during verification — the log showed `No contact details yet for user …`
once, then the mail went out.

### 5. At-least-once delivery and the idempotent consumer

The broker guarantees **at least once**, never exactly once. The same message arrives twice when
the consumer crashed after doing the work but before the commit, or when the *producer's* outbox
published twice. So the consumer must make repeating harmless:

```java
if (recorder.alreadyProcessed(event.eventId())) { return; }   // 1. cheap check
...
emailSender.send(delivery.email());                            // 2. the side effect
recorder.recordSent(eventId, userId, email);                   // 3. remember it
```

`recordSent` inserts into `PROCESSED_MESSAGES` (primary key = event ID) **and** the history row
in one database transaction. The check in step 1 is only an optimisation; the **primary key is
the real guarantee**. If two deliveries of one event race, the second insert fails with a
duplicate-key error, which the handler treats as "someone else already did it".

`ProcessedMessage` implements `Persistable` and says `isNew() == true`. Without it, Spring Data
sees an entity with a pre-set ID, assumes it might exist, and runs a `SELECT` followed by an
`UPDATE`/`INSERT` (a *merge*) — which would silently succeed for a duplicate. With `isNew()`
the repository does a plain `INSERT`, and the database says no.

### 6. Send first or record first?

Sending mail and writing to Oracle cannot be made atomic. One order must be chosen:

- **send → record** (ours): a crash in between → the event comes again → the mail is sent twice.
- **record → send**: a crash in between → the event counts as done → the mail is never sent.

A rare duplicate "payment completed" mail is annoying. A missing one is a support ticket. So:
send first. It also keeps the remote call (SMTP) outside any database transaction, a
project-wide rule.

### 7. The message converter

`@JmsListener` methods take a `LedgerPayEvent` parameter. `LedgerPayEventMessageConverter` does
the translation: it reads the `eventType` property, asks `EventTypes.classFor` for the record
class (an allowlist — a message can never make us load an arbitrary class), and parses the JSON
body with Jackson. Anything wrong becomes a `PoisonMessageException`.

The handler then uses a **pattern-matching switch over the sealed interface** — no `default`
branch. Adding a fifth event type to `event-contracts` makes this service fail to compile until
someone decides what mail it sends.

### 8. Correlation ID across the queue

An HTTP request gets its correlation ID from a servlet filter. A JMS message has no filter.
The outbox publisher copies the ID into a message property, and `EventListeners.handle` puts it
back into the logging MDC (`MdcScope`, try-with-resources, so it is always removed). The log
lines of the mail therefore carry the same ID as the HTTP request that made the payment.

### 9. Privacy

The history stores `RECIPIENT_MASKED` (`s**@example.com`), not the address. The full address is
only in `USER_CONTACTS`, which exists so that mails can be sent. `EmailMessage.toString()` hides
the address, so an accidental `log.info("{}", email)` leaks nothing.

## JMS vs Kafka (a very likely interview question)

| | JMS broker (ActiveMQ) | Kafka |
|---|---|---|
| Model | queue: a message is **removed** once consumed | log: messages **stay**; each consumer group keeps its own offset |
| Re-reading old messages | no | yes (replay from any offset) |
| Ordering | per queue with one consumer | per partition |
| Per-message retry / DLQ | built into the broker | you build it (retry topics) |
| Typical use | commands and tasks, moderate volume, transactions | event streams, very high volume, analytics, replay |
| Standard | JMS / Jakarta Messaging API (portable) | its own protocol and client |

Honest answer for this project: notifications are *tasks* ("send this mail once"), volume is
small, and per-message redelivery with a DLQ is exactly what a broker gives for free. Kafka would
be chosen if several teams needed to replay the payment history.

## How it was tested

- `NotificationUnitTest` (24 tests, no Spring, no Docker): templates, converter, the handler's
  order of calls and every failure branch, recorder and sender with Mockito. `domain` + `service`
  line coverage 93.1 %.
- `NotificationFlowIT` (8 tests): real Oracle, real ActiveMQ **started with the repository's own
  `activemq.xml`**, real Mailpit. It checks the welcome mail, the payment mails, a duplicate event
  producing one mail, broken JSON and unknown types landing in `DLQ.<queue>`, a failing message
  not blocking healthy ones, and the security of the two endpoints.
- Asynchronous assertions use **Awaitility** (`await().atMost(...).untilAsserted(...)`) — never
  `Thread.sleep`.

One thing the test taught: the broker's dead-letter copy has a fresh `JMSXDeliveryCount` of 1.
The proof of "four deliveries" is the property `dlqDeliveryFailureCause`, which reads
`Delivery[4] exceeds redelivery policy limit`.

## Try it yourself

```powershell
.\scripts\up.ps1
.\scripts\verify-apps.ps1
```

Then open http://localhost:8025 (Mailpit) and see the mails, and http://localhost:8161
(ActiveMQ console, login from `infra/.env`) → Queues. Requests are in `http/notifications.http`.

To see a redelivery and the DLQ with your own eyes: `docker stop ledgerpay-mailpit`, make a
payment, watch `docker logs -f ledgerpay-notification-service` (four attempts), then look at
`DLQ.payment.events` in the console and at `GET /api/v1/admin/notifications/failed`.

## Interview questions

1. **Why does payment-service not call notification-service directly?**
   Decoupling. A mail problem must not slow down or fail a payment. The queue buffers while the consumer is down.
2. **Queue or topic — what is the difference, and which do you use?**
   Queue: one consumer gets each message. Topic: every subscriber gets a copy. Queues here, one consumer type per stream.
3. **What delivery guarantee do you have?**
   At least once. Outbox on the producer side (no lost events), transacted session on the consumer side (no lost messages), idempotent consumer against the duplicates this creates.
4. **How do you make the consumer idempotent?**
   Every event has a UUID. It is inserted into `PROCESSED_MESSAGES` (primary key) in the same transaction as the history row. A second insert fails.
5. **What is a transacted session?**
   Receiving is part of a JMS transaction. Commit = acknowledge. Rollback (an exception) = the message is delivered again.
6. **What is a dead-letter queue, and when does a message go there?**
   A parking queue for messages that failed all redeliveries (here 1 + 3). It keeps a poison message from blocking the queue forever and keeps the evidence.
7. **What is a poison message?**
   One that can never be processed (broken body, unknown type). Retrying is pointless; it belongs in the DLQ and needs a human.
8. **Why exponential backoff?**
   If the mail server is overloaded, retrying immediately makes it worse. Waiting longer each time gives it room to recover.
9. **Is sending the mail and saving the history atomic?**
   No. We send first, then record. A crash in between causes a duplicate mail, never a lost one. Making it atomic would need XA, which costs more than the problem.
10. **Messages on different queues arrived in the "wrong" order. What happens?**
    A payment event can arrive before the user's contact details. The handler throws a transient exception and the redelivery a second later succeeds. Ordering is only guaranteed within one queue with one consumer.
11. **JMS or Kafka?**
    See the table above: broker for tasks with per-message retry; Kafka for replayable high-volume streams.
