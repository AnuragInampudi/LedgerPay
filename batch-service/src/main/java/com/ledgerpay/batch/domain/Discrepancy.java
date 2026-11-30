package com.ledgerpay.batch.domain;

import java.math.BigDecimal;

/**
 * One problem found by the reconciliation job.
 *
 * @param accountId  set for BALANCE_MISMATCH
 * @param journalId  set for UNBALANCED_JOURNAL
 * @param difference stored minus ledger balance, or credits minus debits of the journal
 */
public record Discrepancy(Type type, Long accountId, BigDecimal storedBalance, BigDecimal ledgerBalance,
                          Long journalId, BigDecimal difference) {

    public enum Type {
        /** The balance on the account row is not what its ledger entries add up to. */
        BALANCE_MISMATCH,
        /** The credits and debits of one journal are not equal: money appeared or vanished. */
        UNBALANCED_JOURNAL
    }

    public static Discrepancy unbalancedJournal(long journalId, BigDecimal creditsMinusDebits) {
        return new Discrepancy(Type.UNBALANCED_JOURNAL, null, null, null, journalId, creditsMinusDebits);
    }
}
