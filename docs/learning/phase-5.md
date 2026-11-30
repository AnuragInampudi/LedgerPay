# Phase 5 — account-service, the ledger: what was built and what to learn from it

This is the phase interviewers will dig into. Everything here is about one question:
**how do you move money correctly when many requests arrive at once and the network is unreliable?**

## 1. What was built

| Endpoint | Caller | Purpose |
|---|---|---|
| `POST /api/v1/accounts` | customer | Open an account (max 5) |
| `GET /api/v1/accounts`, `/{id}` | customer | Own accounts only (404 for others) |
| `GET /api/v1/accounts/{id}/transactions` | customer | Paginated statement, newest first |
| `POST /api/v1/accounts/{id}/deposits` | customer | Sandbox top-up, needs `Idempotency-Key` |
| `PATCH /api/v1/admin/accounts/{id}/status` | admin | Freeze / close, `If-Match` version |
| `GET /api/v1/admin/accounts/{id}/audit` | admin | Audit trail |
| `POST /internal/v1/transfers` | service (scope `internal`) | Move money, idempotent on `reference` |
| `GET /internal/v1/transfers/{reference}` | service | "Did this transfer happen?" |
| `GET /internal/v1/accounts/{id}/owner` | service | Owner, currency, status |

Key classes: `Account`, `JournalEntry`, `LedgerEntry`, `TransferResult` (sealed),
`LedgerPostingService` (the transaction), `TransferService` (around the transaction),
`AuditService`, `AccountService`.

### Numbers

| Tests | Count |
|---|---|
| Unit: domain (`AccountDomainTest`), mapper, services with Mockito | 74 |
| Web slice (`AccountApiWebMvcTest`) | 21 |
| Integration on Oracle (`LedgerIT`) | 20 |

Coverage of `domain` + `service`: **94.4 %** from unit and slice tests alone, 96.2 % with the integration tests.

Measured in `LedgerIT` (laptop, Oracle 23ai Free in Docker):
- 100 parallel transfers of 10.00 from 1000.00 → 100 posted, balance exactly 0.
- 150 parallel transfers on 1000.00 → exactly 100 posted, 50 refused, never negative.
- 50 A→B plus 50 B→A at once → 100 posted, no deadlock.
- One reference sent 20 times at once → 1 journal.
- Statement page of 20 lines: **3** SQL statements with the entity graph, **22** without.

## 2. Double-entry bookkeeping

Money is never *changed*; it is *moved*. A **journal** is one business event; it has a `DEBIT`
entry on the account money leaves and a `CREDIT` entry on the account it reaches.

```
Journal PAY-1 (TRANSFER 250.00 USD)
   DEBIT   Alice   250.00   balance_after  750.00
   CREDIT  Bob     250.00   balance_after  250.00
                   ------
   credits - debits = 0
```

Three invariants follow, and `LedgerIT` checks each one in SQL:
1. every journal sums to zero;
2. each account's balance equals the sum of its entries;
3. all balances together are zero (deposits come *from* a `SYSTEM_FUNDING` account that goes negative).

The ledger is **append-only**. A mistake is corrected by a new `REVERSAL` journal, never by
editing. The balance column is only a cache of the ledger, and `JournalEntry.post` is the only
code that touches it.

## 3. Transactions and isolation

### ACID
- **Atomicity** — all or nothing. A transfer writes 1 journal, 2 entries, 2 balances and 1 audit
  row; a failure anywhere undoes all six.
- **Consistency** — constraints hold at commit (`CHECK balance >= 0`, unique reference).
- **Isolation** — concurrent transactions do not see each other's half-finished work.
- **Durability** — a committed change survives a crash.

### Isolation levels
| Level | Prevents | Still allows |
|---|---|---|
| READ UNCOMMITTED | — | dirty reads |
| **READ COMMITTED** (Oracle's default, used here) | dirty reads | non-repeatable reads, phantoms, **lost updates** |
| REPEATABLE READ | + non-repeatable reads | phantoms |
| SERIALIZABLE | everything | — (pays with failures/retries) |

Oracle offers READ COMMITTED and SERIALIZABLE. Readers never block writers (it shows each
statement a consistent snapshot — MVCC).

### The lost update, concretely
Balance 100. Two transfers of 80 at the same time under READ COMMITTED, no locks:

```
T1: read balance = 100          T2: read balance = 100
T1: 100 >= 80, ok               T2: 100 >= 80, ok
T1: write 20, commit            T2: write 20, commit      -> 160 left an account that had 100
```
Isolation level alone does not stop this. A **lock** does.

## 4. Pessimistic vs optimistic locking

### Pessimistic — `SELECT … FOR UPDATE`
```java
@Lock(LockModeType.PESSIMISTIC_WRITE)
@Query("select a from Account a where a.id = :id")
Optional<Account> lockById(Long id);
```
The row is locked until the transaction ends. A second transaction asking for the same lock
**waits**, then reads the *new* balance. "Expect a conflict; queue."

### Optimistic — `@Version`
No lock. Each row has a version number; every update is
`UPDATE … SET …, VERSION = VERSION + 1 WHERE ID = ? AND VERSION = ?`. If someone else changed the
row, zero rows match and Hibernate throws `OptimisticLockingFailureException` (HTTP 409).
"Expect no conflict; detect it if it happens."

### Which one where
- **Transfers: pessimistic.** Conflicts are likely on a busy account and a retry storm is
  expensive. The lock is held for milliseconds.
- **Admin status change: optimistic**, with the version in the `If-Match` header. You cannot hold
  a database lock while a person reads a screen.

### A Hibernate trap we avoided
If an entity is already loaded in the session and you then run a locking query for it, Hibernate
returns the **already loaded object** — with the balance read *before* the lock. So the service
first fetches only the **IDs** (`select a.id …`) and lets the locking query load the entity fresh.

## 5. Deadlocks and lock ordering

Alice pays Bob while Bob pays Alice:

```
T1: lock Alice ............ wait for Bob  ─┐
T2: lock Bob .............. wait for Alice ─┘   each waits for the other: deadlock
```
Oracle detects it and kills one statement with ORA-00060, but that is a failure the user sees.

**Fix: always lock in the same order.** `LedgerPostingService` locks the account with the smaller
ID first, regardless of direction:

```java
Long firstId = Math.min(sourceId, destinationId);
Long secondId = Math.max(sourceId, destinationId);
```
Now both transactions ask for Alice first; one gets it, the other waits, no cycle is possible.
Proof: `transfersInBothDirections_doNotDeadlock` (50 + 50 concurrent) and two unit tests that
verify the lock order with Mockito's `InOrder` for both directions.

## 6. Idempotency

A caller that gets a timeout does not know whether the transfer happened. If it must not retry,
payments get lost; if it retries blindly, money moves twice. **Idempotency** makes the retry safe:
the same request any number of times has the effect of one.

Three layers, from polite to absolute:
1. **Check before locking** — journal with this `reference` exists? return the original result.
2. **Check again after locking** — two identical requests may both pass check 1; the second waits
   for the lock and then sees the first one's committed journal.
3. **Unique constraint on `REFERENCE`** — if anything slips through, the database refuses the
   second insert. `TransferService` catches that *outside* the (now dead) transaction and returns
   the winner's journal.

A replay returns the balance **as it was after the original posting**, not today's — a replay
must look exactly like the first answer. And the same reference with a *different amount* is a
409, not a replay.

## 7. Transaction propagation and `REQUIRES_NEW`

`@Transactional(propagation = …)` says what to do when a transactional method is called:

| Propagation | Meaning | Used for |
|---|---|---|
| `REQUIRED` (default) | join the caller's transaction, or start one | most methods |
| `MANDATORY` | there must be one; else throw | `AuditService.recordSuccess` |
| `REQUIRES_NEW` | suspend the caller's; run in a new one that commits on its own | `AuditService.recordRejection` |

**Why:** a *success* audit row must commit or roll back together with the transfer.
A *rejection* must stay on record even if the surrounding transaction rolls back — refused
attempts are what an auditor looks for. Test: `rejectionAudit_survivesARollbackOfTheSurroundingTransaction`.

**The catch:** `REQUIRES_NEW` needs a **second database connection** while the first is
suspended. Under load, many threads each hold a connection waiting for a row lock, and the thread
that holds the lock asks for another connection → the pool is empty → everything stalls. So
`TransferService` writes the rejection audit **after** the posting transaction has ended.

Also remember from Phase 3: propagation only works through the Spring proxy — the two methods
must be on different beans.

## 8. The N+1 select problem

A statement line needs the entry *and* its journal (reference, description). `journal` is a lazy
association. Loading 20 entries and touching each journal:

```
1 query   select 20 entries
20 queries select journal where id = ?      <- "N"
```
Fix: fetch them together.
```java
@EntityGraph(attributePaths = "journal")   // or: join fetch in JPQL
Page<LedgerEntry> findStatement(...)
```
`LedgerIT` counts prepared statements with Hibernate statistics: **3** with the graph (load
account, page, count) versus **22** without. For the account *list* we avoid entities altogether
with a **projection** — a JPQL constructor expression into a record.

Related settings: every `@ManyToOne` is `LAZY` (JPA's default is EAGER), and
`open-in-view: false` makes accidental lazy loading outside the service fail loudly.

## 9. JPA entity lifecycle

| State | Meaning |
|---|---|
| **transient** | `new Account()` — Hibernate does not know it |
| **managed** | loaded or `save`d inside a transaction; changes are tracked and written at flush (**dirty checking**) — no `save()` needed |
| **detached** | the transaction ended; changes are no longer tracked |
| **removed** | scheduled for deletion |

- **Flush** = send pending SQL; happens before commit and before queries. `saveAndFlush` forces
  it — used so a unique-constraint violation surfaces at a known line.
- **First-level cache** = the session's map of loaded entities; one object per row per session
  (the reason for the "IDs first" trick above).
- `CascadeType.PERSIST` on `JournalEntry.entries`: saving the journal saves its two entries.

## 10. Sealed result types instead of exceptions

`TransferResult` is a sealed interface with eight records. "Insufficient funds" is an *expected*
answer, so it is a value, not an exception. `TransferResultMapper` turns it into an API error with
a pattern-matching `switch` that has **no `default`** — add a ninth outcome and it stops compiling.

## 11. Security rules of this service

| Area | Needs | Checked where |
|---|---|---|
| `/api/v1/accounts/**` | role `CUSTOMER` | URL rule |
| own account only | owner = JWT `sub` | `AccountService.getOwned` → **404**, not 403 |
| `/api/v1/admin/**` | role `ADMIN` | URL rule + `@PreAuthorize` |
| `/internal/**` | scope `internal` | URL rule + `@PreAuthorize`; and the gateway hides it |

The user ID always comes from the token, never from the URL or body.

## 12. Common pitfalls

1. Checking the balance and updating it without a lock.
2. Locking two rows in "source, destination" order.
3. Loading an entity, then locking it, and trusting the loaded copy.
4. Retrying a non-idempotent money operation after a timeout.
5. Catching a constraint violation *inside* the transaction and continuing (it is rollback-only).
6. `REQUIRES_NEW` while holding locks, with a small connection pool.
7. Returning 403 for someone else's resource (confirms it exists).
8. `EAGER` associations and lazy loading in loops.
9. Updating or deleting ledger rows to "fix" data.
10. Trusting a cached balance without ever reconciling it.

## 13. Ten likely interview questions, with model answers

**1. Two requests withdraw from the same account at the same time. How do you keep the balance correct?**
I lock the account row with `SELECT … FOR UPDATE` before reading the balance, inside one
transaction. The second request waits and then sees the updated balance. A `CHECK (balance >= 0)`
constraint is the last line of defence. I have an integration test with 150 parallel transfers on
an account that can afford 100: exactly 100 succeed.

**2. How do you avoid deadlocks when transferring between two accounts?**
By acquiring locks in a consistent order — ascending account ID — independent of which is source
or destination. A cycle of waiting transactions then cannot form. I test it with 50 transfers in
each direction at once.

**3. Pessimistic vs optimistic locking — when each?**
Pessimistic when conflicts are likely and the critical section is short: money movement.
Optimistic when conflicts are rare or a human is in the loop: I use `@Version` with an `If-Match`
header for admin changes and return 409 on a stale version.

**4. What is idempotency and how did you implement it?**
Repeating a request has the same effect as sending it once. Every transfer carries a reference
with a unique constraint. I check for it before and after taking the locks and return the
original result on a repeat; if two requests still race to the insert, I catch the unique
violation outside the transaction and return the winner's result.

**5. Explain `REQUIRES_NEW` with a real example.**
My audit service writes rejected transfer attempts in `REQUIRES_NEW`, so the row commits
independently and survives a rollback of the caller. Success rows use `MANDATORY` because they
must be atomic with the transfer. The cost is a second connection, so I call it after releasing row locks.

**6. What is the N+1 problem and how do you detect and fix it?**
One query loads N rows and then one more query per row for a lazy association. I fix it with an
entity graph or `join fetch`, or with a projection, and I detect it in a test that counts SQL
statements using Hibernate statistics: 3 versus 22 for a page of 20.

**7. What is double-entry bookkeeping and why use it in software?**
Every movement is recorded as equal debit and credit entries, so each journal sums to zero.
Balances become derivable and verifiable, history is immutable, and errors are detectable by
reconciliation instead of silent.

**8. What isolation level do you use, and does it prevent lost updates?**
Oracle's default, READ COMMITTED. It prevents dirty reads but not lost updates; I prevent those
explicitly with row locks for transfers and version checks elsewhere.

**9. Why return 404 instead of 403 for another user's account?**
A 403 tells the caller the account exists. Returning the same 404 for "not yours" and "does not
exist" prevents enumeration of valid account IDs.

**10. What does Hibernate's dirty checking do, and what is the first-level cache?**
Within a transaction Hibernate tracks managed entities and writes changed ones at flush without an
explicit save. The first-level cache guarantees one object per row per session — which also means
a re-query can return a stale managed instance, so I load entities through the locking query.

## 14. Try it yourself

1. `.\scripts\build-images.ps1`, `.\scripts\up.ps1 infra platform apps`, `.\scripts\verify-apps.ps1`.
2. Run `http/accounts.http` top to bottom (environment `gateway`).
3. In `LedgerPostingService.post`, lock `sourceId` first and `destinationId` second, then run
   `LedgerIT` — watch `transfersInBothDirections_doNotDeadlock` (ORA-00060 or timeout). Revert.
4. Replace `accounts.lockById(...)` with `accounts.findById(...)` and run `LedgerIT` — see which
   tests fail and by how much the balances are off. Revert.
5. Remove `@EntityGraph` from `findStatement` and run the N+1 test.
6. Connect as `ACCOUNT` and run the three invariant queries from `LedgerIT`.
7. Try `UPDATE ACCOUNTS SET BALANCE = -1 WHERE …` on a customer account.

## 15. Study before Phase 6

Phase 6 is payment-service: orchestration across services.
- OpenFeign declarative clients; error decoders.
- Resilience4j: retry (and why only on idempotent calls), circuit breaker, time limiter, bulkhead.
- The "unknown outcome" problem after a timeout.
- State machines; the Strategy pattern.
- Idempotency keys at the API edge (different from the ledger reference).
- `@RefreshScope` / refreshing `@ConfigurationProperties`.
