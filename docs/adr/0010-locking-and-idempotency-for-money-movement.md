# ADR-0010: Pessimistic row locks in ID order for money, optimistic locking elsewhere, idempotent references

- **Status:** Accepted
- **Date:** 2026-11-30
- **Phase:** 5 (spec §3.3 decisions 3 and 4)

## Context

Three things go wrong when money is moved concurrently or over an unreliable network:

- **Lost update / overdraft:** two transfers read the same balance and both spend it.
- **Deadlock:** A→B and B→A lock the two accounts in opposite order and wait for each other forever.
- **Double booking:** the caller did not get an answer (timeout), sends the request again, and the
  money moves twice.

## Decision

1. **Pessimistic locking for money movement.** `LedgerPostingService` locks both account rows
   with `SELECT … FOR UPDATE` (`@Lock(PESSIMISTIC_WRITE)`) before reading balances.
2. **Locks are always taken in ascending account ID order**, whichever account is the source.
3. **Only IDs are read before locking.** The entity is loaded by the locking query itself, so
   Hibernate's first-level cache never holds a stale copy from before the lock.
4. **Idempotency on `reference`.** If a journal with the reference exists, the original result is
   returned (`Posted.replayed = true`) and nothing is booked. The check runs twice: before
   locking, and again after the locks are held.
5. **The unique constraint is the last line of defence.** If a duplicate still reaches the
   `INSERT`, the transaction fails; `TransferService` (outside the transaction) catches the
   violation, reads the winner's journal and returns it.
6. **A reference reused with a different amount is a 409**, not a replay.
7. **Optimistic locking for everything else.** Account status changes carry the version the
   administrator saw in `If-Match`; a stale version answers 409. `@Version` repeats the check in the `UPDATE`.
8. **Rejection audit rows are written in `REQUIRES_NEW`, after the locks are released.**

## Why pessimistic here and optimistic there

| | Transfer | Status change |
|---|---|---|
| Conflict likelihood | high (a busy account) | low |
| Cost of a conflict | a retry storm; every loser redoes the work | one admin reloads the page |
| Time the "lock" would be held | milliseconds | as long as a human thinks |
| Choice | wait in a queue: pessimistic | detect at write time: optimistic |

## Alternatives considered

| Option | Why not |
|---|---|
| Optimistic locking for transfers (`@Version` + retry) | Works when contention is low. With 100 parallel transfers on one account, 99 fail and retry in each round. |
| `SERIALIZABLE` isolation | Oracle would raise ORA-08177 for conflicting transactions and the application would retry — optimistic locking with coarser granularity. |
| One atomic SQL statement (`UPDATE … SET BALANCE = BALANCE - ? WHERE BALANCE >= ?`) | Elegant for a single balance; it does not cover "check status, currency and ownership, then write ledger entries with `balance_after`" consistently. |
| A separate idempotency-key table in account-service | The unique journal reference already gives the guarantee where it matters, with no second table to keep in step. |
| Lock ordering by account number or UUID | Any total order works. The numeric primary key is what the lock query uses anyway. |

## Consequences

- **Good:** verified on Oracle (`LedgerIT`): 100 parallel transfers drain an account to exactly
  zero; 150 parallel transfers on 1000.00 give exactly 100 successes and 50 refusals; 50+50
  transfers in opposite directions finish without deadlock; one reference sent 20 times at once
  creates one journal.
- **Bad:** transfers touching the same account run one after another; a very hot account is a bottleneck.
- **Bad:** a waiting transaction holds a database connection. The connection pool must be at least
  as large as the expected number of concurrent waiters.
- **Bad:** `REQUIRES_NEW` needs a second connection. Calling it while holding row locks could
  exhaust the pool (the lock holder waits for a connection held by the waiters), hence rule 8.
- **Known gap:** "at most 5 accounts per customer" is checked with a count and is not protected
  against two simultaneous opens; a customer could end up with six. Low impact, documented.
