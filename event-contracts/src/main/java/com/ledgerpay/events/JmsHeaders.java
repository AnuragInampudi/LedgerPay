package com.ledgerpay.events;

/**
 * Names of the JMS message properties every LedgerPay event carries next to its JSON body.
 *
 * <p>Properties are metadata outside the body. A consumer can read them (which event is this?
 * have I seen this ID before? which request caused it?) without parsing the JSON first.
 */
public final class JmsHeaders {

    /** UUID of the event; the key for de-duplication in consumers. */
    public static final String EVENT_ID = "eventId";

    /** Simple name of the event record, e.g. {@code PaymentCompleted}. See {@link EventTypes}. */
    public static final String EVENT_TYPE = "eventType";

    /** Version of the event's shape. */
    public static final String EVENT_VERSION = "eventVersion";

    /** Correlation ID of the HTTP request that led to this event, for end-to-end log tracing. */
    public static final String CORRELATION_ID = "correlationId";

    /** ISO-8601 timestamp, e.g. {@code 2026-12-01T10:15:30Z}. */
    public static final String OCCURRED_AT = "occurredAt";

    /** All events are at version 1 today. */
    public static final int CURRENT_EVENT_VERSION = 1;

    private JmsHeaders() {
        // constants only
    }
}
