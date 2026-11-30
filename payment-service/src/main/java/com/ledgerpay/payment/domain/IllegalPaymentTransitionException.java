package com.ledgerpay.payment.domain;

/**
 * A programming error, not a user error: code tried to move a payment between two states that
 * are not connected. It is an IllegalStateException, so it surfaces as HTTP 500 and gets fixed.
 */
public class IllegalPaymentTransitionException extends IllegalStateException {

    public IllegalPaymentTransitionException(PaymentStatus from, PaymentStatus to) {
        super("A payment cannot go from " + from + " to " + to);
    }
}
