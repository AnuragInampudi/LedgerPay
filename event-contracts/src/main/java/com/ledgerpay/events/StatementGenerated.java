package com.ledgerpay.events;

import java.time.Instant;
import java.util.UUID;

/**
 * A monthly statement is ready. Published by batch-service on {@link Destinations#STATEMENT_EVENTS}.
 *
 * @param period the month in {@code yyyy-MM} form, e.g. {@code 2026-11}
 */
public record StatementGenerated(
        UUID eventId,
        UUID ownerUserId,
        String accountMasked,
        String period,
        String closingBalance,
        String currency,
        Instant occurredAt) implements LedgerPayEvent {
}
