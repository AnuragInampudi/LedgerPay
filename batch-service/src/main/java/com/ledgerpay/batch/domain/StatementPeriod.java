package com.ledgerpay.batch.domain;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;

/**
 * A calendar month in UTC, written "yyyy-MM" (for example "2026-11").
 *
 * <p>The month is a half-open range: from {@link #start()} (included) to {@link #endExclusive()}
 * (not included). With "less than the first instant of the next month" no entry can fall between
 * two months, which "less or equal 23:59:59" would allow.
 */
public record StatementPeriod(YearMonth month) {

    private static final String HINT = "period must look like 2026-11";

    /** @throws IllegalArgumentException if the text is not a month like "2026-11" */
    public static StatementPeriod parse(String text) {
        if (text == null || !text.matches("\\d{4}-\\d{2}")) {
            throw new IllegalArgumentException(HINT);
        }
        try {
            return new StatementPeriod(YearMonth.parse(text));
        } catch (DateTimeException e) {
            throw new IllegalArgumentException(HINT); // e.g. month 13
        }
    }

    public Instant start() {
        return month.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
    }

    public Instant endExclusive() {
        return month.plusMonths(1).atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
    }

    /** "2026-11" */
    public String text() {
        return month.toString();
    }
}
