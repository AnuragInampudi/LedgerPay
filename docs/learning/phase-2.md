# Phase 2 — Config Server and Eureka: what was built and what to learn from it

Phase 2 turns two of the empty skeletons into the *platform* services that all business services
will lean on, and puts them into containers.

## 1. What was built

| Piece | Files | Purpose |
|---|---|---|
| Config Server | `config-server/` | Serves the YAML files of `config-repo/` over HTTP, behind HTTP Basic |
| Configuration | `config-repo/*.yml` | Shared defaults, per-profile files, one file per service |
| Eureka registry | `discovery-server/` | Service registry; also the first Config Server *client* |
| Image build | `Dockerfile`, `.dockerignore`, `scripts/build-images.*` | One Dockerfile for all services, layered jars |
| Compose `platform` profile | `infra/docker-compose.yml` | Runs both services, in order, with health checks |
| Helper scripts | `scripts/verify-platform.*`, `scripts/run.*` | DoD check; run a service locally with `infra/.env` loaded |

Tests: 5 in `config-server`, 3 in `discovery-server`.

## 2. Why externalise configuration at all?

The same jar must run on a laptop, in Docker and in Kubernetes with different database URLs,
credentials and limits. If those values are compiled into the jar, every change means a rebuild.
The rule ("twelve-factor app"): **build once, configure per environment.**

Spring resolves a property by looking through an ordered list of *property sources*. The
important part of the order, lowest to highest priority:

1. `application.yml` inside the jar
2. `application-{profile}.yml` inside the jar
3. files imported with `spring.config.import` (here: the Config Server)
4. OS environment variables (`SERVER_PORT` maps to `server.port` — "relaxed binding")
5. Java system properties (`-Dserver.port=…`)
6. command-line arguments (`--server.port=…`)

So an environment variable beats anything from the Config Server, and the Config Server beats
the jar's own `application.yml`.

## 3. Spring Cloud Config

### Server side
`@EnableConfigServer` adds REST endpoints, the main one being

```
GET /{application}/{profile}        e.g.  /payment-service/docker
```

The answer is a JSON list of property sources, most specific first:

```
payment-service-docker.yml  >  payment-service.yml  >  application-docker.yml  >  application.yml
```

Try it (the server needs the login from `infra/.env`):

```powershell
curl.exe -u config-client:<password> http://localhost:8888/payment-service/docker
```

**Native vs Git backend.** By default the server clones a Git repository. We use the *native*
backend — a plain folder — switched on by the `native` profile. Note the YAML:
`spring.profiles.include: native` *adds* a profile, whereas `spring.profiles.active` would be
*replaced* the moment someone starts the app with `SPRING_PROFILES_ACTIVE=docker`.

### Client side
```yaml
spring:
  config:
    import: optional:configserver:${CONFIG_SERVER_URL:http://localhost:8888}
```
At start-up the client calls `/{spring.application.name}/{active profiles}` and merges the result
into its environment. `optional:` means "start anyway if the server is unreachable".
`${CONFIG_SERVER_URL:http://localhost:8888}` reads an environment variable with a default.

(Older tutorials use `bootstrap.yml`. Since Spring Boot 2.4, `spring.config.import` replaces it.)

### How we prove the client really got it
`config-repo/application.yml` sets `info.config.source: config-server`, and
`management.info.env.enabled: true` publishes `info.*` on `/actuator/info`. If
`http://localhost:8761/actuator/info` shows that value, the discovery server's configuration came
from the Config Server. `scripts/verify-platform` checks exactly that.

### Secrets
`config-repo/` is committed to Git, so it holds **no secrets** — only `${PLACEHOLDERS}`. A
placeholder is resolved by the service that *receives* the file, from that service's own
environment. The Config Server's own login has no default value: without
`CONFIG_SERVER_USER` / `CONFIG_SERVER_PASSWORD` it refuses to start.

## 4. Securing the Config Server — first look at Spring Security

`SecurityConfig` declares a `SecurityFilterChain` bean. Read it as a list of rules:

```java
http.authorizeHttpRequests(requests -> requests
        .requestMatchers("/actuator/health/**", "/actuator/info").permitAll()
        .anyRequest().authenticated())
    .httpBasic(Customizer.withDefaults())
    .sessionManagement(s -> s.sessionCreationPolicy(STATELESS))
    .csrf(csrf -> csrf.disable())
```

- **HTTP Basic** — the client sends `Authorization: Basic base64(user:password)` on every request.
  It is encoding, not encryption; in production it must travel over TLS.
- **Stateless** — no HTTP session, no cookie. Every request is authenticated on its own.
- **CSRF disabled** — a CSRF attack tricks a *browser* into sending its session *cookie*. With no
  cookie and no browser there is nothing to abuse. (Never disable it for a cookie-based web app.)
- The single user comes from `spring.security.user.name` / `password`. Phase 3 replaces this
  kind of setup with real users, BCrypt and JWTs in auth-service.

## 5. Service discovery with Eureka

### The problem
In containers, addresses change: a service is restarted, moved, or scaled to three instances.
A caller cannot keep a list of IP addresses in its configuration.

### How Eureka solves it (client-side discovery)
1. **Register** — each service, at start-up, tells Eureka its name, IP and port.
2. **Heartbeat** — every 30 s it renews its registration ("lease").
3. **Fetch** — each client downloads the registry and refreshes it every 30 s. It keeps a
   *local copy*, so calls still work for a while if Eureka goes down.
4. **Call** — the caller asks for `account-service` by *name*; a client-side load balancer
   (Spring Cloud LoadBalancer) picks one of the registered instances.
5. **Evict** — an instance whose heartbeats stop is removed after its lease expires (90 s default).

"Client-side" means the *caller* chooses the instance. The alternative is server-side discovery:
the caller talks to a fixed address (a load balancer, or a Kubernetes `Service`) which chooses.
That is why Eureka is switched off under the `k8s` profile — Kubernetes already does it.

### Settings in `discovery-server`
- `register-with-eureka: false`, `fetch-registry: false` — this *is* the registry.
- **Self-preservation** (`enable-self-preservation`) — if many heartbeats disappear at once,
  Eureka assumes the *network* is broken rather than that all services died, and stops evicting.
  Sensible in production; on a laptop it leaves dead instances listed, so the `local` profile
  switches it off.
- `prefer-ip-address: true` (in `config-repo/application.yml`) — register the IP, because a
  container's host name is a random ID that other containers may not resolve.

### Eureka in CAP terms
Eureka chooses **availability over consistency** (AP): registry copies may be briefly out of date,
but lookups keep working. A caller must therefore tolerate a stale address — which is one reason
Phase 6 adds retries and a circuit breaker.

## 6. Containers

### The Dockerfile, line by line
- **Multi-stage build** — stage `extract` only prepares files; the final image starts again from
  a clean base and copies what it needs. Tools used in stage 1 never reach the final image.
- **Layered jar** — `java -Djarmode=tools -jar app.jar extract --layers` splits the fat jar into
  `dependencies`, `spring-boot-loader`, `snapshot-dependencies`, `application`. Each `COPY`
  creates one image layer. Docker caches a layer whose input did not change, so changing one
  Java class rebuilds only the last, small layer.
- **JRE, not JDK** — nothing compiles at runtime.
- **Non-root user** — limits what a compromised process can do.
- **Exec-form `ENTRYPOINT ["java", "-jar", "app.jar"]`** — java becomes PID 1 and receives
  `SIGTERM` from `docker stop`, so Spring shuts down gracefully. The shell form
  (`ENTRYPOINT java -jar app.jar`) would make a shell PID 1, which does not forward the signal.
- **`.dockerignore`** — the build context is everything Docker is allowed to see. Ours allows only
  `*/target/*.jar`, so a `.env` file can never be copied into an image by accident.

### JVM memory in a container
`mem_limit: 512m` caps the container. `JAVA_TOOL_OPTIONS=-XX:MaxRAMPercentage=75` tells the JVM
to size its heap as 75 % of that limit (the default is 25 %), leaving the rest for metaspace,
thread stacks and buffers. Measured: config-server ~205 MB, discovery-server ~233 MB.

### Start order
`depends_on` with `condition: service_healthy` makes Compose wait until the Config Server's
*health check* passes — not just until its process started — before starting the discovery
server. The health check calls `/actuator/health/readiness`.

### Container networking
Inside the Compose network a container reaches another by **service name**
(`http://config-server:8888`); `localhost` inside a container is the container itself. That is
why `application-docker.yml` overrides the Eureka URL to `http://discovery-server:8761/eureka`.
Ports are published to the host on `127.0.0.1` only.

## 7. Testing notes

- `ConfigServerApplicationTest` uses **MockMvc** with `httpBasic(...)` from `spring-security-test`
  and reads the **real** `config-repo/`, so the test also validates those YAML files.
- `DiscoveryServerApplicationTest` could **not** use MockMvc for `/eureka/apps`: Eureka's REST API
  is served by a Jersey servlet filter, not by Spring MVC, so MockMvc answered 404. The test
  starts the server on a random port (`WebEnvironment.RANDOM_PORT`) and uses the JDK `HttpClient`.
  Lesson: MockMvc tests the Spring MVC layer only; anything else needs real HTTP.
- A test sets `spring.cloud.config.enabled=false` so it does not depend on a running Config Server.

## 8. Common pitfalls

1. `spring.profiles.active: native` in `application.yml` — lost as soon as another profile is activated from outside. Use `include`.
2. Using `localhost` between containers.
3. Assuming "container started" means "application ready" — use health checks.
4. Putting a real password into `config-repo/` "just for dev".
5. Forgetting `optional:` semantics: a wrong Config Server URL does not stop the service; it silently runs on defaults. Check `/actuator/info`.
6. Leaving JVM heap at the default 25 % of container memory and wondering why a 512 MB container has a 128 MB heap.
7. Expecting Eureka to notice a dead instance instantly — it takes up to 90 s plus cache refreshes.

## 9. Ten likely interview questions, with model answers

**1. What does a Config Server give you over `application.yml` in each service?**
One central place for configuration, per-environment overrides through profiles, shared defaults
for all services, and the ability to change some values at runtime with a refresh. The jar stays
identical across environments.

**2. In what order does a Config Server client resolve a property?**
Most specific wins: `{app}-{profile}.yml`, then `{app}.yml`, then `application-{profile}.yml`,
then `application.yml` — all of them above the files packaged in the jar, and all below
environment variables, system properties and command-line arguments.

**3. What is the difference between `spring.profiles.active` and `spring.profiles.include`?**
`active` is the set of profiles and is replaced when set from a higher-priority source such as an
environment variable. `include` adds profiles on top regardless. I use `include: native` so the
Config Server keeps its file backend when the container sets `SPRING_PROFILES_ACTIVE=docker`.

**4. How do you keep secrets out of a configuration repository?**
The repository holds placeholders like `${ORACLE_PASSWORD}`. The value is injected as an
environment variable into the service — from a gitignored `.env` locally, from a Kubernetes
`Secret` in the cluster. Spring Cloud Config can also encrypt values (`{cipher}`) or delegate to Vault.

**5. What is service discovery and why is it needed?**
Service instances get dynamic addresses and their number changes. A registry lets each instance
announce itself and lets callers look up healthy instances by logical name instead of by a
configured address.

**6. Client-side vs server-side discovery?**
Client-side (Eureka + Spring Cloud LoadBalancer): the caller fetches the instance list and picks
one. Server-side (Kubernetes `Service`, a cloud load balancer): the caller uses one stable
address and the platform picks. That is why I disable Eureka on Kubernetes.

**7. What is Eureka's self-preservation mode?**
When renewals drop below a threshold, Eureka stops evicting instances because a network partition
is more likely than mass failure. It prefers possibly stale entries over an empty registry —
availability over consistency. I turn it off locally so stopped services disappear quickly.

**8. What happens if Eureka goes down?**
Clients keep their cached copy of the registry, so existing services still find each other. New
instances cannot register and dead ones are not removed until it returns. Callers should have
timeouts, retries and circuit breakers anyway.

**9. Why multi-stage Docker builds and layered jars?**
Multi-stage keeps build-only tools out of the final image. Layering puts rarely changing
dependencies in early layers and application classes in the last one, so Docker's layer cache
makes rebuilds and pushes small and fast.

**10. Why is CSRF protection disabled on your APIs, and is that safe?**
CSRF relies on the browser automatically attaching a session cookie. My services are stateless and
authenticate with an `Authorization` header that a browser never adds by itself, so there is no
ambient credential to exploit. With cookie-based sessions I would keep CSRF protection on.

## 10. Try it yourself

1. `.\scripts\build-images.ps1`, `.\scripts\up.ps1 infra platform`, `.\scripts\verify-platform.ps1`.
2. Open http://localhost:8761 — the Eureka dashboard. No instances yet; they arrive in Phase 3.
3. Fetch `/payment-service/default` and `/payment-service/docker` from the Config Server and
   compare the `propertySources` lists.
4. Change `daily-amount` in `config-repo/payment-service.yml`, fetch again **without restarting
   anything** — the native backend reads the file on each request.
5. Run `docker history ledgerpay/config-server:local` and find the four layers from the Dockerfile.
6. Run `docker logs ledgerpay-config-server` and look at the JSON (ECS) log lines.

## 11. Study before Phase 3

Phase 3 is auth-service: users, passwords, JWTs.
- Spring Security architecture: `SecurityFilterChain`, authentication vs authorisation, `SecurityContext`.
- Password hashing: why BCrypt, what a salt and a work factor are.
- JWT structure (header.payload.signature), claims, expiry; RS256 (asymmetric) vs HS256 (shared secret); JWKS.
- JPA basics: `@Entity`, `@Id`, sequences, `@Version`; Flyway migrations.
- Bean Validation and custom constraints.
