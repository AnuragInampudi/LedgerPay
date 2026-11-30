package com.ledgerpay.auth.domain;

import java.util.ArrayList;
import java.util.List;

/**
 * The password rules of LedgerPay: at least 12 characters with an upper-case letter, a
 * lower-case letter and a digit.
 *
 * <p>Plain Java with no framework, so the rule has one home and a fast unit test. The Bean
 * Validation annotation {@code @StrongPassword} is only a thin adapter that calls this class.
 */
public final class PasswordPolicy {

    public static final int MINIMUM_LENGTH = 12;

    private PasswordPolicy() {
        // static methods only
    }

    public static boolean isSatisfiedBy(String password) {
        return violations(password).isEmpty();
    }

    /** Returns what is missing, in a fixed order; an empty list means the password is acceptable. */
    public static List<String> violations(String password) {
        String candidate = password == null ? "" : password;
        List<String> missing = new ArrayList<>();
        if (candidate.length() < MINIMUM_LENGTH) {
            missing.add("at least " + MINIMUM_LENGTH + " characters");
        }
        // chars() is a stream of the characters; noneMatch is true when no character passes the test
        if (candidate.chars().noneMatch(Character::isUpperCase)) {
            missing.add("an upper-case letter");
        }
        if (candidate.chars().noneMatch(Character::isLowerCase)) {
            missing.add("a lower-case letter");
        }
        if (candidate.chars().noneMatch(Character::isDigit)) {
            missing.add("a digit");
        }
        return List.copyOf(missing);
    }
}
