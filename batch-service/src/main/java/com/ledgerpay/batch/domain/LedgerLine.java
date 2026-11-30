package com.ledgerpay.batch.domain;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * One ledger entry of an account, as the statement job reads it.
 *
 * @param balanceAfter the balance of the account right after this entry (stored by account-service)
 * @param journalType  TRANSFER, DEPOSIT or REVERSAL
 */
public record LedgerLine(Instant createdAt, Direction direction, BigDecimal amount, BigDecimal balanceAfter,
                         String journalType, String description) {

    /** The amount with its sign: plus for a credit, minus for a debit. */
    public BigDecimal signedAmount() {
        return direction == Direction.CREDIT ? amount : amount.negate();
    }
}
