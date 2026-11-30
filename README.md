# LedgerPay

A digital wallet and payments platform built with **Java 21, Spring Boot 4 and Spring Cloud 2025.1 (Oakwood)**:
eight services, a double-entry ledger on Oracle, JMS events over ActiveMQ, and Spring Batch reconciliation.

> **Status: v1.0.0 — all 12 build phases are done.** 665 automated tests
> (93 % line coverage), an end-to-end scenario, a Jenkins pipeline and a Helm deployment to a local
> Kubernetes cluster. What was built in each phase, every deviation from the spec and everything that
> is known to be untested is listed in [PROGRESS.md](PROGRESS.md).

What makes it more than CRUD:

- **A double-entry ledger** with ordered pessimistic locking: 150 parallel transfers never overdraw an account or deadlock.
- **Idempotency** at the API (`Idempotency-Key`) and at the ledger (unique reference): a retry never pays twice.
- **"Unknown outcome" handling**: a timeout is not a failure; a payment becomes `PENDING_VERIFICATION` and a job finds out what happened.
- **Transactional outbox** to ActiveMQ with an idempotent consumer, redelivery and dead-letter queues.
- **Spring Batch**: nightly reconciliation of the whole ledger, partitioned monthly statements, restartable.
- **RS256 JWTs** verified through JWKS, service-to-service tokens, Resilience4j around every remote call.

## Quick start: the demo in 5 steps

You need JDK 21, Docker Desktop (16 GB assigned is comfortable, 10 GB is the minimum) and Git. On Windows use
PowerShell; every script also exists as `.sh` for Git Bash, Linux and macOS.

```powershell
git clone https://github.com/anurag-gr/ledgerpay.git ; cd ledgerpay
Copy-Item infra\.env.example infra\.env      # 1. local secrets file (gitignored) - change the placeholder passwords
.\infra\keys\generate-dev-keys.ps1           # 2. RSA key pair for signing JWTs (gitignored)
.\scripts\build-images.ps1                   # 3. build the jars and the 8 container images
.\scripts\e2e.ps1                            # 4. start everything, run the end-to-end scenario, trace one request
```

Step 4 ends with `End-to-end test passed.` The first start takes a few minutes (Oracle creates its database).
Then, step 5, look around:

| Open | To see |
|---|---|
| http://localhost:8080/swagger-ui.html | every API of every service, through the gateway |
| http://localhost:8025 | Mailpit: the welcome and payment e-mails the scenario caused |
| http://localhost:8761 | Eureka: the registered services |
| http://localhost:8161 | ActiveMQ console: the queues and dead-letter queues (login from `infra/.env`) |

### Demo script (about 10 minutes, for showing the project to someone)

Use the request files in [http/](http/) (IntelliJ IDEA, or VS Code with the REST Client extension), environment `gateway`:

1. **[http/auth.http](http/auth.http)** — register, log in, call `/me`. Show the JWT at jwt.io: RS256, roles, 15-minute life. Show the lockout after 5 wrong passwords.
2. **[http/accounts.http](http/accounts.http)** — open two accounts, deposit 1000.00. Send the same deposit again: `200` with `Idempotent-Replayed: true`, balance unchanged.
3. **[http/payments.http](http/payments.http)** — pay 250.00. Send it again: same payment back, no second transfer. Show the transactions of the account: one DEBIT, one CREDIT elsewhere — the double entry.
4. **Mailpit** — the payment mail is there; nobody waited for it. Show `OUTBOX_EVENTS` or the ActiveMQ console.
5. **Break something** — `docker stop ledgerpay-account-service`, then pay a few times: `503 SERVICE_UNAVAILABLE` instead of a hanging request. `/actuator/circuitbreakers` on payment-service (administrator token) shows the breaker, which opens once enough calls have failed. `docker start ledgerpay-account-service`: payments work again.
6. **[http/batch.http](http/batch.http)** — as administrator start the reconciliation job, read its result: every balance matches the ledger.
7. **One request through the logs** — `.\scripts\e2e.ps1` prints a correlation ID and finds it in four services ([docs/learning/phase-9.md](docs/learning/phase-9.md)).

Stop everything with `.\scripts\down.ps1` (data is kept; `.\scripts\reset-db.ps1` deletes it).

## Documentation map

| Read | For |
|---|---|
| [docs/INTERVIEW_NOTES.md](docs/INTERVIEW_NOTES.md) | the two-minute pitch, the hardest problems, **measured numbers**, resume entry |
| [docs/learning/](docs/learning/) | one study guide per phase (0–12) with interview questions |
| [docs/adr/](docs/adr/) | 16 architecture decision records: what was decided, why, and what it costs |
| [docs/diagrams/payment-flow.md](docs/diagrams/payment-flow.md) | sequence and state diagrams of a payment |
| [PROGRESS.md](PROGRESS.md) | Definition of Done per phase with evidence, deviations, known limitations |
| [perf/](perf/) | the load script and the other measurement tools |

## Measured on one laptop

| | |
|---|---|
| Payments, 50 concurrent users | 240 payments/s, p95 334 ms, 0 balance anomalies in 7,224 payments |
| Reconciliation | 100,000 ledger entries (2,001 accounts) checked in 1.4 s |
| Recovery of a payment after a downstream outage | 35–48 s (two runs) |
| Tests / coverage | 665 tests, 93.0 % lines |

Hardware, method and the full table: [docs/INTERVIEW_NOTES.md](docs/INTERVIEW_NOTES.md#5-numbers-i-measured).

## Architecture

```mermaid
flowchart TD
    client[Client] --> gw[api-gateway :8080]
    gw --> auth[auth-service :8081]
    gw --> account[account-service :8082]
    gw --> payment[payment-service :8083]
    gw --> notif[notification-service :8084]
    gw --> batch[batch-service :8085]
    payment -- Feign + Resilience4j --> account
    payment -- JMS --> mq[(ActiveMQ :61616)]
    batch -- JMS --> mq
    mq -- JMS --> notif
    notif -- SMTP --> mail[Mailpit :1025]
    auth & account & payment & notif & batch --> db[(Oracle :1521 / FREEPDB1)]
    cfg[config-server :8888] -. config .- gw
    eureka[discovery-server :8761] -. registry .- gw
```

| Module | Port | Responsibility |
|---|---|---|
| `config-server` | 8888 | Central configuration (Spring Cloud Config) |
| `discovery-server` | 8761 | Service registry (Eureka) |
| `api-gateway` | 8080 | Single entry point, JWT check, correlation IDs |
| `auth-service` | 8081 | Users, login, RS256 JWTs, JWKS |
| `account-service` | 8082 | Accounts and the double-entry ledger |
| `payment-service` | 8083 | Payments, idempotency, limits, outbox |
| `notification-service` | 8084 | JMS consumer, e-mails |
| `batch-service` | 8085 | Reconciliation and statement jobs |
| `platform-common` | — | Shared library (Money, errors, logging, security helpers) |
| `event-contracts` | — | Shared JMS event records |
| `e2e-tests` | — | End-to-end tests (`-Pe2e`) |

## Prerequisites

- **JDK 21** (Temurin) with `JAVA_HOME` pointing at it. Maven is *not* needed — use the wrapper.
- **Docker Desktop** with the WSL2 backend and at least 10 GB RAM assigned (16 GB for Jenkins or Kubernetes on top).
- **Git** (Git for Windows also provides Git Bash and `openssl`).

## Build

```powershell
.\mvnw.cmd -B verify          # compile + unit tests + JaCoCo gate
.\mvnw.cmd -B verify -Pit     # also integration tests (*IT, need Docker)
```

Git Bash / Linux / macOS: `./mvnw -B verify`. Shortcuts: `scripts/build.ps1`, `scripts/build.sh`.

## Run the infrastructure

1. Create your local secrets file (it is gitignored) and change the placeholder passwords:
   ```powershell
   Copy-Item infra\.env.example infra\.env
   ```
2. Start Oracle, ActiveMQ and Mailpit:
   ```powershell
   .\scripts\up.ps1
   ```
   This is the same as `docker compose -f infra/docker-compose.yml --profile infra up -d`.
3. Check everything is up (waits for Oracle, then checks the five schemas and both web UIs):
   ```powershell
   .\scripts\verify-infra.ps1
   ```

| What | Where |
|---|---|
| Oracle | `localhost:1521`, service `FREEPDB1`, users `AUTH` `ACCOUNT` `PAYMENT` `NOTIFY` `BATCH` |
| ActiveMQ console | http://localhost:8161 (login from `infra/.env`) |
| ActiveMQ JMS | `tcp://localhost:61616` |
| Mailpit UI | http://localhost:8025 |

Other scripts (each has a `.sh` and a `.ps1`): `down`, `logs [service]`, `reset-db` (deletes all database data).

## Run the platform services (Config Server + Eureka) in Docker

```powershell
.\scripts\build-images.ps1        # mvnw package, then docker compose build
```
```powershell
.\scripts\up.ps1 infra platform
```
```powershell
.\scripts\verify-platform.ps1
```

| What | Where |
|---|---|
| Config Server | http://localhost:8888, e.g. `/payment-service/docker` (HTTP Basic login from `infra/.env`) |
| Eureka dashboard | http://localhost:8761 |

Configuration files live in [config-repo/](config-repo/). They are mounted into the Config Server,
so an edit is served on the next request without a restart.

## Run the business services in Docker

auth-service needs the JWT key pair, so generate it once (see "Dev JWT keys" below), then:

```powershell
.\scripts\build-images.ps1
```
```powershell
.\scripts\up.ps1 infra platform apps
```
```powershell
.\scripts\verify-apps.ps1
```

The whole system in one command (starts the stack, runs the end-to-end scenario, traces one request through the logs):

```powershell
.\scripts\e2e.ps1
```

| What | Where |
|---|---|
| API gateway | http://localhost:8080 — the address clients use; aggregated Swagger UI at `/swagger-ui.html` |
| auth-service | http://localhost:8081 — Swagger UI at `/swagger-ui.html`, public key at `/.well-known/jwks.json` |
| account-service | http://localhost:8082 — accounts, deposits and the double-entry ledger |
| payment-service | http://localhost:8083 — payments; `/actuator/circuitbreakers` and `/actuator/refresh` for administrators |
| notification-service | http://localhost:8084 — notification history; the e-mails themselves are in Mailpit at http://localhost:8025 |
| batch-service | http://localhost:8085 — reconciliation and statement jobs; administrators start them through `/api/v1/admin/jobs/...` |
| Demo requests | [http/auth.http](http/auth.http), then [http/accounts.http](http/accounts.http), then [http/payments.http](http/payments.http), then [http/notifications.http](http/notifications.http), then [http/batch.http](http/batch.http) (IntelliJ IDEA, or VS Code with the REST Client extension) |
| Diagrams | [docs/diagrams/payment-flow.md](docs/diagrams/payment-flow.md) |
| Seeded logins | `admin@ledgerpay.dev`, `alice@ledgerpay.dev`, `bob@ledgerpay.dev` — passwords are the `AUTH_*` values in your `infra/.env` |

## Run a service from source

```powershell
.\scripts\run.ps1 auth-service
```
This starts the module with the `local` profile and the variables of `infra/.env` in its
environment. Then open http://localhost:8081/actuator/health.

## Dev JWT keys

```powershell
.\infra\keys\generate-dev-keys.ps1
```
See [infra/keys/README.md](infra/keys/README.md). Keys are gitignored.

## Troubleshooting

- **`JAVA_HOME` wrong / "must be built with JDK 21"** — the Enforcer plugin stops the build on any other JDK. Open a new terminal after installing JDK 21 and check `java -version`.
- **Oracle takes long to start** — the first start initialises the database (1–2 minutes). `verify-infra` waits up to 5 minutes.
- **Schemas missing or a password changed** — init scripts only run on an empty volume. Run `scripts/reset-db`.
- **`bad interpreter` / `\r` errors in `.sh` files** — line endings. `.gitattributes` forces LF for `*.sh`; re-clone or run `git add --renormalize .`.
- **Docker out of memory** — raise the Docker Desktop memory limit (Settings → Resources) to 10 GB or more.

## CI/CD with Jenkins

A local Jenkins (in Docker) builds every commit of this repository: unit tests, integration tests,
coverage, and one container image per service pushed to a local registry.

```powershell
.\scripts\down.ps1                        # optional: free memory, the build starts its own databases
.\scripts\jenkins-up.ps1                  # Jenkins on http://localhost:8090, registry on localhost:5001
.\scripts\jenkins-build.ps1               # start a build now and print the result of every stage
```

Log in as `admin` with the password that `jenkins-up` generated into `ci/jenkins/.env`. Jenkins asks GitHub
for new commits every 5 minutes. The pipeline is the [Jenkinsfile](Jenkinsfile); how it works and why the
Docker socket is mounted (a risk that is acceptable only for a local lab) is in
[docs/learning/phase-10.md](docs/learning/phase-10.md) and [ADR-0015](docs/adr/0015-local-jenkins-with-docker-socket.md).

## Deploy to local Kubernetes in 5 commands

Needs [kind](https://kind.sigs.k8s.io/), `kubectl` and [Helm](https://helm.sh/) on the PATH
(`winget install Kubernetes.kind Helm.Helm`; `kubectl` comes with Docker Desktop). Docker Desktop's own
Kubernetes stays switched off: the cluster is a kind cluster named `ledgerpay`.

```powershell
.\scripts\down.ps1          # 1. stop Docker Compose: the cluster publishes the gateway on the same port 8080
.\scripts\k8s-up.ps1        # 2. create the cluster (1 control-plane + 1 worker) and wire it to the registry
.\scripts\k8s-deploy.ps1    # 3. build and push the images, create Secrets and ConfigMaps, helm upgrade --install
.\scripts\k8s-smoke.ps1     # 4. register -> login -> pay -> mail, through http://localhost:8080
kubectl --context kind-ledgerpay -n ledgerpay get pods    # 5. look at it
```

`.\scripts\k8s-down.ps1` deletes the cluster. To let Jenkins deploy, start Jenkins first, run `k8s-up` and
`k8s-deploy` once (they hand Jenkins a kubeconfig and create the Secrets), then `.\scripts\jenkins-build.ps1 deploy`.
What the chart contains, why Eureka is not deployed here and the four problems solved on the way:
[docs/learning/phase-11.md](docs/learning/phase-11.md), [ADR-0016](docs/adr/0016-kubernetes-deployment-with-kind-and-helm.md).

## Working agreement

- **Trunk-based**: `main` is always releasable. Work happens on short-lived `feature/*` branches.
- **Pull requests** start from a checklist ([.github/pull_request_template.md](.github/pull_request_template.md)):
  tests green, an ADR if the change is architectural, no secrets in the diff.
- **Conventional Commits** (`feat:`, `fix:`, `test:`, `docs:`, `chore:`, `ci:`); for domain logic the failing
  test is committed before the implementation.
- One spec phase at a time.
Documentation: [docs/adr/](docs/adr/) for decisions, [docs/learning/](docs/learning/) for study notes per phase.
