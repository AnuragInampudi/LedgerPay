package com.ledgerpay.common.logging;

/**
 * Hides personal data before it is written to a log or an event.
 *
 * <p>Logs are read by many people and kept for a long time, so a full account number or e-mail
 * address must never appear in them. Call these methods at the point of logging:
 * {@code log.info("Transfer from {}", Masking.accountNumber(number))}.
 */
public final class Masking {

    private static final int VISIBLE_ACCOUNT_DIGITS = 4;
    private static final String HIDDEN_ACCOUNT = "****";
    private static final String HIDDEN_EMAIL = "***";

    private Masking() {
        // utility class: static methods only, no instances
    }

    /** {@code "123456781234"} becomes {@code "********1234"}. Values of 4 characters or fewer are hidden completely. */
    public static String accountNumber(String accountNumber) {
        if (accountNumber == null || accountNumber.isBlank() || accountNumber.length() <= VISIBLE_ACCOUNT_DIGITS) {
            return HIDDEN_ACCOUNT;
        }
        int hiddenLength = accountNumber.length() - VISIBLE_ACCOUNT_DIGITS;
        return "*".repeat(hiddenLength) + accountNumber.substring(hiddenLength);
    }

    /** {@code "sai@x.com"} becomes {@code "s**@x.com"}. Anything that does not look like an address becomes {@code "***"}. */
    public static String email(String email) {
        if (email == null) {
            return HIDDEN_EMAIL;
        }
        int at = email.indexOf('@');
        boolean hasNameAndDomain = at > 0 && at < email.length() - 1;
        if (!hasNameAndDomain) {
            return HIDDEN_EMAIL;
        }
        return email.charAt(0) + "**" + email.substring(at);
    }
}
