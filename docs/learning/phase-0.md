# Phase 0 — Repository bootstrap: what was built and what to learn from it

Phase 0 contains almost no Java. It builds the *frame* that every later phase hangs on:
the Maven build, the module layout, and the local infrastructure. Interviewers do ask about
this ("how is your project built?", "how do you run it locally?"), so it is worth understanding.

## 1. What was built

| Piece | Files | One-line purpose |
|---|---|---|
| Parent POM | `pom.xml` | One place for versions and plugin rules shared by all modules |
| Maven Wrapper | `mvnw`, `mvnw.cmd`, `.mvn/wrapper/` | Everyone builds with the same Maven version, without installing Maven |
| 8 service skeletons | `*-service/`, `*-server/`, `api-gateway/` | Empty Spring Boot apps that start and expose `/actuator/health` |
| 3 library/test modules | `platform-common/`, `event-contracts/`, `e2e-tests/` | Empty for now; filled in Phases 1 and 9 |
| Local infrastructure | `infra/docker-compose.yml` | Oracle, ActiveMQ, Mailpit in containers |
| Schema bootstrap | `infra/oracle/init/01-create-schemas.sh` | Creates one Oracle user per service |
| Broker config | `infra/activemq/activemq.xml` | Per-queue dead-letter queues, login required |
| Scripts | `scripts/*.sh` + `*.ps1`, `infra/keys/generate-dev-keys.*` | build, up, down, logs, reset-db, verify-infra, JWT dev keys |
| Repo hygiene | `.gitignore`, `.gitattributes`, `.editorconfig` | No secrets committed, correct line endings, consistent formatting |

## 2. Maven concepts, in plain English

### Multi-module build and the "reactor"
The root `pom.xml` has `<packaging>pom</packaging>` and a `<modules>` list. When you run
`./mvnw verify` at the root, Maven reads all modules, works out who depends on whom, and builds
them in a safe order. That ordered build is called the **reactor**. Later, `payment-service`
will depend on `platform-common`, so Maven will always build `platform-common` first.

Useful flags: `-pl auth-service` (build only this module), `-am` ("also make" the modules it
depends on), `-B` (batch mode: no colours or prompts, good for CI), `-ntp` (no download progress noise).

### Parent POM vs BOM — two different kinds of inheritance
- **Parent** (`<parent>`): a module *inherits* everything — properties, plugin configuration,
  dependency management. Our modules inherit from `ledgerpay-parent`, which inherits from
  `spring-boot-starter-parent`.
- **BOM** (`<scope>import</scope>` inside `<dependencyManagement>`): only a *list of versions*.
  Importing `spring-cloud-dependencies` adds no library to the classpath; it just means that when
  a module later asks for `spring-cloud-starter-config` it does not have to say which version.

### `dependencyManagement` vs `dependencies` (and the same for plugins)
- `<dependencyManagement>` = "**if** someone uses this library, use this version". Adds nothing.
- `<dependencies>` = "this module **uses** this library".
- `<pluginManagement>` = configuration only. `<plugins>` = the plugin actually runs.

That is why `spring-boot-maven-plugin` is *configured* in the parent's `pluginManagement`
(image name) but *listed* only in the 8 deployable modules: a library jar must not be
repackaged as an executable Spring Boot jar.

### The lifecycle: why `verify` and not `package` or `install`
Maven runs phases in a fixed order: `validate → compile → test → package → integration-test → verify → install → deploy`.
Asking for a phase runs everything before it.

- `test`: Surefire runs unit tests (`*Test`).
- `package`: builds the jar. Spring Boot's plugin then *repackages* it into a "fat jar" that
  contains all dependencies under `BOOT-INF/` and can be started with `java -jar`.
- `integration-test` + `verify`: Failsafe runs `*IT` (only with `-Pit` here); JaCoCo writes the
  report and checks the coverage gate.
- `install` would also copy jars into `~/.m2`. We do not need that, so `verify` is the right target.

### Surefire vs Failsafe
Both run JUnit tests. The difference is *what happens on failure*:
Surefire fails the build immediately in the `test` phase. Failsafe runs in `integration-test`,
remembers the result, lets `post-integration-test` run (to stop containers, servers...) and only
then fails the build in `verify`. Convention in this project: `*Test` = fast, no Docker (Surefire);
`*IT` = needs Docker/Testcontainers (Failsafe, `-Pit`).

### Enforcer
`maven-enforcer-plugin` checks the build *environment* before anything compiles: JDK must be 21,
Maven must be 3.9+, and no POM may declare the same dependency twice. Without it, building on the
wrong JDK produces confusing errors much later. This machine originally had `JAVA_HOME` pointing
at a JDK 17 folder that did not exist — exactly the kind of problem Enforcer reports clearly.

### JaCoCo — how coverage is actually measured
1. `prepare-agent` puts `-javaagent:...jacocoagent.jar` into a Maven property called `argLine`.
2. Surefire starts the test JVM with that `argLine`. The agent instruments classes as they load
   and records which lines ran into `target/jacoco.exec`.
3. `report` turns `jacoco.exec` into HTML (`target/site/jacoco/index.html`).
4. `check` compares the numbers with our rule (line coverage ≥ 80 % on `**/domain/**` and
   `**/service/**`) and fails the build if it is lower.

In Phase 0 there are no domain or service classes, so the check passes with nothing to measure.

### Maven Wrapper
`mvnw` is a small script that downloads the exact Maven version written in
`.mvn/wrapper/maven-wrapper.properties` (3.9.16) on first use and then runs it. Benefits:
no "works with my Maven" problems, and CI needs only a JDK. We use the `only-script` flavour,
so no binary jar is committed to Git.

## 3. Spring Boot concepts used so far

### `@SpringBootApplication`
It is three annotations in one:
- `@SpringBootConfiguration` — this class can define beans.
- `@EnableAutoConfiguration` — Boot looks at the classpath and configures what it finds
  (Spring MVC on the classpath → an embedded Tomcat and a `DispatcherServlet`).
- `@ComponentScan` — scan *this package and below* for `@Component`, `@Service`, `@RestController`...
  This is why the main class sits in the root package `com.ledgerpay.account`.

### Starters in Spring Boot 4 are modular
A starter is a dependency with no code, only a curated list of other dependencies. In Boot 4
the web starter is named `spring-boot-starter-webmvc` (Boot 3: `spring-boot-starter-web`), and
each starter has a matching test starter (`spring-boot-starter-webmvc-test`).

### Actuator and health probes
`spring-boot-starter-actuator` adds operational endpoints. We expose only `health` and `info`.
`management.endpoint.health.probes.enabled=true` adds two sub-endpoints:
- `/actuator/health/liveness` — "is the process alive?" If not, the orchestrator **restarts** it.
- `/actuator/health/readiness` — "can it take traffic now?" If not, the orchestrator **stops
  sending requests** but does not restart it (e.g. the database is temporarily down).

### The context-load test
`@SpringBootTest` starts the whole application context. A test that only asserts the context
started looks trivial, but it catches a whole class of mistakes: a missing bean, a typo in
`application.yml`, two beans of the same type. Note the test uses field `@Autowired` — the
project rule is constructor injection, but JUnit (not Spring) creates test objects, so field
injection is the normal style in tests only.

## 4. Infrastructure concepts

### Docker Compose profiles
A service with `profiles: ["infra"]` starts only when you pass `--profile infra`. This lets one
compose file describe the whole system while you start just the database and broker and run the
Java services from the IDE — important on a laptop.

### Healthchecks and `depends_on`
"Container started" is not "database ready": Oracle needs one to two minutes. A `healthcheck`
runs a command inside the container repeatedly; later, services will use
`depends_on: condition: service_healthy` to wait for it.

### "Database per service" on one Oracle instance
In Oracle a **user is a schema**. We create five users (`AUTH`, `ACCOUNT`, `PAYMENT`, `NOTIFY`,
`BATCH`), each with only the privileges to log in and create objects in its own schema. No
service can read another service's tables, so services must talk through APIs or events.
Oracle 23 Free is a *multitenant* database: a container (CDB) holding a pluggable database
`FREEPDB1`. Application users must be created inside the PDB — hence
`ALTER SESSION SET CONTAINER = FREEPDB1` in the init script.

### Dead-letter queue (DLQ)
If a consumer keeps failing on a message, the broker eventually stops redelivering and moves it
to a dead-letter queue so it does not block the queue forever. ActiveMQ's default is one shared
`ActiveMQ.DLQ`. We configure `individualDeadLetterStrategy`, so a poison message from
`payment.events` lands in `DLQ.payment.events` — you can see immediately which flow is broken.

### Secrets
Nothing secret is committed. `infra/.env.example` documents the variable names with placeholder
values; the real `infra/.env` is gitignored. In the compose file, `${ORACLE_PASSWORD:?message}`
makes Compose refuse to start when the variable is missing, instead of silently using an empty password.

### RSA key pair for JWT (preview of Phase 3)
`generate-dev-keys` creates `private.pem` and `public.pem`. auth-service will sign tokens with
the private key; every other service only needs the public key to verify them. So a service that
gets compromised cannot forge tokens — the main advantage of RS256 over a shared-secret algorithm (HS256).

### Line endings (`.gitattributes`)
Windows uses CRLF, Linux uses LF. A `.sh` file with CRLF fails inside a Linux container with
`bad interpreter: /bin/bash^M`. `.gitattributes` forces LF for `*.sh` (and files mounted into
containers) and CRLF for `*.ps1` / `*.cmd`, whatever each developer's Git settings are.

## 5. Common pitfalls

1. Putting a dependency in `<dependencyManagement>` and wondering why the class is not found — it only pins the version.
2. Adding `spring-boot-maven-plugin` to a library module: other modules then cannot use its classes, because they sit under `BOOT-INF/classes` in the repackaged jar.
3. Running `mvn` instead of `./mvnw`, and getting a different Maven version than CI.
4. Naming an integration test `SomethingTest`: it runs in the unit-test phase and fails without Docker.
5. Changing a password in `.env` and expecting Oracle to pick it up: init scripts run only on an empty volume (`reset-db`).
6. Lowering the coverage threshold to get a green build. The gate is a rule of this project; the fix is always a test.
7. Committing `.env` or `*.pem`. Check `git status` before the first commit of any new file type.

## 6. Ten likely interview questions, with model answers

**1. How is your project structured and built?**
It is a Maven multi-module project in one repository: a parent POM, two shared libraries and
eight Spring Boot services. The parent inherits from `spring-boot-starter-parent` and imports the
Spring Cloud BOM, so versions are defined once. `./mvnw verify` builds everything in dependency
order, runs the tests and enforces a JaCoCo coverage gate.

**2. What is the difference between `dependencyManagement` and `dependencies`?**
`dependencyManagement` declares versions and scopes but adds nothing to the classpath; it applies
only when a module actually declares that dependency. `dependencies` really adds the library.
We use management in the parent so child modules declare dependencies without versions.

**3. What is a BOM, and why import Spring Cloud's?**
A BOM is a POM that only contains `dependencyManagement` — a list of library versions tested
together. Spring Cloud is many projects (Config, Gateway, OpenFeign...) with their own version
numbers; importing the release-train BOM (2025.1.x "Oakwood") guarantees a compatible set that
matches Spring Boot 4.0.

**4. What does `@SpringBootApplication` do?**
It combines `@SpringBootConfiguration`, `@EnableAutoConfiguration` and `@ComponentScan`. Auto-
configuration creates beans based on what is on the classpath and on properties; component scan
finds my own beans in the main class's package and sub-packages.

**5. How does Spring Boot auto-configuration decide what to configure?**
Each auto-configuration class is listed in a `META-INF/spring/...AutoConfiguration.imports` file
and guarded by conditions such as `@ConditionalOnClass` and `@ConditionalOnMissingBean`. So
Tomcat is configured because Spring MVC is on the classpath, and if I define my own bean of a
type, Boot's default backs off.

**6. Surefire vs Failsafe?**
Surefire runs unit tests in the `test` phase and fails the build at once. Failsafe runs
integration tests in `integration-test` and fails the build later, in `verify`, so cleanup in
`post-integration-test` still runs. I separate them by name: `*Test` and `*IT`.

**7. Why use the Maven Wrapper?**
Reproducible builds: the Maven version is part of the repository, so every developer and the CI
server use the same one, and nobody needs Maven installed — only a JDK.

**8. Liveness vs readiness probe?**
Liveness answers "is the app broken beyond repair?" — failure means restart the container.
Readiness answers "can it serve requests right now?" — failure means stop routing traffic to it
but leave it running. A database outage should fail readiness, not liveness; otherwise the
orchestrator restarts healthy apps in a loop.

**9. What does "database per service" mean in your project, given there is one Oracle?**
Ownership, not hardware. Each service has its own Oracle schema and credentials and is the only
writer. Other services cannot query its tables; they use its REST API or its events. Using one
container is a laptop-memory trade-off, and the one exception — batch has read-only access to
the ledger for reconciliation — is documented.

**10. How do you keep secrets out of Git?**
Configuration reads secrets from environment variables. The repository holds only
`.env.example` with placeholders; the real `.env` and the JWT key files are in `.gitignore`.
Compose fails fast if a variable is missing. In Kubernetes the same values come from `Secret`s.

## 7. Try it yourself (15 minutes)

1. Run `.\mvnw.cmd -B verify` and read the "Reactor Build Order" at the top of the output.
2. Run `.\mvnw.cmd -pl auth-service spring-boot:run` and open http://localhost:8081/actuator/health,
   then `/actuator/health/liveness` and `/actuator/health/readiness`.
3. Run `.\mvnw.cmd -pl auth-service dependency:tree` and find where Tomcat comes from.
4. Temporarily change `<version>[21,22)</version>` in the Enforcer rule to `[25,)`, build, read
   the error, and change it back.
5. Open `auth-service\target\auth-service-0.1.0-SNAPSHOT.jar` with 7-Zip and look at `BOOT-INF/lib`.

## 8. Study before Phase 1

Phase 1 is pure Core Java with TDD: `Money`, the Luhn check digit, masking, exceptions.
- `BigDecimal`: why `new BigDecimal(0.1)` is wrong, `scale`, `equals` vs `compareTo`, `RoundingMode.HALF_EVEN`.
- Java `record`s: compact constructors, what `equals`/`hashCode` they generate.
- Sealed interfaces and pattern-matching `switch`.
- The `equals`/`hashCode` contract.
- JUnit 5 basics: `@Test`, `@ParameterizedTest`, AssertJ `assertThat`.
- The TDD cycle: red → green → refactor.
