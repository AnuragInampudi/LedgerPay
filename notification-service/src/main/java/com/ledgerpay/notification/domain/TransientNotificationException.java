package com.ledgerpay.notification.domain;

/**
 * Handling failed for a reason that may go away: the mail server is down, or the contact details
 * of the user have not arrived yet. Throwing it out of the listener rolls the JMS session back,
 * and the broker delivers the message again later.
 */
public class TransientNotificationException extends RuntimeException {

    public TransientNotificationException(String message) {
        super(message);
    }

    public TransientNotificationException(String message, Throwable cause) {
        super(message, cause);
    }
}
