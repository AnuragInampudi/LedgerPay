package com.ledgerpay.payment.domain;

import java.util.Set;

/**
 * The states of a payment and, for each, the states it may move to.
 *
 * <pre>
 * INITIATED --> PROCESSING --> COMPLETED
 *                   |   +----> FAILED                 (business rejection: funds, frozen, limit)
 *                   +--------> PENDING_VERIFICATION --> COMPLETED | FAILED   (timeout, circuit open)
 * </pre>
 *
 * An enum with behaviour: the allowed transitions are data that belongs to the state itself.
 * COMPLETED and FAILED are terminal - their set of next states is empty - so a finished payment
 * can never be changed.
 */
public enum PaymentStatus {
    INITIATED,
    PROCESSING,
    COMPLETED,
    FAILED,
    /** We asked account-service to move the money and do not know whether it did. */
    PENDING_VERIFICATION;

    /**
     * A method instead of a constructor argument: an enum constant cannot refer to a constant
     * that is declared after it (INITIATED could not name PROCESSING in its own constructor call).
     */
    public Set<PaymentStatus> allowedNext() {
        return switch (this) {
            case INITIATED -> Set.of(PROCESSING);
            case PROCESSING -> Set.of(COMPLETED, FAILED, PENDING_VERIFICATION);
            case PENDING_VERIFICATION -> Set.of(COMPLETED, FAILED);
            case COMPLETED, FAILED -> Set.of();
        };
    }

    public boolean isTerminal() {
        return allowedNext().isEmpty();
    }

    /**
     * Money that has left, or may have left, the account. A PENDING_VERIFICATION payment counts:
     * if it did not, a customer could exceed the limit while the outcome is still unknown.
     */
    public boolean countsTowardsDailyLimit() {
        return this == COMPLETED || this == PROCESSING || this == PENDING_VERIFICATION;
    }
}
