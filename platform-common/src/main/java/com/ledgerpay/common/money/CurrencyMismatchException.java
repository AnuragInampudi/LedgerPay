package com.ledgerpay.common.money;

import java.util.Currency;

import com.ledgerpay.common.error.BusinessRuleException;

/** Thrown when two amounts in different currencies are combined. LedgerPay v1 has no FX conversion. */
public class CurrencyMismatchException extends BusinessRuleException {

    public CurrencyMismatchException(Currency left, Currency right) {
        super("CURRENCY_MISMATCH",
                "Cannot combine %s with %s".formatted(left.getCurrencyCode(), right.getCurrencyCode()));
    }
}
