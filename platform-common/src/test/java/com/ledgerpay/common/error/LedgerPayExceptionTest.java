package com.ledgerpay.common.error;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class LedgerPayExceptionTest {

    @Test
    void notFound_defaultCode_is404NotFound() {
        NotFoundException ex = new NotFoundException("Account not found");

        assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(ex.getErrorCode()).isEqualTo("NOT_FOUND");
        assertThat(ex).hasMessage("Account not found");
    }

    @Test
    void notFound_customCode_keepsCode() {
        assertThat(new NotFoundException("ACCOUNT_NOT_FOUND", "x").getErrorCode()).isEqualTo("ACCOUNT_NOT_FOUND");
    }

    @Test
    void conflict_is409() {
        ConflictException ex = new ConflictException("EMAIL_ALREADY_REGISTERED", "E-mail already registered");

        assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(ex.getErrorCode()).isEqualTo("EMAIL_ALREADY_REGISTERED");
    }

    @Test
    void businessRule_is422() {
        BusinessRuleException ex = new BusinessRuleException("INSUFFICIENT_FUNDS", "Insufficient funds");

        assertThat(ex.getStatus().value()).isEqualTo(422);
        assertThat(ex).isInstanceOf(LedgerPayException.class).isInstanceOf(RuntimeException.class);
    }

    @Test
    void constructor_nullErrorCode_isRejected() {
        assertThatThrownBy(() -> new ConflictException(null, "x")).isInstanceOf(NullPointerException.class);
    }
}
