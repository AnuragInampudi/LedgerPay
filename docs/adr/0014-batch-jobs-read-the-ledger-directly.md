# ADR-0014: Batch jobs read the ledger tables directly, with JDBC, and stay restartable

- Status: Accepted
- Date: 2026-11-30
- Phase: 8

## Context

Reconciliation and statements need every account and every ledger entry. The ledger belongs to
account-service (schema `ACCOUNT`). The usual rule is that a service is reached only through its
API. Jobs must also survive a failure halfway without starting over or producing duplicates.

## Decision

- **batch-service reads `ACCOUNT.ACCOUNTS`, `JOURNAL_ENTRIES` and `LEDGER_ENTRIES` directly.**
  The `BATCH` database user has `SELECT` on exactly these tables (granted by an account-service
  migration) and nothing more. The schema name is configuration (`ledgerpay.batch.ledger-schema`).
- **Plain `JdbcTemplate`, no JPA** in this service.
- **Spring Batch with a JDBC JobRepository** (`spring-boot-starter-batch-jdbc`), tables created by
  Flyway. Jobs are started through `JobOperator` on an asynchronous executor.
- **Reconciliation compares per account in one SQL statement** and takes movements after the
  cut-off off the stored balance (the spec compares the current balance with the ledger up to the
  business date, which would report every account that moved after midnight).
- **Every step is safe to repeat**: discrepancies are written in the chunk transaction; files
  are rewritten completely; statements are upserted with `MERGE` on `(ACCOUNT_ID, PERIOD)`; the
  `StatementGenerated` event is stored in the outbox only when the statement is new.
- **Statement files are named after the account's public ID**, not the masked account number
  the spec suggests: two accounts can share their last four digits, and `*` is not allowed in
  Windows file names.
- **All job parameters are identifying.** An optional extra parameter (`runTag`) lets an
  administrator run a job again for the same date or month.

## Consequences

- batch-service is coupled to the table layout of account-service. A column rename there breaks
  the jobs; the batch integration tests keep their own copy of those tables and would not notice.
  The end-to-end check (`scripts/verify-apps`, Phase 9 e2e) is what catches it.
- Reconciliation is consistent per account, not across accounts: it is not one global snapshot.
  That is enough for "does each balance match its entries".
- CSV files live on the container's file system and disappear with it. The database rows are the
  record; the files are a convenience.
- Scheduled jobs on several instances are safe (one job instance, one winner) but every instance
  tries. No leader election.
- Range partitioning assumes evenly spread IDs.

## Alternatives considered

- **Read through account-service's REST API**: clean boundaries, but one HTTP call per account
  and no consistent read.
- **account-service publishes ledger events and batch keeps its own copy**: decoupled, but a
  second copy of the ledger to keep correct — the very thing reconciliation should verify.
- **Run the jobs inside account-service**: no cross-schema access, but mixes request handling and
  long-running batch work in one deployable.
- **JPA entities for the ledger in batch-service**: a duplicated model and a persistence context
  that grows with every row read.
