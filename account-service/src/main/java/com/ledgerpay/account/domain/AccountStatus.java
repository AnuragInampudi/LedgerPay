package com.ledgerpay.account.domain;

/**
 * Life cycle of an account.
 *
 * <pre>
 *   ACTIVE  <->  FROZEN
 *      \          /
 *       v        v
 *         CLOSED        (final: a closed account is never reopened)
 * </pre>
 *
 * The rules live in the enum, so there is exactly one place that knows them and it is trivially
 * unit-testable.
 */
public enum AccountStatus {
    ACTIVE,
    /** Temporarily blocked, e.g. during a fraud investigation. No money in or out. */
    FROZEN,
    CLOSED;

    /** Only an ACTIVE account may send or receive money. */
    public boolean canTransact() {
        return this == ACTIVE;
    }

    public boolean canChangeTo(AccountStatus target) {
        if (this == target || this == CLOSED) {
            return false;
        }
        return true; // ACTIVE and FROZEN can become anything else
    }
}
