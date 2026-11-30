package com.ledgerpay.payment.domain;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;

/**
 * Computes a fingerprint (SHA-256) of a payment request, stored next to its Idempotency-Key.
 *
 * <p>When a key comes back, the fingerprint tells two cases apart:
 * <ul>
 *   <li>same fingerprint: a genuine retry - answer with the stored response;</li>
 *   <li>different fingerprint: the client reused a key for a DIFFERENT request - refuse (422).</li>
 * </ul>
 *
 * <p>The request is first brought into a <em>canonical</em> form, so that harmless differences
 * do not change the fingerprint: {@code "250"}, {@code "250.0"} and {@code "250.00"} are the same
 * amount, {@code "usd"} is {@code "USD"}, and a description with surrounding spaces is the same
 * description.
 */
public final class RequestHasher {

    private RequestHasher() {
        // static methods only
    }

    public static String hash(UUID sourceAccountId, String destinationAccountNumber, String amount, String currency,
                              String description) {
        String canonical = canonicalJson(sourceAccountId, destinationAccountNumber, amount, currency, description);
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(sha256.digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            // every Java runtime is required to provide SHA-256
            throw new IllegalStateException(e);
        }
    }

    /**
     * Fixed field order and one spelling per value. Each value sits between quotes with quotes
     * and backslashes escaped, so one field can never run into the next ("ab","c" vs "a","bc").
     */
    static String canonicalJson(UUID sourceAccountId, String destinationAccountNumber, String amount, String currency,
                                String description) {
        return "{\"amount\":\"" + new BigDecimal(amount).stripTrailingZeros().toPlainString() + "\""
                + ",\"currency\":\"" + escape(currency.trim().toUpperCase(Locale.ROOT)) + "\""
                + ",\"description\":\"" + escape(description == null ? "" : description.trim()) + "\""
                + ",\"destinationAccountNumber\":\"" + escape(destinationAccountNumber.trim()) + "\""
                + ",\"sourceAccountId\":\"" + sourceAccountId + "\"}";
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
