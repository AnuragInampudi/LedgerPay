package com.ledgerpay.events;

import java.time.Instant;
import java.util.UUID;

/**
 * A payment moved money successfully. Published by payment-service on {@link Destinations#PAYMENT_EVENTS}.
 *
 * <p>Account numbers are already masked ({@code ********1234}): an event is copied into brokers,
 * logs and other databases, so it must not carry more personal data than its consumers need.
 * The amount is a string for the same reason as in the REST API: no floating point on the way.
 */
public record PaymentCompleted(
        UUID eventId,
        UUID paymentId,
        UUID payerUserId,
        String sourceAccountMasked,
        String destinationAccountMasked,
        String amount,
        String currency,
        Instant occurredAt) implements LedgerPayEvent {
}
