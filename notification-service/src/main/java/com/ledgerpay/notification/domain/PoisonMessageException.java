package com.ledgerpay.notification.domain;

/**
 * The message itself is broken - not JSON, an unknown event type, a missing header. Delivering it
 * again will fail in exactly the same way. After the redeliveries are used up, the broker moves it
 * to the dead-letter queue, where a person can look at it and it no longer blocks the queue.
 */
public class PoisonMessageException extends RuntimeException {

    public PoisonMessageException(String message) {
        super(message);
    }

    public PoisonMessageException(String message, Throwable cause) {
        super(message, cause);
    }
}
