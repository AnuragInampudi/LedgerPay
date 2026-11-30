package com.ledgerpay.common.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class LuhnTest {

    @ParameterizedTest(name = "check digit of {0} is {1}")
    @CsvSource({
        // 7992739871 -> 3 is the worked example used in most descriptions of the algorithm
        "7992739871, 3",
        "411111111111111, 1",
        "12345678123, 6",
        "0, 0",
        "00000000000, 0"
    })
    void checkDigit_knownPayloads(String payload, int expected) {
        assertThat(Luhn.checkDigit(payload)).isEqualTo(expected);
    }

    @Test
    void appendCheckDigit_addsOneDigitAndResultIsValid() {
        String number = Luhn.appendCheckDigit("12345678123");

        assertThat(number).isEqualTo("123456781236").hasSize(12);
        assertThat(Luhn.isValid(number)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"79927398713", "4111111111111111", "123456781236", "0"})
    void isValid_numbersWithCorrectCheckDigit_true(String number) {
        assertThat(Luhn.isValid(number)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"79927398710", "4111111111111112", "123456781234"})
    void isValid_wrongCheckDigit_false(String number) {
        assertThat(Luhn.isValid(number)).isFalse();
    }

    @Test
    @DisplayName("a single mistyped digit is always detected")
    void isValid_anySingleDigitChanged_false() {
        String valid = "123456781236";

        for (int position = 0; position < valid.length(); position++) {
            char original = valid.charAt(position);
            char changed = original == '9' ? '0' : (char) (original + 1);
            String typo = valid.substring(0, position) + changed + valid.substring(position + 1);

            assertThat(Luhn.isValid(typo)).as("typo at position %d: %s", position, typo).isFalse();
        }
    }

    @Test
    @DisplayName("swapping two neighbouring digits is detected (except 09 <-> 90, a known Luhn weakness)")
    void isValid_adjacentDigitsSwapped_false() {
        assertThat(Luhn.isValid("123456781236")).isTrue();
        assertThat(Luhn.isValid("213456781236")).isFalse();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " ", "1234 5678", "12a4", "-123", "١٢٣"})
    void isValid_notOnlyAsciiDigits_false(String number) {
        assertThat(Luhn.isValid(number)).isFalse();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "12a4", "1 2"})
    void checkDigit_notOnlyAsciiDigits_throws(String payload) {
        assertThatThrownBy(() -> Luhn.checkDigit(payload)).isInstanceOf(IllegalArgumentException.class);
    }
}
