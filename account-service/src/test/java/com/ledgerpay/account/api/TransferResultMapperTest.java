package com.ledgerpay.account.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import com.ledgerpay.account.domain.AccountStatus;
import com.ledgerpay.account.domain.TransferResult;
import com.ledgerpay.common.error.LedgerPayException;
import com.ledgerpay.common.money.Money;

class TransferResultMapperTest {

    private static LedgerPayException rejection(TransferResult result) {
        return TransferResultMapper.toRejection(result).orElseThrow();
    }

    @Test
    void posted_isNotAnError() {
        TransferResult posted = new TransferResult.Posted(UUID.randomUUID(), "PAY-1", Money.of("60.00", "USD"), false);

        assertThat(TransferResultMapper.toRejection(posted)).isEqualTo(Optional.empty());
        assertThat(posted.isPosted()).isTrue();
    }

    @Test
    void insufficientFunds_is422_andNamesTheMaskedAccount() {
        LedgerPayException ex = rejection(new TransferResult.InsufficientFunds("********1234"));

        assertThat(ex.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(ex.getErrorCode()).isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(ex).hasMessageContaining("********1234");
    }

    @Test
    void accountNotActive_is422() {
        LedgerPayException ex = rejection(new TransferResult.AccountNotActive("********1234", AccountStatus.FROZEN));

        assertThat(ex.getStatus().value()).isEqualTo(422);
        assertThat(ex.getErrorCode()).isEqualTo("ACCOUNT_NOT_ACTIVE");
        assertThat(ex).hasMessageContaining("FROZEN");
    }

    @Test
    void currencyMismatch_is422() {
        LedgerPayException ex = rejection(new TransferResult.CurrencyMismatch("USD", "EUR"));

        assertThat(ex.getStatus().value()).isEqualTo(422);
        assertThat(ex.getErrorCode()).isEqualTo("CURRENCY_MISMATCH");
    }

    @Test
    void sameAccount_is422() {
        assertThat(rejection(new TransferResult.SameAccount()).getErrorCode()).isEqualTo("SAME_ACCOUNT");
    }

    @Test
    void destinationNotFound_is422_becauseTheRequestItselfWasUnderstood() {
        LedgerPayException ex = rejection(new TransferResult.DestinationAccountNotFound());

        assertThat(ex.getStatus().value()).isEqualTo(422);
        assertThat(ex.getErrorCode()).isEqualTo("DESTINATION_ACCOUNT_NOT_FOUND");
    }

    @Test
    @DisplayName("not the owner and no such account give the SAME 404, so account IDs cannot be probed")
    void notOwner_andSourceNotFound_areIndistinguishable() {
        LedgerPayException notOwner = rejection(new TransferResult.NotOwner());
        LedgerPayException notFound = rejection(new TransferResult.SourceAccountNotFound());

        assertThat(notOwner.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(notOwner.getErrorCode()).isEqualTo(notFound.getErrorCode()).isEqualTo("ACCOUNT_NOT_FOUND");
        assertThat(notOwner.getMessage()).isEqualTo(notFound.getMessage());
    }

    @Test
    void onlyPostedCountsAsPosted() {
        assertThat(new TransferResult.SameAccount().isPosted()).isFalse();
    }
}
