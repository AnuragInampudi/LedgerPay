package com.ledgerpay.events;

/**
 * Names of the JMS queues. Producers and consumers both use these constants, so a typo cannot
 * make one side send to a queue the other side is not listening on.
 *
 * <p>They are queues, not topics: each message is handled by exactly one consumer instance.
 */
public final class Destinations {

    public static final String PAYMENT_EVENTS = "payment.events";
    public static final String STATEMENT_EVENTS = "statement.events";
    public static final String USER_EVENTS = "user.events";

    /** The broker (infra/activemq/activemq.xml) moves a message that keeps failing to {@code DLQ.<queue>}. */
    public static final String DEAD_LETTER_PREFIX = "DLQ.";

    private Destinations() {
        // constants only
    }

    /** {@code deadLetterQueueOf("payment.events")} is {@code "DLQ.payment.events"}. */
    public static String deadLetterQueueOf(String queue) {
        return DEAD_LETTER_PREFIX + queue;
    }
}
