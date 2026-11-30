package com.ledgerpay.account.api;

import java.util.Optional;

import com.ledgerpay.account.domain.TransferResult;
import com.ledgerpay.account.domain.TransferResult.AccountNotActive;
import com.ledgerpay.account.domain.TransferResult.CurrencyMismatch;
import com.ledgerpay.account.domain.TransferResult.DestinationAccountNotFound;
import com.ledgerpay.account.domain.TransferResult.InsufficientFunds;
import com.ledgerpay.account.domain.TransferResult.NotOwner;
import com.ledgerpay.account.domain.TransferResult.Posted;
import com.ledgerpay.account.domain.TransferResult.SameAccount;
import com.ledgerpay.account.domain.TransferResult.SourceAccountNotFound;
import com.ledgerpay.common.error.BusinessRuleException;
import com.ledgerpay.common.error.LedgerPayException;
import com.ledgerpay.common.error.NotFoundException;

/**
 * Translates the domain's answer into the API's answer. The domain knows nothing about HTTP;
 * this class, in the API layer, decides which outcome is which status code and error code.
 */
public final class TransferResultMapper {

    private TransferResultMapper() {
        // static methods only
    }

    /**
     * Returns the error to send for a rejected transfer, or empty when the transfer was posted.
     *
     * <p>A pattern-matching {@code switch} over a sealed type. There is no {@code default}
     * branch: the compiler knows all eight outcomes and refuses to compile if one is missing.
     * A record pattern such as {@code InsufficientFunds(String account)} also unpacks the
     * record's fields in the same step.
     */
    public static Optional<LedgerPayException> toRejection(TransferResult result) {
        return switch (result) {
            case Posted posted -> Optional.empty();

            case InsufficientFunds(String account) -> Optional.of(new BusinessRuleException("INSUFFICIENT_FUNDS",
                    "Account " + account + " has insufficient funds for this transfer"));

            case AccountNotActive(String account, var status) -> Optional.of(new BusinessRuleException("ACCOUNT_NOT_ACTIVE",
                    "Account " + account + " is " + status + " and cannot send or receive money"));

            case CurrencyMismatch(String expected, String actual) -> Optional.of(new BusinessRuleException("CURRENCY_MISMATCH",
                    "Expected currency " + expected + " but got " + actual + ". Transfers between currencies are not supported"));

            case SameAccount same -> Optional.of(new BusinessRuleException("SAME_ACCOUNT",
                    "Source and destination must be different accounts"));

            case DestinationAccountNotFound missing -> Optional.of(new BusinessRuleException("DESTINATION_ACCOUNT_NOT_FOUND",
                    "The destination account does not exist"));

            // Deliberately identical: answering "not yours" differently from "does not exist"
            // would let a caller find out which account IDs are real.
            case NotOwner notOwner -> Optional.of(accountNotFound());
            case SourceAccountNotFound missing -> Optional.of(accountNotFound());
        };
    }

    public static NotFoundException accountNotFound() {
        return new NotFoundException("ACCOUNT_NOT_FOUND", "Account not found");
    }
}
