# perf — small measurements

Three simple tools that produce the numbers in [docs/INTERVIEW_NOTES.md](../docs/INTERVIEW_NOTES.md).
They measure one laptop that runs everything; use them to compare before and after a change.

All of them need the Docker Compose stack to be up (`scripts/up.ps1 infra platform apps`, or
`scripts/e2e.ps1` which also checks it), except the batch measurement, which starts its own database.

## 1. Payment throughput and latency

One Java file, no libraries, run with the JDK's source launcher:

```powershell
java perf\PaymentLoad.java                              # 50 users, 30 s, http://localhost:8080
java perf\PaymentLoad.java http://localhost:8080 20 60  # 20 users, 60 s
```

It registers the users, gives each 1000.00, warms up for 5 s, then every user pays 1.00 again and
again. It prints throughput and p50 / p95 / p99 latency, and at the end checks every user's two
balances: any lost or invented cent is reported as an anomaly and the program exits with 1.

## 2. Recovery of a payment in PENDING_VERIFICATION

```bash
bash perf/recovery.sh        # Git Bash; there is no PowerShell version of this one
```

Freezes account-service (`docker pause`) at the moment a payment is in flight, waits, unfreezes it
and measures how long the payment needs to become `COMPLETED`. Hitting the right millisecond takes
a few attempts; the script retries by itself and always unfreezes the service when it ends.

## 3. Batch jobs on 100,000 ledger entries

```powershell
.\mvnw.cmd -B -ntp -pl batch-service -am verify -Pit "-Djacoco.skip=true" "-Dtest=None" "-Dsurefire.failIfNoSpecifiedTests=false" "-Dit.test=BatchThroughputPerf"
```

`BatchThroughputPerf` (in `batch-service/src/test`) seeds 2,001 accounts and 100,000 ledger entries
into a Testcontainers Oracle, runs the reconciliation job and the statement job and prints their
times. Its name ends in neither `Test` nor `IT`, so the normal build never runs it.
