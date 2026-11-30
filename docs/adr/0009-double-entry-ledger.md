# ADR-0009: Balances are backed by an append-only double-entry ledger

- **Status:** Accepted
- **Date:** 2026-11-30
- **Phase:** 5 (spec §3.3 decision 2)

## Context

The simplest way to store money is a `BALANCE` column that is updated in place. After a bug, a
crash or a manual fix, such a column cannot answer "why is the balance 740.00?" — and nothing can
prove that it is right.

## Decision

1. Every movement of money is a **journal entry** (`JOURNAL_ENTRIES`) with at least two **ledger
   entries** (`LEDGER_ENTRIES`): a `DEBIT` on one account and a `CREDIT` of the same amount on another.
2. **Invariant:** for every journal, credits minus debits is zero. `JournalEntry.post` enforces it
   in code; the nightly reconciliation job (Phase 8) verifies it in the database.
3. Ledger entries are **append-only**: every column is `updatable = false`, there are no setters
   and nothing deletes rows. A correction is a new journal of type `REVERSAL`.
4. `ACCOUNTS.BALANCE` is a **cached total**. It changes only inside `JournalEntry.post`, in the
   same transaction as the entries, and must equal the sum of the account's entries.
5. Each ledger entry stores `BALANCE_AFTER`, so a statement needs no recalculation.
6. `JOURNAL_ENTRIES.REFERENCE` is **unique**: the caller's ID for the event (payment ID, deposit
   key). It makes posting idempotent at the lowest level.
7. Money entering the system (sandbox deposits) is debited from a `SYSTEM_FUNDING` account per
   currency, which may go negative. The sum of **all** balances is therefore always zero.
8. A `CHECK` constraint keeps customer balances at or above zero, whatever the application does.

## Alternatives considered

| Option | Why not |
|---|---|
| Balance column only | No history, no way to detect or explain a wrong balance. |
| Ledger only, balance computed by `SUM` on each read | Always correct by construction, but every balance read and every "enough money?" check scans the account's history. |
| Event sourcing with a separate event store | Similar guarantees with far more machinery (projections, snapshots) than this project needs. |
| Deposits that simply add to a balance | Money would appear from nowhere and the "all balances sum to zero" check would be lost. |

## Consequences

- **Good:** every balance can be explained and re-derived; corruption is detectable
  (`SUM(balances) = 0`, balance = ledger sum, journal sums = 0 — all three are tested in `LedgerIT`).
- **Good:** an auditor reads history that was never rewritten.
- **Bad:** two inserts and two updates per transfer instead of two updates.
- **Bad:** the cached balance and the ledger can disagree if someone edits the database by hand —
  which is exactly what the reconciliation job exists to catch.
- **Bad:** the ledger grows without bound; archiving and partitioning by date are future work.
- **Deviation from the spec's column types:** `ACCOUNT_NUMBER` and `CURRENCY` are `VARCHAR2`,
  not `CHAR`, because `CHAR` pads with spaces and fails Hibernate's schema validation for `String`.
