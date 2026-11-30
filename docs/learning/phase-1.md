# Phase 1 — `platform-common` and `event-contracts`: what was built and what to learn from it

Phase 1 is almost pure Core Java, written test-first. It produces two libraries that every later
service depends on. Read the classes next to these notes — they are short and commented.

## 1. What was built

### `platform-common` (package `com.ledgerpay.common`)

| Class | Package | Purpose |
|---|---|---|
| `Money`, `CurrencyMismatchException` | `money` | Immutable amount + currency on `BigDecimal` |
| `MoneySerializer`, `MoneyDeserializer`, `MoneyJacksonModule` | `money` | JSON as `{"amount":"125.50","currency":"USD"}` |
| `Luhn` | `util` | Check-digit algorithm for account numbers |
| `Masking` | `logging` | `********1234`, `s**@x.com` |
| `MdcKeys`, `MdcScope` | `logging` | Safe use of the logging MDC |
| `logback-base.xml` | resources | Shared log format for all services |
| `LedgerPayException` + `NotFoundException`, `ConflictException`, `BusinessRuleException` | `error` | Exception hierarchy carrying error code + HTTP status |
| `GlobalExceptionHandler`, `FieldErrorDetail` | `error` | One RFC 9457 error format for every service |
| `CorrelationIdFilter` | `web` | `X-Correlation-Id` in, MDC, and out |
| `LedgerPayJwtAuthenticationConverter`, `UserIdMdcFilter` | `security` | JWT claims → authorities; user ID in logs |
| `PageResponse<T>` | `api` | Generic pagination envelope |
| `PlatformCommonAutoConfiguration` | `autoconfigure` | Wires the above into any service automatically |

### `event-contracts` (package `com.ledgerpay.events`)

`LedgerPayEvent` (sealed interface) with four records — `PaymentCompleted`, `PaymentFailed`,
`StatementGenerated`, `UserRegistered` — plus `Destinations` (queue names), `JmsHeaders`
(message property names) and `EventTypes` (type name → class).

### Numbers

| Module | Tests | Line coverage |
|---|---|---|
| `platform-common` | 176 | 98.2 % |
| `event-contracts` | 20 | 100 % |

The JaCoCo gate for these two modules is 90 % over **all** their classes.

### The TDD trail in Git

Run `git log --oneline` and look for the pairs:

```
test(common): add failing tests for Money value object              <- red: does not even compile
feat(common): implement Money with value-based equality ...         <- green
test(common): add failing tests for Luhn check digit and PII masking <- red
feat(common): implement Luhn check digit and PII masking            <- green
```

Check out a `test:` commit and run `./mvnw -pl platform-common test` to see it fail.
In a statically typed language "red" usually starts as a compile error — that counts.

## 2. `BigDecimal` and money — the most asked FinTech topic

### Why never `double`
`double` stores numbers in binary. Most decimal fractions (0.1, 0.2) have no exact binary form,
just as 1/3 has no exact decimal form. So `0.1 + 0.2` is `0.30000000000000004`. For money, an
error in the 17th digit, repeated over millions of transactions, becomes real cents that
reconciliation cannot explain. `BigDecimal` stores an integer plus a scale
(`125.50` = unscaled `12550`, scale `2`) and is exact.

### Pitfall 1 — the constructor
`new BigDecimal(0.1)` is `0.1000000000000000055511151231257827…` because the `double` was
already wrong before `BigDecimal` saw it. Always `new BigDecimal("0.1")`. That is why `Money`
offers only `Money.of(String, String)` and a `BigDecimal` constructor, and why the JSON amount is
a string.

### Pitfall 2 — `equals` compares scale
`new BigDecimal("10.0").equals(new BigDecimal("10.00"))` is **false**: `equals` compares value
*and* scale. `compareTo` compares the value only and returns 0. `MoneyTest` proves both lines.
Consequences: use `compareTo` for comparisons, and never use a raw `BigDecimal` as a `HashMap` key.

### Pitfall 3 — `hashCode` must follow `equals`
`Money.equals` uses `compareTo`, so `10.0` and `10.00` are equal. The contract says equal objects
**must** have equal hash codes, but the two `BigDecimal`s hash differently. `Money.hashCode`
therefore hashes `amount.stripTrailingZeros()`. The test puts both into a `HashSet` and expects
size 1.

### Pitfall 4 — rounding and scale
`divide` throws `ArithmeticException` on a non-terminating result (1/3) unless you give a scale
and a `RoundingMode`. LedgerPay uses `HALF_EVEN` ("banker's rounding"): a tie goes to the even
neighbour (0.125 → 0.12, 0.135 → 0.14). `HALF_UP` always pushes ties up, which adds a small
systematic bias over many operations; `HALF_EVEN` cancels it out.

### Pitfall 5 — `toString`
`new BigDecimal("1E+3").toString()` is `"1E+3"`. Use `toPlainString()` for anything a human or
another system reads (`MoneySerializer` does).

### Storage vs API
Database: `NUMBER(19,4)`. API: at most 2 decimals (`Money.decimalPlaces()` lets a service reject
more). The serializer pads to 2 decimals but never cuts digits off.

## 3. Records

A `record` is a class for immutable data. From `record Money(BigDecimal amount, Currency currency)`
the compiler generates: private final fields, a canonical constructor, accessors `amount()` and
`currency()`, `equals`, `hashCode`, `toString`.

- **Compact constructor** — `public Money { Objects.requireNonNull(amount, ...); }` has no
  parameter list; it runs *before* the fields are assigned and is the place for validation and
  defensive copies (`PageResponse` does `content = List.copyOf(content)`).
- **You may override the generated methods** — `Money` overrides `equals`/`hashCode` (see above)
  and `toString`.
- **Shallowly immutable** — the fields are final, but a record holding a mutable `List` is only
  immutable if you copy the list, as `PageResponse` does.
- **Records cannot extend a class** (they already extend `java.lang.Record`) but can implement
  interfaces — the events implement `LedgerPayEvent`.
- **Not for JPA entities** — entities need a no-arg constructor and mutable state. Records are
  for DTOs, value objects, events and configuration.

## 4. Sealed types and pattern matching

`public sealed interface LedgerPayEvent permits PaymentCompleted, PaymentFailed, StatementGenerated, UserRegistered`

"Sealed" means the list after `permits` is complete: nobody else can implement the interface.
The benefit shows in a `switch`:

```java
String queue = switch (event) {
    case PaymentCompleted e   -> Destinations.PAYMENT_EVENTS;
    case PaymentFailed e      -> Destinations.PAYMENT_EVENTS;
    case StatementGenerated e -> Destinations.STATEMENT_EVENTS;
    case UserRegistered e     -> Destinations.USER_EVENTS;
};   // no default needed: the compiler knows these are all the cases
```

Add a fifth event and this switch **stops compiling** until you handle it. With an ordinary
interface and a `default` branch, the new event would fall into `default` silently at runtime.

Other pattern matching used in this phase:
- `other instanceof Money that && ...` in `Money.equals` — test and cast in one step.
- `case String text when !text.isBlank() -> ...` in the JWT converter — a type pattern with a guard.
- `case null, default -> ...` — a switch can handle `null` explicitly instead of throwing.

## 5. `equals` / `hashCode` — the contract

1. **Reflexive** `x.equals(x)`; **symmetric** `x.equals(y) == y.equals(x)`; **transitive**;
   **consistent**; `x.equals(null)` is false.
2. **If `x.equals(y)` then `x.hashCode() == y.hashCode()`** (the reverse need not hold).

Break rule 2 and `HashMap`/`HashSet` look in the wrong bucket: `set.contains(x)` returns false
for an element that is in the set. For JPA entities (Phase 3+) there is one more trap: equality
must be based on the ID and be stable before and after the entity is saved.

## 6. Other Core Java used

- **Immutability** — every `Money` operation returns a new object. Immutable objects are
  thread-safe without locks and cannot be changed behind your back by code you passed them to.
- **Generics** — `PageResponse<T>` and its `map(Function<? super T, ? extends R>)`. Rule "PECS":
  *producer extends, consumer super*. The function *consumes* a `T` (so it may accept a
  supertype) and *produces* an `R` (so it may return a subtype).
- **`Optional` as a return type only** — `EventTypes.classFor` returns
  `Optional<Class<? extends LedgerPayEvent>>`: the caller must decide what "unknown type" means.
  Never use `Optional` for fields or parameters.
- **Utility classes** — `Luhn`, `Masking`: `final` class, private constructor, static methods.
- **`try`-with-resources on your own class** — `MdcScope implements AutoCloseable`; `close()`
  runs on normal exit and on exceptions.
- **Unchecked exception hierarchy** — `LedgerPayException extends RuntimeException`, because
  callers usually cannot recover, and Spring rolls back transactions on unchecked exceptions by default.
- **Text blocks and `String.formatted`** — in tests and messages.

## 7. The Luhn algorithm

Reading right to left: double every second digit; if the result is two digits, add them
(= subtract 9); sum everything; valid when the sum is a multiple of 10. The check digit is
whatever makes that true: `(10 - sum % 10) % 10`.

Example payload `7992739871`: the check digit is `3`, giving `79927398713`.

It catches every single-digit typo and nearly every swap of neighbouring digits (not `09`↔`90`).
It is **error detection, not security** — anyone can compute it.
Detail worth mentioning: `Luhn` checks `c >= '0' && c <= '9'` rather than `Character.isDigit`,
because `isDigit` also accepts digits from other scripts (Arabic-Indic `١٢٣`).

## 8. Spring concepts

### How a library adds beans to a service: auto-configuration
A service scans only its own package (`com.ledgerpay.account…`), so it would never find
`com.ledgerpay.common` classes. Spring Boot reads
`META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` from every jar
and loads the classes listed there. Ours lists `PlatformCommonAutoConfiguration`, which declares
the beans. This is exactly how Spring Boot's own starters work.

`@ConditionalOnMissingBean` = "only if the application did not define one". The tests replace the
`Clock` with a fixed one and the default steps aside.

### RFC 9457 `ProblemDetail`
A standard JSON shape for HTTP errors (`type`, `title`, `status`, `detail`, `instance`), sent as
`application/problem+json`. Spring has a `ProblemDetail` class; `setProperty` adds our extra
fields (`errorCode`, `correlationId`, `timestamp`, `fieldErrors`).
`@RestControllerAdvice` + `@ExceptionHandler` methods map exceptions to it; Spring picks the
handler whose parameter type is closest to the thrown exception.

Two rules encoded in the handler: **400 vs 422** (cannot read the request vs. understood but
refused by a business rule), and **never leak internals** — an unexpected exception returns a
generic 500 message; the stack trace goes to the log only, findable by `correlationId`.

### Servlet filters and the MDC
A filter wraps every request before it reaches a controller. `CorrelationIdFilter` extends
`OncePerRequestFilter` and is registered with `Ordered.HIGHEST_PRECEDENCE`, so it runs before
Spring Security — even a 401 is logged with an ID.

The MDC is a per-thread map whose values are added to every log line (`%X{correlationId}`).
Threads are pooled and reused, so a value that is not removed leaks into the next request.
`MdcScope` + try-with-resources makes forgetting impossible. The incoming header is validated
against `[A-Za-z0-9._-]{1,64}`: it is untrusted input about to be written to a log ("log injection").

### Injected `Clock`
`GlobalExceptionHandler` takes a `Clock` in its constructor and calls `clock.instant()`, never
`Instant.now()`. In the test a `Clock.fixed(...)` bean makes the timestamp exactly
`2026-12-01T10:15:30Z`. Later phases need this for lockout windows and token expiry.

### Jackson 3
Spring Boot 4 uses Jackson 3: packages are `tools.jackson.*` (annotations stay in
`com.fasterxml.jackson.annotation`), the mapper is the immutable `JsonMapper` built with a
builder, serializers extend `ValueSerializer` / `ValueDeserializer`, and exceptions are unchecked.

### Structured logging
`logback-base.xml` prints readable coloured lines normally and one JSON object per line (ECS
format, Spring Boot's built-in `StructuredLogEncoder`) under the `docker` / `k8s` profiles,
because containers log to stdout and a log platform parses JSON.

## 9. Testing techniques used

- **Parameterized tests** (`@CsvSource`, `@ValueSource`, `@MethodSource`, `@NullSource`) — one
  test body, many cases; the rounding table in `MoneyTest` reads like a specification.
- **`@Nested` + `@DisplayName`** — group tests so the report reads as sentences.
- **Plain unit tests for filters** — `MockHttpServletRequest` / `MockFilterChain`, no Spring context.
- **`WebApplicationContextRunner`** — tests auto-configuration conditions in milliseconds.
- **`@SpringBootTest` + `MockMvc` against a test-only application** — `TestApplication` and
  `TestController` exist only in `src/test`; they stand in for "a service using the library".
- **Hamcrest matchers in `jsonPath`** — `jsonPath("$.errorCode", is("INSUFFICIENT_FUNDS"))`.
- **A lesson from this phase:** two `@SpringBootTest` classes with different `@ActiveProfiles`
  could not test the Logback file, because logging is global to the JVM and Boot initialises it
  once — the result depended on test order. `LogbackBaseConfigTest` drives `LoggingSystem`
  directly instead. Tests must not depend on execution order.

## 10. Common pitfalls

1. `new BigDecimal(double)`; `BigDecimal.equals` for comparison; `divide` without a rounding mode.
2. Overriding `equals` without `hashCode`.
3. Assuming a record is deeply immutable when it holds a mutable collection.
4. Putting something in the MDC without removing it.
5. Returning `ex.getMessage()` of an unexpected exception to the client.
6. Using `Class.forName` on a type name taken from a message (see `EventTypes`).
7. Logging an event or DTO with `toString()` when it contains an e-mail address.
8. Putting business logic into a shared library — it couples every service to it.

## 11. Ten likely interview questions, with model answers

**1. Why not use `double` for money? What do you use instead?**
`double` is binary floating point and cannot represent most decimal fractions exactly, so sums
drift (`0.1 + 0.2 != 0.3`). I use `BigDecimal` wrapped in an immutable `Money` value object that
also carries the currency, is created only from strings or `BigDecimal`, and rounds with
`HALF_EVEN`. In JSON the amount is a string so clients do not parse it into a float either.

**2. What is the difference between `BigDecimal.equals` and `compareTo`?**
`equals` compares value and scale, so `10.0` and `10.00` are not equal; `compareTo` compares the
numeric value and returns 0. My `Money.equals` uses `compareTo`, and `hashCode` hashes the value
with trailing zeros stripped so the two stay consistent. I have a test that proves it with a `HashSet`.

**3. Explain the `equals`/`hashCode` contract. What breaks if you violate it?**
Equal objects must have equal hash codes. Hash collections first pick a bucket by hash code and
then call `equals` inside it; with inconsistent hash codes an equal object lands in a different
bucket, so `contains` and `get` fail and sets hold duplicates.

**4. What is a record, and when would you not use one?**
An immutable data carrier: the compiler generates constructor, accessors, `equals`, `hashCode`,
`toString`. I use them for DTOs, value objects, events and config. Not for JPA entities, which
need a no-arg constructor, mutable state and ID-based equality; and not when I need inheritance.

**5. What are sealed interfaces good for?**
They restrict who may implement a type. The compiler then knows all subtypes, so a pattern-matching
`switch` can be exhaustive without `default`, and adding a subtype produces compile errors
everywhere it must be handled. I use one for JMS events and later for the result of a transfer.

**6. How does your shared library register beans in each service?**
Through Spring Boot auto-configuration: the jar contains
`META-INF/spring/...AutoConfiguration.imports` naming an `@AutoConfiguration` class. Its beans
use `@ConditionalOnMissingBean`, so a service or a test can override them. Component scanning
would not work because the library is in a different base package.

**7. How do you return errors from your APIs?**
As RFC 9457 Problem Details via one `@RestControllerAdvice`. Every error has a stable `errorCode`
for clients, the `correlationId` for support, and validation errors list `fieldErrors`. Business
exceptions carry their own status and code; unexpected ones become a generic 500, and details stay in the log.

**8. What is a correlation ID and how does it get into every log line?**
An ID given to a request at the edge and passed along to every service. A servlet filter reads
or generates it, puts it into SLF4J's MDC for the duration of the request, and echoes it in the
response. The log pattern prints the MDC value. It is removed in a `finally`-equivalent because
threads are reused.

**9. Why inject a `Clock` instead of calling `Instant.now()`?**
Testability and consistency. With a fixed `Clock` bean, tests of expiry, lockout windows or
"today's limit" are deterministic and need no sleeping. It also keeps time zone handling in one
place — the bean is UTC.

**10. How does the Luhn algorithm work, and is it a security feature?**
From the right, double every second digit, subtract 9 from results above 9, sum all digits; the
number is valid if the sum is divisible by 10. It detects all single-digit errors and most
adjacent swaps. It is not security — the check digit is trivially computable — it only catches typos.

## 12. Try it yourself

1. In `Money.equals`, replace `compareTo(...) == 0` with `amount.equals(that.amount)` and run
   `./mvnw -pl platform-common test`. Read which tests fail and why. Revert.
2. Delete the `hashCode` override in `Money` and see which single test catches it. Revert.
3. Add a fifth event record to the `permits` list of `LedgerPayEvent` and look at the compile
   error in `EventContractsTest`. Revert.
4. In `jshell`: `new java.math.BigDecimal(0.1)` vs `new java.math.BigDecimal("0.1")`.
5. Open `platform-common/target/site/jacoco/index.html` after a build and find the 4 uncovered lines.

## 13. Study before Phase 2

Phase 2 builds the Config Server and the Eureka discovery server.
- What problem does externalised configuration solve? Spring's property precedence order.
- `spring.config.import`, Spring profiles, `@ConfigurationProperties` vs `@Value`.
- Client-side service discovery: registry, heartbeat, self-preservation in Eureka.
- `@RefreshScope` and `/actuator/refresh`.
