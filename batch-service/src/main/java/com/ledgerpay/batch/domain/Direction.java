package com.ledgerpay.batch.domain;

/** The side of a ledger entry. For a customer account a CREDIT adds money, a DEBIT removes it. */
public enum Direction {
    DEBIT, CREDIT
}
