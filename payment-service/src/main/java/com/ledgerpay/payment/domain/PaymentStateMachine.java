package com.ledgerpay.payment.domain;

/**
 * The single gatekeeper for status changes of a payment. {@link Payment} calls it before every
 * change, so an illegal jump (for example FAILED to COMPLETED) is impossible wherever it is tried.
 */
public final class PaymentStateMachine {

    private PaymentStateMachine() {
        // static methods only
    }

    public static boolean canTransition(PaymentStatus from, PaymentStatus to) {
        return from.allowedNext().contains(to);
    }

    public static void requireTransition(PaymentStatus from, PaymentStatus to) {
        if (!canTransition(from, to)) {
            throw new IllegalPaymentTransitionException(from, to);
        }
    }
}
