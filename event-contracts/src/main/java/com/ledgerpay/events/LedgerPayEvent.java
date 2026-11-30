package com.ledgerpay.events;

import java.time.Instant;
import java.util.UUID;

/**
 * A fact that already happened in one service and that other services may react to.
 * Events travel as JSON over JMS (ActiveMQ).
 *
 * <p>The interface is <strong>sealed</strong>: the {@code permits} list is the complete set of
 * events that exist. The compiler knows that too, so a {@code switch} over a
 * {@code LedgerPayEvent} needs no {@code default} branch - and when a fifth event is added here,
 * every such switch stops compiling until it handles the new case. Nothing is forgotten silently.
 *
 * <p>Versioning rule: only add optional fields to an existing event. A breaking change is a new
 * event type. Consumers ignore fields they do not know.
 */
public sealed interface LedgerPayEvent
        permits PaymentCompleted, PaymentFailed, StatementGenerated, UserRegistered {

    /** Unique per event. Consumers store it to recognise a message that is delivered twice. */
    UUID eventId();

    /** When the fact happened, in UTC. */
    Instant occurredAt();

    /**
     * The name sent in the {@code eventType} JMS property, e.g. {@code "PaymentCompleted"}.
     * It tells the consumer which record to read the JSON body into.
     */
    default String eventType() {
        return getClass().getSimpleName();
    }
}
