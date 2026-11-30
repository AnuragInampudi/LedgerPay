package com.ledgerpay.auth.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class PasswordPolicyTest {

    @ParameterizedTest
    @ValueSource(strings = {
        "Abcdefghijk1",          // exactly 12 characters
        "CorrectHorse9Battery",
        "Tr0ub4dor&3-xyz",
        "ALLUPPERbutone1"
    })
    void acceptablePasswords_haveNoViolations(String password) {
        assertThat(PasswordPolicy.violations(password)).isEmpty();
        assertThat(PasswordPolicy.isSatisfiedBy(password)).isTrue();
    }

    @ParameterizedTest(name = "\"{0}\" is rejected because it needs {1}")
    @CsvSource({
        "Abcdefghij1,   at least 12 characters",
        "abcdefghijk1,  an upper-case letter",
        "ABCDEFGHIJK1,  a lower-case letter",
        "Abcdefghijkl,  a digit"
    })
    void weakPasswords_reportTheMissingRule(String password, String expectedViolation) {
        assertThat(PasswordPolicy.violations(password)).containsExactly(expectedViolation);
        assertThat(PasswordPolicy.isSatisfiedBy(password)).isFalse();
    }

    @Test
    void severalProblems_areAllReported() {
        assertThat(PasswordPolicy.violations("abc"))
                .containsExactly("at least 12 characters", "an upper-case letter", "a digit");
    }

    @ParameterizedTest
    @NullAndEmptySource
    void nullOrEmpty_violatesEveryRule(String password) {
        assertThat(PasswordPolicy.violations(password)).hasSize(4);
    }
}
