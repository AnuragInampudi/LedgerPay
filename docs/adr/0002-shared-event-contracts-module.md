# ADR-0002: Share JMS event definitions in an `event-contracts` module

- **Status:** Accepted
- **Date:** 2026-11-29
- **Phase:** 1

## Context

payment-service, batch-service and auth-service publish JMS events; notification-service consumes
them. Producer and consumer must agree on the JSON shape, the queue names and the message
property names. There are two common ways to keep them in agreement.

## Decision

We will keep the event records, queue names and JMS property names in one Maven module,
`event-contracts`, that producers and consumers both depend on.

Rules that come with it:

1. The module has **no runtime dependencies** — only Java records and constants.
2. `LedgerPayEvent` is a **sealed interface**; the `permits` list is the catalogue of events.
3. **Additive changes only.** A new optional field is fine (consumers ignore unknown fields).
   Removing or renaming a field, or changing its meaning, requires a new event type.
4. The JSON body does not contain the type. It travels in the `eventType` JMS property, and
   `EventTypes` maps it to a class through an explicit list (never `Class.forName`).

## Alternatives considered

| Option | Why not |
|---|---|
| Each service declares its own copy of the DTOs | The purist microservice answer: no build-time coupling, each consumer reads only the fields it needs. But with one developer and one repository, duplicated records drift apart silently, and the mismatch is found at runtime. |
| Schema registry (Avro / JSON Schema) | The right tool at scale and across teams or languages. It is another piece of infrastructure, not in the spec, and too heavy for a laptop project. |
| Put the events into `platform-common` | That library drags Spring MVC and Spring Security along; a contract should be dependency-free. |

## Consequences

- **Good:** a typo in a queue name or field is a compile error; one place documents all events;
  an exhaustive `switch` over the sealed type forces every consumer to handle a new event.
- **Bad:** build-time coupling — changing the module rebuilds every service that uses it, and
  all services in this repository always use the same version. In a multi-repository setup this
  would need versioned releases of the contract jar.
- **Bad:** it only works for JVM consumers.
- **Follow-up:** if LedgerPay were split across teams, replace this module with published
  schemas and consumer-driven contract tests.
