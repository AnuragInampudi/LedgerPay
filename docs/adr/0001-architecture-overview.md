# ADR-0001: Architecture overview — microservices in one Maven multi-module repository

- **Status:** Accepted
- **Date:** 2026-11-29
- **Phase:** 0

## Context

LedgerPay is a payments platform built as a portfolio project for junior Java / Spring Boot
roles in FinTech. It has to show, with a real purpose for each, Spring Boot 4, Spring Cloud
(Config, Eureka, Gateway, OpenFeign, Resilience4j), Spring Security with JWT, JPA on Oracle,
JMS on ActiveMQ, Spring Batch, Docker, Kubernetes and Jenkins.

Constraints:

- One developer, one Windows laptop (16 GB RAM is the design target).
- Every line must be explainable in an interview: clarity beats cleverness.
- Money must never be lost or duplicated, including under concurrency and partial failure.

## Decision

We will build **eight deployable Spring Boot services** plus **two shared libraries**, all in
**one Git repository** as a **Maven multi-module build** with a single parent POM.

1. **Split by business capability.** `auth`, `account` (ledger), `payment`, `notification`,
   `batch`, with three platform services in front: `config-server`, `discovery-server`, `api-gateway`.
2. **Database per service, one Oracle container.** Each service owns one Oracle schema (user)
   and nobody else writes to it. One container keeps RAM use realistic for a laptop.
   The only exception: `batch-service` gets *read-only* access to the ledger tables.
3. **Two communication styles.** Synchronous REST (OpenFeign + Resilience4j) when the caller
   needs the answer now (payment → account); asynchronous JMS events when it does not (→ notification).
4. **One repository, one parent POM.** The parent pins Java 21, Spring Boot, Spring Cloud and
   plugin configuration (Enforcer, Surefire, Failsafe, JaCoCo) once for all modules.
5. **Shared code is limited to two libraries.** `platform-common` (technical building blocks:
   `Money`, error format, correlation IDs, masking) and `event-contracts` (JMS event records).
   No business logic is shared.
6. **Infrastructure runs in Docker Compose profiles** (`infra`, `platform`, `apps`), so a
   developer starts only what the current task needs.

## Alternatives considered

| Option | Why not |
|---|---|
| Modular monolith (one deployable) | Simpler and often the right first choice in real life, but it cannot demonstrate service discovery, a gateway, Feign, circuit breakers or the "unknown outcome" problem — the distributed-systems topics this project exists to practise. |
| One Git repository per service | Realistic for big teams, but for one developer it means 11 repos, version juggling for the shared libraries and a much harder CI setup. |
| One Oracle container per service | Strongest isolation, but ~2 GB RAM each. Separate schemas give the same ownership rule at a fraction of the memory. |
| One shared schema for all services | Services could join each other's tables, which hides coupling and defeats "database per service". |
| Kafka instead of JMS | Already on my resume; JMS/ActiveMQ is the gap, and queue semantics (ack, redelivery, DLQ) fit notifications well. |

## Consequences

- **Good:** one `./mvnw verify` builds and tests everything; one place to upgrade Spring Boot;
  clear ownership of data; each service can be started, tested and explained on its own.
- **Bad:** a distributed system has failure modes a monolith does not — a call can time out
  after the money already moved. We pay for that with idempotency keys, an outbox and a
  verification job (ADRs to follow in Phases 5–6).
- **Bad:** the shared libraries couple the services at build time; a breaking change in
  `event-contracts` forces all consumers to rebuild. Rule: additive changes only.
- **Bad:** one Oracle container is a single point of failure and is not how production would
  look. Accepted for a local lab.
- **Follow-ups:** write one ADR per decision listed in spec §3.3 in the phase that implements it.
