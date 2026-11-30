package com.ledgerpay.events;

import java.time.Instant;
import java.util.UUID;

/**
 * A payment was rejected for a business reason (insufficient funds, frozen account, limit...).
 * Published by payment-service on {@link Destinations#PAYMENT_EVENTS}.
 *
 * @param failureCode the stable error code, e.g. {@code INSUFFICIENT_FUNDS}
 */
public record PaymentFailed(
        UUID eventId,
        UUID paymentId,
        UUID payerUserId,
        String amount,
        String currency,
        String failureCode,
        Instant occurredAt) implements LedgerPayEvent {
}
