package com.ledgerpay.events;

import java.time.Instant;
import java.util.UUID;

/**
 * A new customer signed up. Published by auth-service on {@link Destinations#USER_EVENTS}.
 *
 * <p>notification-service keeps its own copy of the contact details from this event, so it never
 * has to call auth-service when it sends an e-mail.
 *
 * <p>This is the one event that carries a full e-mail address, because the consumer needs it to
 * send mail. Never log this record as a whole: {@code toString()} would print the address.
 */
public record UserRegistered(
        UUID eventId,
        UUID userId,
        String email,
        String fullName,
        Instant occurredAt) implements LedgerPayEvent {
}
