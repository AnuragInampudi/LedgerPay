# Phase 3 — auth-service: what was built and what to learn from it

auth-service is the first "real" service: REST API, Spring Security, JPA on Oracle, Flyway, JMS.
Almost every later service repeats its structure, so this phase is worth studying slowly.

## 1. What was built

| Endpoint | Who may call | What it does |
|---|---|---|
| `POST /api/v1/auth/register` | anyone | Creates a customer, emits `UserRegistered` |
| `POST /api/v1/auth/login` | anyone | E-mail + password → access token (15 min) |
| `GET /api/v1/auth/me` | valid JWT | Profile of the token's user |
| `POST /api/v1/auth/service-token` | service client (HTTP Basic) | Token with `scope=internal` (5 min) |
| `GET /.well-known/jwks.json` | anyone | The public key, as JWKS |
| `POST /api/v1/admin/users/{id}/unlock` | role `ADMIN` | Ends a lockout |

Package tour (`com.ledgerpay.auth`):

```
api/         AuthController, AdminUserController, JwksController, AuthDtos, validation/@StrongPassword
domain/      User, ServiceClient, Role, UserStatus, PasswordPolicy, AuthErrors, AuditedEntity
service/     RegistrationService, UserService, LoginService, LoginAttemptService,
             JwtTokenService, ServiceClientDetailsService
repository/  UserRepository, ServiceClientRepository, OutboxEventRepository
messaging/   OutboxEvent, OutboxService, OutboxPublisher, OutboxScheduler
config/      SecurityConfig, JwtConfig, AuthProperties, JpaAuditingConfig, OpenApiConfig, DataSeeder
```

Also: `platform-common` gained `SecurityProblemHandler` + `ProblemDetailFactory`; the Compose
`apps` profile, `scripts/verify-apps`, `http/auth.http`.

### Numbers

| Tests | Count |
|---|---|
| Unit (`UserTest`, `PasswordPolicyTest`, `JwtTokenServiceTest`, `LoginServiceTest`, `UserAndAttemptServicesTest`) | 57 |
| Web slice (`AuthApiWebMvcTest`) | 20 |
| Integration on Oracle + ActiveMQ containers (`UserRepositoryIT`, `AuthFlowIT`) | 21 |

Line coverage of `domain` + `service` from unit tests alone: **94.4 %** (gate: 80 %).

## 2. Spring Security — the filter chain

### The picture
Spring Security is not part of Spring MVC. It is a chain of **servlet filters** that every
request passes *before* it reaches the `DispatcherServlet` and your controller:

```
request → CorrelationIdFilter → [ Spring Security filter chain ] → DispatcherServlet → controller
                                   ├ BearerTokenAuthenticationFilter   reads "Authorization: Bearer …"
                                   ├ UserIdMdcFilter (ours)            user ID into the log MDC
                                   ├ ExceptionTranslationFilter        turns security exceptions into 401 / 403
                                   └ AuthorizationFilter               checks the URL rules
```

A `SecurityFilterChain` bean describes one such chain. `SecurityConfig` declares **two**:

| Order | Applies to | Credentials | Why |
|---|---|---|---|
| 1 | `/api/v1/auth/service-token` only (`securityMatcher`) | HTTP Basic: client ID + secret | callers are services |
| 2 | everything else | JWT bearer token | callers are people |

For each request the **first chain whose matcher matches** is used; the others are ignored.

### Authentication vs authorisation
- **Authentication** — *who are you?* Result: an `Authentication` object in the
  `SecurityContext` (for a JWT: name = `sub`, authorities = `ROLE_…`, `SCOPE_…`). Failure → **401**.
- **Authorisation** — *are you allowed?* Failure → **403**.

### Reading the URL rules
```java
.requestMatchers(HttpMethod.POST, "/api/v1/auth/register", "/api/v1/auth/login").permitAll()
.requestMatchers("/api/v1/admin/**").hasRole("ADMIN")
.anyRequest().authenticated()
```
Top to bottom, first match wins, and the last line is **deny by default**: a new endpoint is
protected unless someone deliberately opens it.

### Method security
`@EnableMethodSecurity` activates `@PreAuthorize("hasRole('ADMIN')")` on `AdminUserController`.
It works through a proxy around the bean: the check runs before the method. Together with the
URL rule it is *defence in depth* — if someone later adds an admin method under another URL, the
annotation still protects it. `hasRole('ADMIN')` checks for the authority `ROLE_ADMIN`;
`hasAuthority('SCOPE_internal')` checks the exact string.

### Stateless, and why CSRF is off
`SessionCreationPolicy.STATELESS`: no HTTP session; every request carries its own token.
CSRF tricks a browser into sending its session **cookie**; there is no cookie here.

### Errors from inside the filter chain
A `@RestControllerAdvice` only sees exceptions thrown by controllers. A request rejected by a
security filter never gets there. Spring Security calls an `AuthenticationEntryPoint` (401) or an
`AccessDeniedHandler` (403) instead; `SecurityProblemHandler` implements both and writes the same
ProblemDetail JSON as everything else.

## 3. JWT

### Anatomy
`header.payload.signature`, each part Base64URL-encoded:

```
header   {"alg":"RS256","kid":"…"}
payload  {"sub":"<user id>","email":"…","roles":["CUSTOMER"],"iss":"ledgerpay-auth",
          "aud":["ledgerpay"],"iat":…,"exp":…,"jti":"…"}
signature  RSA-SHA256(header + "." + payload, privateKey)
```

**Encoded is not encrypted.** Anyone holding a token can read the payload, so it never contains
a secret. The signature only guarantees it was not changed and who issued it.

### RS256 vs HS256
| | HS256 | RS256 |
|---|---|---|
| Key | one shared secret | private key signs, public key verifies |
| Who can create tokens | everyone who can verify | only the holder of the private key |
| Key distribution | secret must reach every service | public key can be published (JWKS) |
| Speed | faster | slower (irrelevant here) |

With six services, HS256 would put the token-forging secret in six places.

### JWKS
`/.well-known/jwks.json` returns the public key as JSON. Resource servers fetch it once, cache
it, and verify tokens locally — auth-service is not called per request. The token header's `kid`
says which key was used, which is what allows rotating keys.
`JwksController` uses `jwkSet.toPublicJWKSet()`; a test asserts that the private parameter `d`
is not in the output.

### What a verifier checks (`JwtConfig.jwtDecoder`)
Signature, `exp` (with the injected `Clock`), `iss`, `aud` — all four. A valid signature on a
token issued for some other audience is still rejected.

### The honest weakness
A JWT cannot be revoked. A user who is disabled keeps a working token until `exp`. That is why
the lifetime is 15 minutes. Real systems add refresh tokens and a deny-list.

## 4. Passwords and BCrypt

- Never stored. Stored is `BCryptPasswordEncoder.encode(password)`, e.g. `$2a$12$…`.
- **One-way**: you cannot compute the password from the hash; login re-hashes and compares.
- **Salt**: a random value generated per hash and stored inside it. Same password, different
  hashes — precomputed "rainbow tables" are useless.
- **Work factor** (`12` = 2¹² rounds, about a quarter of a second): slow on purpose. A login
  does not notice; an attacker trying billions of guesses against a stolen table does.
  Tests use strength 4 (`ledgerpay.security.password.bcrypt-strength`) to stay fast.
- Because it is slow, hashing happens **outside** the database transaction
  (`RegistrationService` hashes, then `UserService.createUser` opens the transaction).

### Login hardening in `LoginService`
- One message for "unknown e-mail" and "wrong password" (**no account enumeration**).
- For an unknown e-mail a dummy hash is still checked, so both cases take the same time
  (**timing attack**).
- While locked, the password is not checked at all.
- "Disabled" is revealed only after a correct password.

## 5. Transactions — three lessons in one phase

### Lesson 1: the failed-login counter and rollback
A wrong password must (a) increment `FAILED_LOGIN_COUNT` and (b) answer 401 by throwing. If both
happened in one transaction, the exception would roll back the increment and nobody would ever be
locked out. So `LoginAttemptService.recordFailure` is its **own transaction that commits**, and
only then does `LoginService` throw. `AuthFlowIT.failedLoginCountSurvivesTheFailedRequest` proves it.

### Lesson 2: `@Transactional` works through a proxy
Spring wraps the bean in a proxy that opens and commits the transaction around the method. A
call from one method to another **inside the same class** does not pass through the proxy, so an
annotation on the inner method is ignored. That is why `LoginService` and `LoginAttemptService`
(and `OutboxScheduler` / `OutboxPublisher`) are separate beans.

### Lesson 3: propagation
`OutboxService.enqueue` uses `Propagation.MANDATORY`: "join the caller's transaction; if there is
none, throw". The outbox guarantee depends on being in the same transaction as the business
change, so the wrong usage is made impossible instead of documented.

Also used: `@Transactional(readOnly = true)` for queries, and *dirty checking* — an entity loaded
in a transaction is tracked, and changes to it are written at commit without calling `save()`.

## 6. JPA and Hibernate

- **Entity ≠ record.** `User` has a protected no-arg constructor for Hibernate, a static factory
  `register(...)` for us, and no setters: state changes through methods like `recordFailedLogin`.
- **`@GeneratedValue(SEQUENCE)` + `allocationSize = 50`** must equal the sequence's
  `INCREMENT BY 50`: Hibernate asks the database for one value and hands out 50 IDs in memory.
- **`@Enumerated(EnumType.STRING)`**, never `ORDINAL` (reordering the enum would corrupt data).
- **`@ElementCollection`** for `roles`: a set of simple values in its own table `USER_ROLES`.
- **`@Version`**: optimistic locking — every UPDATE has `AND VERSION = ?`.
- **JPA auditing**: `@CreatedDate`, `@LastModifiedDate`, `@CreatedBy` filled from the `Clock`
  bean and the security context (`JpaAuditingConfig`).
- **`equals`/`hashCode` on `publicId`**: the database ID is null until insert, so it is not a
  safe basis; the UUID exists from construction. `instanceof`, not `getClass()`, because Hibernate
  may hand out proxy subclasses.
- **`open-in-view: false`**: the persistence context ends with the service method, so lazy
  loading can never silently run SQL while JSON is being written.
- **`ddl-auto: validate`**: Hibernate only checks that tables match entities.

### Two things Oracle and Hibernate 7 taught us in this phase
1. Hibernate maps `Instant` to `TIMESTAMP WITH TIME ZONE` by default. The spec wants
   `TIMESTAMP(6)` holding UTC, so `hibernate.type.preferred_instant_jdbc_type: TIMESTAMP` is set.
2. Oracle 23ai has a native `BOOLEAN` column type and Hibernate 7 uses it. The first migration
   used `NUMBER(1)` and schema validation **failed the integration test** — `validate` doing its job.

## 7. Flyway

`db/migration/V1__create_users.sql`, `V2__…`, `V3__…` run in order at start-up; Flyway records
each in `flyway_schema_history` with a checksum. **A migration that has been released is never
edited** — a change is a new `V4__…` file (editing would change the checksum and Flyway would
refuse to start). Constraints live in the database, not only in Java: unique e-mail, `CHECK` on
status, foreign key.

## 8. Transactional outbox (ADR-0007)

Registering a user needs a database insert *and* a JMS message. Two systems cannot be updated
atomically. So the event is inserted into `OUTBOX_EVENTS` in the same transaction as the user,
and a poller publishes it afterwards:

```
tx:   INSERT USERS …;  INSERT OUTBOX_EVENTS (status NEW);  COMMIT
1 s later, publisher:  SELECT … FOR UPDATE SKIP LOCKED → send to JMS → status PUBLISHED
```

Delivery is **at least once** — a crash between "sent" and "marked" resends — so consumers
de-duplicate on `eventId`.

## 9. Configuration properties

`AuthProperties` holds validated records (`@ConfigurationProperties` + `@Validated`). Notable:
`RsaKeyProperties(RSAPublicKey publicKey, RSAPrivateKey privateKey)` — the YAML contains a file
location and Spring Security converts the PEM file into a key object.
A lesson: `@ConfigurationPropertiesScan` binds **every** such record, even one whose only user is
a bean that is switched off. `SeedProperties` first had `@NotBlank` fields and broke the test
context, where seeding is disabled; its check now runs in the seeder's constructor.

## 10. Testing

- **Unit + Mockito** (`@ExtendWith(MockitoExtension.class)`, `@Mock`, `when(...).thenReturn`,
  `verify`, `ArgumentCaptor`): decisions of one class, collaborators faked.
- **`MutableClock`**: the 15-minute lockout is tested in milliseconds.
- **`@WebMvcTest`** + `@MockitoBean`: web layer only; `jwt()` and `httpBasic()` post-processors
  simulate credentials.
- **`@DataJpaTest` on Testcontainers Oracle** (`replace = NONE`): the context starting proves the
  migrations run and the entities match.
- **`@SpringBootTest` IT**: everything real, including PEM key loading and JMS.
- **Singleton containers + `@ServiceConnection`**; **Awaitility** instead of `Thread.sleep`.
- **No private key in Git**: `JwtTestFixture` generates a key pair per test run.

## 11. Common pitfalls

1. Counting failed logins in the transaction that then rolls back.
2. Calling a `@Transactional` method from the same class and expecting a transaction.
3. Putting secrets or personal data beyond the minimum into a JWT.
4. Using HS256 with a secret copied to every service.
5. Returning entities from controllers (the password hash goes out as JSON).
6. Logging a request record whose `toString()` includes the password — ours override it.
7. Different error messages for "no such user" and "wrong password".
8. Editing an applied Flyway migration.
9. `EnumType.ORDINAL`.
10. Believing a JWT can be "logged out".

## 12. Ten likely interview questions, with model answers

**1. Walk me through what happens when a request with a JWT hits your service.**
It passes the servlet filter chain. `BearerTokenAuthenticationFilter` extracts the token, a
`JwtDecoder` verifies signature, expiry, issuer and audience, and a converter turns the `roles`
and `scope` claims into authorities, producing an `Authentication` in the `SecurityContext`.
`AuthorizationFilter` then applies the URL rules; method security checks `@PreAuthorize`. Only
then does the controller run. A failure becomes 401 or 403 via the entry point or access-denied handler.

**2. Why RS256 instead of HS256?**
HS256 uses one shared secret for signing and verifying, so every service able to verify could
forge tokens. RS256 signs with a private key held only by the auth service and verifies with a
public key published via JWKS. A compromised downstream service cannot mint tokens.

**3. How do you store passwords?**
BCrypt hashes with strength 12. It is one-way, salts each hash and is deliberately slow, which
defeats rainbow tables and makes brute force expensive. I hash outside the database transaction
because it takes a few hundred milliseconds.

**4. What is the difference between authentication and authorisation, and 401 vs 403?**
Authentication establishes identity; authorisation decides whether that identity may do the
action. No or invalid credentials → 401. Valid credentials without permission → 403.

**5. How does your login lockout work, and what was tricky?**
Five failures lock the account for 15 minutes; it reopens automatically or by an admin. The rule
lives in the `User` entity and takes the time as a parameter from an injected `Clock`. The tricky
part is that the failure must be committed although the request ends in an exception, so the
counter update is a separate transaction in a separate bean.

**6. How does `@Transactional` work, and when does it not?**
Spring creates a proxy that begins a transaction before the method and commits or rolls back
after it (rollback on unchecked exceptions by default). It does not apply to self-invocation
inside the same class, to private methods, or to objects not managed by Spring.

**7. How would you revoke a JWT?**
You cannot revoke the token itself. Options: short lifetimes with refresh tokens, a deny-list of
`jti` values checked by resource servers, or a per-user token version. I use a 15-minute lifetime
and document the gap.

**8. What is the transactional outbox pattern?**
Instead of writing to the database and sending a message separately, the event is written to an
outbox table in the same transaction as the business data. A background publisher sends it and
marks it published. It gives at-least-once delivery without two-phase commit; consumers must be idempotent.

**9. Why not expose JPA entities in your REST API?**
It couples the API to the schema, risks leaking fields like the password hash, and with lazy
associations can trigger queries during serialization. I map to response records in the controller.

**10. How do you test code that depends on a real database?**
Testcontainers starts the same Oracle image as production-like environments, Flyway migrates it,
and Spring connects through `@ServiceConnection`. I share one container across test classes for
speed, and keep those tests as `*IT` under Failsafe so the unit build needs no Docker.

## 13. Try it yourself

1. `.\scripts\build-images.ps1`, `.\scripts\up.ps1 infra platform apps`, `.\scripts\verify-apps.ps1`.
2. Open `http/auth.http` and run the requests top to bottom. Decode the token (split on `.`,
   Base64-decode the middle part) and find `sub`, `roles`, `exp`.
3. Send request 7 (wrong password) five times, then log in correctly: 423. Unlock with request 10.
4. Open http://localhost:8081/swagger-ui.html and http://localhost:8761 (auth-service is registered).
5. In `LoginAttemptService`, remove `@Transactional` from `recordFailure`, run `AuthFlowIT`, and see which tests fail.
6. In `JwksController`, remove `.toPublicJWKSet()` and run `AuthApiWebMvcTest`.
7. Connect to Oracle as `AUTH` and run `SELECT * FROM flyway_schema_history;` and `SELECT * FROM OUTBOX_EVENTS;`.

## 14. Study before Phase 4

Phase 4 is the API gateway.
- What an API gateway is for; reverse proxy vs gateway.
- Spring Cloud Gateway Server Web MVC: routes, predicates, filters; `lb://` URIs and client-side load balancing.
- CORS: what the browser checks and why it is configured at the edge.
- Circuit breaker basics (closed, open, half-open) — used for gateway fallbacks.
