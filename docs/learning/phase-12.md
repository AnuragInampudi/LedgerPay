# Phase 12 — Measuring, documenting, presenting

## What was built

- `perf/PaymentLoad.java`, `perf/recovery.sh`, `BatchThroughputPerf` — three small measurement tools
- `docs/INTERVIEW_NOTES.md` — pitch, walkthrough, hardest problems, numbers, resume entry
- the final `README.md` (quick start, demo script, documentation map) and the tag `v1.0.0`

## How to measure honestly (the part worth learning)

### Throughput and latency are two different questions

- **Throughput**: how many requests per second the system completes.
- **Latency**: how long one request takes.

They are linked: with 50 users who each wait for their answer before sending the next request
(a *closed loop*), throughput ≈ users / average latency. 50 / 0.2 s ≈ 250 per second — which is
what was measured (239.5/s at 189 ms median).

### Why percentiles and not the average

| | |
|---|---|
| p50 (median) | half of the requests were faster than this: 189 ms |
| p95 | 95 % were faster; 1 in 20 was slower: 334 ms |
| p99 | 1 in 100 was slower: 414 ms |
| max | the worst one: 518 ms |

An average hides the slow requests, and the slow ones are what users complain about. A customer
who makes 20 requests will meet the p95 once. So service levels are written as "p95 under X ms".

`PaymentLoad` collects every single latency, sorts them, and takes the value at position
`ceil(0.95 × n)` ("nearest rank"). No library, so you can explain it.

### Warm-up

A JVM starts by interpreting bytecode and compiles hot methods to machine code after a few
thousand calls (the JIT compiler). Connection pools fill up, caches warm. The first seconds are
therefore slower and are not what the system does all day. `PaymentLoad` runs 5 seconds of
payments before it starts measuring.

### Check correctness under load, not only speed

A fast system that loses money is worthless. After the load, the script reads both accounts of
every user: A + B must still be 1000.00, A must not be negative, and B must hold exactly 1.00
per payment that was answered `COMPLETED`. 7,224 payments, 0 anomalies. **Always assert an
invariant in a load test**; concurrency bugs only show under load.

### State what the number is

Every number in `INTERVIEW_NOTES.md` comes with: the hardware, the tool, the duration, how many
runs. "240 payments per second" alone means nothing; "240/s at 50 users, p95 334 ms, one
30-second run on a laptop that also ran Oracle" is a claim someone can check. If an interviewer
asks "is that good?", the honest answer is: "It is a laptop number. What it shows is that
correctness holds under concurrency, and where the time goes."

### Where does the time go? (a good follow-up to be ready for)

One payment costs roughly: token check, idempotency insert, ownership lookup (HTTP), limit sum
(SQL), insert payment + commit, service token (cached), transfer (HTTP → two row locks, journal,
two entries, two balance updates, commit), update payment + outbox insert + commit. Three
commits in payment-service and one in account-service — and a commit means waiting for the
database to write its log to disk. That, not Java code, is the cost. To go faster you would
measure first (a profiler, database wait events), not guess.

### Producing a failure on purpose

`perf/recovery.sh` needs a payment whose outcome is unknown. `docker pause` freezes a container
without closing its connections — exactly what a hung service looks like from outside (a stopped
container would refuse the connection at once, which is a *known* failure, not an unknown one).
Knowing which fault produces which symptom is half of testing resilience:

| Fault | What the caller sees | Outcome known? |
|---|---|---|
| container stopped | connection refused, immediately | yes: nothing happened |
| container paused / network black hole | read timeout after 2 s | **no** |
| service answers 5xx | an error response | usually yes |
| service answers after the timeout | the caller has already given up | **no** |

## How to present the project

1. **Start with the problem, not the technology**: "payments must stay correct when things
   fail", then the three failure stories. The technology list is on the resume already.
2. **Show, then tell**: run the demo script from the README; it takes about 10 minutes.
3. **Say what is missing before you are asked** (INTERVIEW_NOTES section 8). It shows judgement.
4. **Never claim more than was measured or tested.** `PROGRESS.md` lists, per phase, what was
   not exercised. Know that list.

## A study plan for the repository

| Day | Read | Then do |
|---|---|---|
| 1 | `docs/learning/phase-1.md`, `Money`, `Luhn` | run their tests, break one, watch it fail |
| 2 | phase 3: `SecurityConfig`, `JwtTokenService` | decode a token; call `/me` without one |
| 3 | phase 5: `TransferService`, `LedgerIT` | remove the lock ordering, run the deadlock test |
| 4 | phase 6: `PaymentService`, `PaymentFlowIT` | stop account-service and pay |
| 5 | phase 7: `NotificationHandler`, `NotificationFlowIT` | stop Mailpit, find the message in the DLQ |
| 6 | phase 8: `ReconciliationJobConfig` | corrupt a balance in SQL, run the job |
| 7 | phases 9–11: `Jenkinsfile`, the Helm chart | `kubectl delete pod`, watch it come back |
| 8 | `docs/INTERVIEW_NOTES.md` | give the two-minute pitch aloud, without notes |

## Interview questions

1. **How did you measure performance?**
   A closed-loop load test: 50 concurrent users through the gateway for 30 s after a warm-up, recording every latency and reporting throughput and percentiles, plus a balance check at the end.
2. **Why p95 instead of the average?**
   The average hides the slow tail. p95 says what 1 request in 20 experiences, which is what users notice.
3. **What limits the throughput of a payment?**
   Database commits and the round trips between services, not CPU in the JVM. Each payment is four commits and three HTTP hops.
4. **What is the difference between a load test and a concurrency test?**
   A load test asks "how fast, and does it stay correct". A concurrency test aims many threads at ONE resource to provoke a race (150 transfers from one account).
5. **How did you create a "timeout" failure for a test?**
   In integration tests with WireMock (a delayed response); on the running stack with `docker pause`, which freezes the service without closing connections.
6. **What would you measure next?**
   Where the time goes inside a payment (traces), behaviour over hours instead of seconds, and one hot account under load.
7. **What does your coverage number mean?**
   93 % of lines executed by unit and integration tests together. It says which code ran in a test, not that the assertions are good; the gate (80 % on domain and service) is a floor, not a goal.
