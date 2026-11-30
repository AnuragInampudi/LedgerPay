package com.ledgerpay.batch.domain;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * The heart of reconciliation: does the stored balance of an account agree with its ledger?
 *
 * <p>The job checks a business date, but ACCOUNTS.BALANCE is the balance of NOW. Entries booked
 * after the cut-off are therefore taken off the stored balance first:
 * <pre>
 *   stored balance at cut-off = stored balance now - movements after the cut-off
 *   it must equal               the sum of the ledger entries up to the cut-off
 * </pre>
 */
public final class BalanceCheck {

    private BalanceCheck() {
    }

    /** @return the discrepancy, or empty when the account is fine */
    public static Optional<Discrepancy> check(BalanceSnapshot snapshot) {
        BigDecimal storedAtCutoff = snapshot.storedBalance().subtract(snapshot.ledgerAfterCutoff());
        BigDecimal difference = storedAtCutoff.subtract(snapshot.ledgerUntilCutoff());
        // compareTo, not equals: 10.00 and 10.0000 are the same amount but not "equal" BigDecimals
        if (difference.compareTo(BigDecimal.ZERO) == 0) {
            return Optional.empty();
        }
        return Optional.of(new Discrepancy(Discrepancy.Type.BALANCE_MISMATCH, snapshot.accountId(),
                storedAtCutoff, snapshot.ledgerUntilCutoff(), null, difference));
    }
}
