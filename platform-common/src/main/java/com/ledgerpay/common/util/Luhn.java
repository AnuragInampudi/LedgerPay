package com.ledgerpay.common.util;

/**
 * The Luhn ("mod 10") check-digit algorithm, used by card and account numbers to catch typing
 * mistakes. It detects every single wrong digit and almost every swap of two neighbouring digits.
 * It is NOT security: anyone can compute a valid check digit.
 *
 * <p>How it works, reading the digits from right to left:
 * <ol>
 *   <li>double every second digit;</li>
 *   <li>if doubling gives a two-digit number, add its digits (same as subtracting 9);</li>
 *   <li>add everything up - the number is valid when the total is a multiple of 10.</li>
 * </ol>
 */
public final class Luhn {

    private Luhn() {
        // utility class: static methods only, no instances
    }

    /**
     * Computes the digit that must be appended to {@code payload} to make it Luhn-valid.
     *
     * @param payload the digits WITHOUT a check digit
     * @throws IllegalArgumentException if payload is null, empty or contains a non-digit
     */
    public static int checkDigit(String payload) {
        if (!isAsciiDigits(payload)) {
            throw new IllegalArgumentException("payload must contain only the digits 0-9");
        }
        // The check digit will sit to the right of the payload, so the last payload digit
        // becomes the "second from the right" and is the first one to be doubled.
        int sum = weightedSum(payload, true);
        return (10 - sum % 10) % 10;
    }

    /** Returns {@code payload} followed by its check digit. */
    public static String appendCheckDigit(String payload) {
        return payload + checkDigit(payload);
    }

    /** True when {@code number} (including its check digit) passes the Luhn test. Never throws. */
    public static boolean isValid(String number) {
        if (!isAsciiDigits(number)) {
            return false;
        }
        // Here the rightmost digit IS the check digit, so it is not doubled.
        return weightedSum(number, false) % 10 == 0;
    }

    private static int weightedSum(String digits, boolean doubleRightmost) {
        int sum = 0;
        boolean doubleThisDigit = doubleRightmost;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int digit = digits.charAt(i) - '0';
            if (doubleThisDigit) {
                digit *= 2;
                if (digit > 9) {
                    digit -= 9; // e.g. 7 * 2 = 14, and 1 + 4 = 5 = 14 - 9
                }
            }
            sum += digit;
            doubleThisDigit = !doubleThisDigit;
        }
        return sum;
    }

    /**
     * Deliberately not {@code Character.isDigit}: that also accepts digits of other scripts
     * (for example Arabic-Indic), which are not valid in an account number.
     */
    private static boolean isAsciiDigits(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }
}
