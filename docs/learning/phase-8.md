# Phase 8 — batch-service: Spring Batch

## What was built

`batch-service` (port 8085, schema `BATCH`) does the work that touches **every** account at once.
The other services answer one request at a time; this one runs jobs.

| Job | What it does | When |
|---|---|---|
| `dailyReconciliationJob` | checks every account balance against the ledger, and every journal for balance | 01:30 UTC, for the day before |
| `monthlyStatementJob` | writes a statement per customer account (row + CSV file + `StatementGenerated` event) | 1st of the month 02:00 UTC |

Both can also be started, inspected and restarted by an administrator:

```
POST /api/v1/admin/jobs/{jobName}/runs                       {"params":{"businessDate":"2026-11-30"}}  -> 202 {executionId}
GET  /api/v1/admin/jobs/{jobName}/runs/{executionId}         -> status + counters of every step
POST /api/v1/admin/jobs/{jobName}/runs/{executionId}/restart -> 202 {executionId}
GET  /api/v1/admin/recon/runs?date=2026-11-30                -> runs with their discrepancies
```

| Package | Class | Job |
|---|---|---|
| `domain` | `StatementCalculator`, `BalanceCheck`, `IdRange`, `StatementPeriod`, `JobParameterRules` | pure calculations, unit tested without Spring |
| `repository` | `LedgerDao` | read-only SQL on account-service's ledger tables |
| `repository` | `ReconDao`, `StatementDao` | this service's own tables |
| `job` | `ReconciliationJobConfig`, `StatementJobConfig` | the jobs: steps, readers, processors, writers |
| `job` | `StatementItemWriter`, `JobScheduler`, two listeners | |
| `messaging` | `StatementOutboxPublisher` | outbox → ActiveMQ |
| `service` | `JobRunService`, `ReconQueryService`, `ReportFiles` | admin operations, CSV files |
| `api` | `JobController` | the four endpoints |

There is **no JPA** in this service. Batch code reads many rows and maps them to small records;
`JdbcTemplate` with explicit SQL is simpler and faster for that than entities.

## The vocabulary of Spring Batch

```
Job  ──has──>  Step  ──is either──>  Tasklet            "do this one thing"
                                     Chunk-oriented      read -> process -> write, N items per transaction

JobInstance  = Job + identifying parameters        "reconciliation for 2026-11-30"   (can succeed once)
JobExecution = one attempt to run a JobInstance    (a failed instance gets more: the restarts)
StepExecution = one attempt to run a step          (read / write / filter / skip / commit counters)
JobRepository = the BATCH_* tables where all of this is stored
```

### Chunk vs tasklet

A **tasklet** is a single piece of work in one transaction: "insert the run row", "write the
report". A **chunk step** is for many items:

```
repeat until the reader returns null:
    begin transaction
        read item, read item, ... (chunk size, here 500)
        process each item         (returning null = filter the item out)
        write all of them at once
        save the reader's position in the JobRepository
    commit
```

Why chunks? One transaction for a million accounts would hold locks and undo space for the whole
run, and a failure at account 999,999 would roll back everything. One transaction per account
would be a million commits. Chunks are the middle: bounded transactions, few commits — and after
a failure only the open chunk is lost.

### Reader, processor, writer (reconciliation)

- **Reader** `JdbcPagingItemReader<Long>`: account IDs, page by page, sorted by ID. Paging means
  a fresh query per page (`... WHERE ID > last ...`), no cursor open for hours, and a position
  that can be saved and resumed.
- **Processor**: for one account ID, read the stored balance and the ledger sums **in one SQL
  statement** and compare (`BalanceCheck`). Returns `null` for a healthy account, so only
  mismatches reach the writer (visible as `filterCount` in the step counters).
- **Writer** `JdbcBatchItemWriter<Discrepancy>`: inserts the chunk's mismatches as one JDBC batch.

Why one SQL statement? Payments keep running while the job runs. Oracle answers a single
statement from a single point in time (read consistency), so the balance and the ledger sum it
returns always belong together. Two separate queries could see a payment between them and
report a false mismatch.

### What reconciliation actually compares

`ACCOUNTS.BALANCE` is a *cached* number that account-service updates with every entry. The
ledger entries are the truth. The job checks, per account:

```
stored balance - movements after the cut-off   ==   sum of ledger entries up to the cut-off
```

(credits count plus, debits minus; the cut-off is 00:00 UTC after the business date). And per
journal: credits − debits must be 0, or money was created or destroyed.

The integration test corrupts one balance by 5.00 and expects exactly one mismatch with
difference 5.00. Against the real Docker stack the job reported
`33 accounts checked, no discrepancies` — the ledger the earlier phases built really balances.

### Step scope and late binding

Job parameters do not exist when the application starts. A `@StepScope` bean is created when its
step starts, so it can receive them:

```java
@Bean @StepScope
ItemProcessor<Long, Discrepancy> balanceProcessor(@Value("#{jobParameters['businessDate']}") String businessDate)
```

`#{jobExecutionContext['reconRunId']}` and `#{stepExecutionContext['minId']}` work the same way.

### ExecutionContext

A small persistent map. The job-level one carries the ID of the `RECON_RUNS` row from step 1 to
the later steps — and, because it is stored in the database, to a restarted execution too. The
step-level one holds the reader's position and, for partitions, the ID range.

### Restartability

The `JobRepository` knows which steps of a job instance completed. A restart is a **new
execution of the same instance**: completed steps are skipped, a failed chunk step continues
after its last committed chunk.

`ReconciliationJobIT.failedRun_isRestartedWhereItStopped` shows it: the last step is made to
fail (a directory sits where the report file should be written) → job `FAILED`, run row `FAILED`.
The test removes the obstacle and calls `jobOperator.restart(...)` → the new execution contains
**only** `finishRun`, the accounts are not read again, there is still one run row and one
discrepancy, and the run ends `COMPLETED`.

What makes this safe is that every step is idempotent or transactional: discrepancies are
committed in the same transaction as the reader position; the report file is rewritten completely.

A job instance that `COMPLETED` cannot be started again (HTTP 409 `JOB_ALREADY_COMPLETED`). To
run "the same" job again on purpose, add another identifying parameter, e.g. `"runTag":"2"`.

### Fault tolerance: retry and skip

```java
.faultTolerant()
.retry(TransientDataAccessException.class).retryLimit(3)      // a hiccup: try the item again
.skip(DataAccessResourceFailureException.class).skipLimit(10) // still failing: leave it out, count it
```

Retry is for errors that go away (a deadlock, a timeout). Skip is for bad items that should not
stop the other 999,999. The limit matters: 11 skips mean something is really wrong, so the job fails.

### Partitioning (statement job)

Partitioning splits the **data**, not the code:

```
statementPartitions (manager)
   AccountRangePartitioner: account IDs 1..1000, gridSize 4  ->  1-250, 251-500, 501-750, 751-1000
   ├─ statementWorker:partition0   reads accounts   1..250
   ├─ statementWorker:partition1   reads accounts 251..500      each on its own thread,
   ├─ statementWorker:partition2   reads accounts 501..750      with its own StepExecution
   └─ statementWorker:partition3   reads accounts 751..1000
```

Each worker is the same chunk step with a step-scoped reader that gets its range from the step
execution context. The threads are **virtual threads** (`SimpleAsyncTaskExecutor` with
`setVirtualThreads(true)`): the work is nearly all waiting for the database, and a waiting
virtual thread costs almost nothing.

Splitting by ID *range* assumes IDs are spread evenly. If most accounts sat in one range, that
partition would do most of the work — a known weakness of range partitioning.

### The statement itself: streams

`StatementCalculator` is pure Java. Opening balance = the first entry's `balanceAfter` minus its
signed amount; closing = the last entry's `balanceAfter`; totals:

```java
Map<Direction, BigDecimal> totals = lines.stream().collect(Collectors.groupingBy(
        LedgerLine::direction,
        Collectors.reducing(BigDecimal.ZERO, LedgerLine::amount, BigDecimal::add)));
```

`groupingBy` makes one group per direction; `reducing` folds each group into one sum, starting
at zero. A unit test also checks the bookkeeping identity: opening + credits − debits = closing.

### Idempotent statement job

`STATEMENTS` has `UNIQUE (ACCOUNT_ID, PERIOD)` and is written with Oracle `MERGE` (an "upsert":
update the row if it exists, insert it otherwise). The `StatementGenerated` event is stored in
the outbox **only the first time**. Running October twice gives the same 3 rows and no second
e-mail (`StatementJobIT.rerunOfTheSamePeriod_changesNothing`).

### Launching: JobOperator, asynchronously

Spring Batch 6 deprecates `JobLauncher`; `JobOperator` starts, restarts and stops jobs. By
default it runs the job on the calling thread — an HTTP request would hang for the whole job.
`BatchConfig` gives Spring Boot an executor annotated `@BatchTaskExecutor`; the operator then
returns as soon as the execution row exists, and the API can answer **202 Accepted** with the
execution ID.

Two Boot 4 details:
- `spring-boot-starter-batch-jdbc` — the plain `spring-boot-starter-batch` gives an in-memory
  repository that forgets everything (no restart).
- `spring.batch.job.enabled=false` — otherwise every job would run at start-up.
  `spring.batch.jdbc.initialize-schema=never` — Flyway creates the `BATCH_*` tables (V1).

## How it was tested

- `BatchDomainTest` + `BatchServiceTest`: 42 unit tests, no Spring. `domain`+`service` line coverage 98.8 %.
- `ReconciliationJobIT` (5): clean ledger → 0; corrupted balance → exactly 1; entries after the
  cut-off → no false alarm; unbalanced journal → 1; failed run restarted.
- `StatementJobIT` (5): three accounts with known entries → correct numbers and files; the step is
  partitioned; 3 events on `statement.events`; rerun is idempotent; an empty month completes.
- `JobAdminApiIT` (4): start → 202 → status → result; 401/403; 404/409/422 ProblemDetails.
- Docker: `scripts/verify-apps` starts both jobs through the gateway and finds the statement mail in Mailpit.

The ITs create a copy of the three ledger tables in the test schema (`src/test/resources/db/testdata`),
because the test database has one user; in Docker the `BATCH` user reads `ACCOUNT.*` through a
`SELECT` grant.

## Try it yourself

```powershell
.\scripts\up.ps1
.\scripts\verify-apps.ps1
```

Then use `http/batch.http`. To see the files: `docker exec ledgerpay-batch-service ls -R /tmp/batch-output`.
To see the JobRepository: connect to Oracle as `BATCH` and
`SELECT * FROM BATCH_JOB_EXECUTION ORDER BY JOB_EXECUTION_ID DESC`, then `BATCH_STEP_EXECUTION`.

## Interview questions

1. **Chunk-oriented step vs tasklet?**
   Tasklet: one unit of work, one transaction. Chunk: read–process–write N items per transaction, restartable in the middle.
2. **What is the chunk size, and how do you choose it?**
   Items per transaction. Bigger = fewer commits but more to redo after a failure and longer locks. Start around 100–1000 and measure.
3. **JobInstance vs JobExecution?**
   Instance = job + identifying parameters; execution = one attempt. A failed instance has several executions; a completed one cannot run again.
4. **How does a restart know where to continue?**
   The JobRepository stores step status and each reader's position (ExecutionContext) in the same transaction as the chunk's writes.
5. **What does the JobRepository store?**
   Instances, executions, parameters, step executions with their counters, and execution contexts — in the `BATCH_*` tables.
6. **Retry vs skip?**
   Retry: the error may go away, try the same item again. Skip: the item is bad, leave it out and go on — up to a limit.
7. **What is partitioning, and how is it different from a multi-threaded step?**
   Partitioning splits the data into ranges, each with its own step execution, reader and restart state. A multi-threaded step shares one reader between threads, which must then be thread-safe and loses reliable restart.
8. **Why is `@StepScope` needed?**
   Job parameters and execution-context values exist only at run time. A step-scoped bean is created when the step starts, so they can be injected.
9. **How do you make a batch job idempotent?**
   Unique business key + upsert (`MERGE`), write files completely, emit events only on first creation, commit state together with the data.
10. **Why read another service's tables directly? Is that not against microservice rules?**
    It is a deliberate, documented exception: reconciling through REST would be one call per account. The batch user has SELECT only, on three tables. The price is coupling to that schema.
11. **Why can reconciliation run while payments are being made?**
    Each account is checked with one SQL statement, which Oracle answers consistently for one moment; and movements after the cut-off are subtracted before comparing.
12. **How do you stop two instances from running the same scheduled job?**
    Both ask for the same job instance (same parameters); the JobRepository's unique constraint lets one run it and refuses the other.
