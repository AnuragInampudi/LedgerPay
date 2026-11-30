# ADR-0004: Native-folder Config Server, reached by URL before service discovery

- **Status:** Accepted
- **Date:** 2026-11-29
- **Phase:** 2

## Context

Eight services need configuration that differs per environment (local, Docker, Kubernetes), and
payment limits must be changeable without a restart. Two platform services exist for this:
a Config Server and a Eureka registry. Two questions had to be settled:

1. Where does the Config Server keep its files?
2. A service needs configuration to start and needs the registry to find other services — which
   of the two does it contact first?

## Decision

1. **Native backend.** The Config Server reads plain YAML files from the `config-repo/` folder
   of this repository (`spring.profiles.include: native`). Locally the path is `../config-repo`;
   in Docker the folder is mounted read-only at `/config-repo`; in Kubernetes it will be a ConfigMap.
2. **Config first.** Every service knows the Config Server's URL from the environment variable
   `CONFIG_SERVER_URL` (default `http://localhost:8888`) and loads its configuration with
   `spring.config.import=optional:configserver:…`. The Eureka address is part of that
   configuration. The Config Server itself does not register with Eureka.
3. **HTTP Basic** protects every configuration endpoint; health and info stay open for probes.
   The credentials come from environment variables on both sides and have no default.
4. **No secrets in `config-repo/`.** Files contain `${PLACEHOLDERS}`; each service resolves them
   from its own environment.
5. The import is **`optional:`**, so a service still starts (with the defaults packaged in its
   jar) when the Config Server is down.

## Alternatives considered

| Option | Why not |
|---|---|
| Git backend (the Config Server default) | Gives history, review and rollback of configuration, and is what production setups use. It needs a second repository or a Git server reachable from containers; a folder in the same repository already gives history through normal commits. |
| Discovery first (find the Config Server through Eureka) | Lets the Config Server move or scale freely, but every service then needs the Eureka address before it has any configuration, and start-up takes an extra round trip. With one fixed Config Server this buys nothing. |
| Only environment variables / Kubernetes ConfigMaps | Simplest, and enough for many systems. It would not demonstrate Spring Cloud Config or live refresh, which the spec requires. |
| Fail fast instead of `optional:` | Safer in production — a service should not run with stale defaults. Locally it makes every test and IDE run depend on a running Config Server. Revisit for production profiles. |

## Consequences

- **Good:** one folder shows the whole system's configuration; a change is an ordinary commit;
  the Config Server test loads the real `config-repo/`, so a YAML mistake fails the build.
- **Bad:** the Config Server is needed at start-up of every service — a single point of failure
  softened only by `optional:` and the packaged defaults.
- **Bad:** Basic credentials are shared by all services; there is no per-service authorisation,
  so any service can read any other service's configuration.
- **Bad:** `optional:` can hide a misconfigured URL: the service starts but with defaults.
  The `info.config.source` value on `/actuator/info` makes that visible.
- **Follow-up (Phase 6):** `@RefreshScope` / `@ConfigurationProperties` rebinding and
  `POST /actuator/refresh` for the payment limits.
- **Follow-up (Phase 11):** Eureka is disabled under the `k8s` profile (own ADR).
