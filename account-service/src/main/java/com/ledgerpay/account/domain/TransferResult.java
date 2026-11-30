package com.ledgerpay.account.domain;

import java.util.UUID;

import com.ledgerpay.common.money.Money;

/**
 * Everything that can come out of an attempt to move money.
 *
 * <p>Why a result type instead of exceptions? "Insufficient funds" is not exceptional - it is a
 * normal, expected answer. Returning it as a value keeps the transfer method's contract honest
 * (the signature says "one of these outcomes") and avoids using exceptions for control flow
 * inside a transaction.
 *
 * <p>The interface is <strong>sealed</strong> and its only implementations are the records
 * nested here. A {@code switch} over a {@code TransferResult} therefore needs no
 * {@code default}: the compiler checks that every outcome is handled, and adding a new outcome
 * breaks the build everywhere it is not yet handled.
 */
public sealed interface TransferResult {

    /**
     * The money moved.
     *
     * @param replayed true when this reference had been posted before and nothing new was booked
     */
    record Posted(UUID journalId, String reference, Money sourceBalanceAfter, boolean replayed) implements TransferResult {
    }

    record InsufficientFunds(String sourceAccountMasked) implements TransferResult {
    }

    /** The source or the destination is FROZEN or CLOSED. */
    record AccountNotActive(String accountMasked, AccountStatus status) implements TransferResult {
    }

    record CurrencyMismatch(String expectedCurrency, String actualCurrency) implements TransferResult {
    }

    record SameAccount() implements TransferResult {
    }

    /** The caller does not own the source account. */
    record NotOwner() implements TransferResult {
    }

    record SourceAccountNotFound() implements TransferResult {
    }

    record DestinationAccountNotFound() implements TransferResult {
    }

    default boolean isPosted() {
        return this instanceof Posted;
    }
}
