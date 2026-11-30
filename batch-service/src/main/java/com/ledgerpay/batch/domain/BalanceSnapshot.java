package com.ledgerpay.batch.domain;

import java.math.BigDecimal;

/**
 * What the database says about one account, read in ONE query (so all three numbers belong to
 * the same moment).
 *
 * @param storedBalance     ACCOUNTS.BALANCE as it is now
 * @param ledgerUntilCutoff credits minus debits of all ledger entries before the cut-off
 * @param ledgerAfterCutoff credits minus debits of the entries at or after the cut-off
 */
public record BalanceSnapshot(long accountId, BigDecimal storedBalance, BigDecimal ledgerUntilCutoff,
                              BigDecimal ledgerAfterCutoff) {
}
