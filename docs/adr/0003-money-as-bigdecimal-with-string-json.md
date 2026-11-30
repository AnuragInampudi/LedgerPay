# ADR-0003: Money is a `BigDecimal` value object and travels as a JSON string

- **Status:** Accepted
- **Date:** 2026-11-29
- **Phase:** 1

## Context

Every service handles amounts of money. Binary floating point (`double`, `float`) cannot
represent most decimal fractions exactly, and a ledger must balance to the last digit. The
representation has to be decided once, for Java code, JSON, events and the database.

## Decision

1. In Java, money is `record Money(BigDecimal amount, Currency currency)` from `platform-common`.
   It is immutable, is created only from a `String` or a `BigDecimal`, refuses to combine two
   currencies (`CurrencyMismatchException`, HTTP 422) and compares by numeric value
   (`10.0 USD` equals `10.00 USD`).
2. Rounding, where needed, is `RoundingMode.HALF_EVEN`.
3. In JSON, money is `{"amount": "125.50", "currency": "USD"}` — the amount is a **string**.
   The deserializer rejects a JSON number. The serializer pads to at least two decimals.
4. In events, amounts are plain strings for the same reason.
5. In Oracle, amounts are `NUMBER(19,4)` and currencies `CHAR(3)` (from Phase 3 on).

## Alternatives considered

| Option | Why not |
|---|---|
| `long` minor units (cents) | Fast and exact, used by many payment APIs. But the number of minor units differs per currency (JPY 0, USD 2, BHD 3), the code is harder to read, and the spec asks for `BigDecimal`. |
| `BigDecimal` fields without a wrapper | Nothing stops adding USD to EUR, and `BigDecimal.equals` compares scale, which causes subtle bugs in collections and assertions. |
| JSON number for the amount | JavaScript and many other clients parse JSON numbers into doubles, reintroducing the problem outside our control. |
| JSR-354 (`javax.money`, Moneta) | A complete library, but an extra technology not in the spec; a 60-line record is easier to explain line by line. |

## Consequences

- **Good:** exact arithmetic end to end; currency mistakes fail loudly; one JSON shape everywhere.
- **Bad:** clients must send and parse strings; `BigDecimal` is slower and more verbose than
  primitives (irrelevant at this scale).
- **Bad:** a `Money` is two database columns, so JPA entities need an `@Embeddable` or two fields
  (decided in Phase 5).
- **Follow-up:** API validation "at most 2 decimal places" uses `Money.decimalPlaces()` in the
  services' request validation.
