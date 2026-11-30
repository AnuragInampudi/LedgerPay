package com.ledgerpay.common.logging;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class MaskingTest {

    @Test
    void accountNumber_twelveDigits_showsOnlyLastFour() {
        assertThat(Masking.accountNumber("123456781234")).isEqualTo("********1234");
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({"12345, *2345", "1234567890123456, ************3456"})
    void accountNumber_otherLengths_keepsLengthAndLastFour(String input, String expected) {
        assertThat(Masking.accountNumber(input)).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "123", "1234"})
    void accountNumber_fourCharactersOrFewer_isFullyHidden(String input) {
        // Showing "the last four" of a four-character value would show all of it.
        assertThat(Masking.accountNumber(input)).isEqualTo("****");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  "})
    void accountNumber_nullOrBlank_returnsPlaceholder(String input) {
        assertThat(Masking.accountNumber(input)).isEqualTo("****");
    }

    @Test
    void email_normalAddress_showsFirstLetterAndDomain() {
        assertThat(Masking.email("sai@x.com")).isEqualTo("s**@x.com");
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({
        "a@example.com, a**@example.com",
        "first.last@example.co.uk, f**@example.co.uk",
        // the mask has a fixed length so the length of the name is not revealed either
        "averyveryverylongname@x.com, a**@x.com"
    })
    void email_variousAddresses(String input, String expected) {
        assertThat(Masking.email(input)).isEqualTo(expected);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  ", "not-an-email", "@x.com", "sai@"})
    void email_nullBlankOrMalformed_returnsPlaceholder(String input) {
        // Never echo back text we could not recognise: it may still be personal data.
        assertThat(Masking.email(input)).isEqualTo("***");
    }
}
