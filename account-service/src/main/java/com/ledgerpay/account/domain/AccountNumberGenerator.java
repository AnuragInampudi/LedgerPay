package com.ledgerpay.account.domain;

import java.util.random.RandomGenerator;

import com.ledgerpay.common.util.Luhn;

/**
 * Creates 12-digit account numbers: 11 random digits plus a Luhn check digit.
 *
 * <p>The source of randomness is passed in. Production uses a SecureRandom; a test passes a
 * seeded Random and gets the same numbers every run.
 *
 * <p>Uniqueness is NOT guaranteed here - two random numbers can collide. The unique constraint
 * on ACCOUNTS.ACCOUNT_NUMBER is what guarantees it; the service retries on a collision.
 */
public class AccountNumberGenerator {

    private static final int PAYLOAD_LENGTH = 11;

    private final RandomGenerator random;

    public AccountNumberGenerator(RandomGenerator random) {
        this.random = random;
    }

    public String next() {
        StringBuilder payload = new StringBuilder(PAYLOAD_LENGTH);
        // First digit 1-8: no leading zero, and 9 is reserved for system accounts.
        payload.append(1 + random.nextInt(8));
        for (int i = 1; i < PAYLOAD_LENGTH; i++) {
            payload.append(random.nextInt(10));
        }
        return Luhn.appendCheckDigit(payload.toString());
    }
}
