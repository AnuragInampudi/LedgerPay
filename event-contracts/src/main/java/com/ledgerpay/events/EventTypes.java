package com.ledgerpay.events;

import java.util.Optional;

/**
 * Maps the {@code eventType} JMS property back to the record class to deserialize into.
 *
 * <p>The mapping is an explicit list on purpose. Loading a class from a name found in a message
 * ({@code Class.forName(header)}) would let whoever can put a message on the queue choose which
 * class we instantiate - a classic deserialization vulnerability.
 */
public final class EventTypes {

    private EventTypes() {
        // static methods only
    }

    /**
     * @return the event class, or empty for a type this version of the code does not know.
     *         {@code Optional} as a return type forces the caller to decide what "unknown" means
     *         (a consumer treats it as a poison message).
     */
    public static Optional<Class<? extends LedgerPayEvent>> classFor(String eventType) {
        if (eventType == null) {
            return Optional.empty();
        }
        return switch (eventType) {
            case "PaymentCompleted" -> Optional.of(PaymentCompleted.class);
            case "PaymentFailed" -> Optional.of(PaymentFailed.class);
            case "StatementGenerated" -> Optional.of(StatementGenerated.class);
            case "UserRegistered" -> Optional.of(UserRegistered.class);
            default -> Optional.empty();
        };
    }
}
