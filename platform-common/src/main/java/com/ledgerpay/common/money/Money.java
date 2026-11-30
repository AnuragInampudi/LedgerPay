package com.ledgerpay.common.money;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Currency;
import java.util.Objects;

/**
 * An amount of money in one currency. Immutable value object.
 *
 * <p>Rules this class enforces for the whole platform:
 * <ul>
 *   <li>The amount is a {@link BigDecimal}, never a {@code double}: binary floating point cannot
 *       represent 0.1 exactly, so {@code 0.1 + 0.2} is not {@code 0.3}.</li>
 *   <li>Amounts in different currencies cannot be mixed ({@link CurrencyMismatchException}).</li>
 *   <li>Two amounts are equal when they are the same <em>number</em>: 10.0 USD equals 10.00 USD.</li>
 * </ul>
 *
 * <p>Every operation returns a new {@code Money}; the original objects never change, so a
 * {@code Money} can be shared between threads safely.
 */
public record Money(BigDecimal amount, Currency currency) {

    /** Compact constructor: runs before the fields are assigned, for every way of creating a Money. */
    public Money {
        Objects.requireNonNull(amount, "amount must not be null");
        Objects.requireNonNull(currency, "currency must not be null");
    }

    /**
     * Creates money from text, e.g. {@code Money.of("125.50", "USD")}.
     *
     * @throws IllegalArgumentException if the amount is not a number or the currency code is unknown
     *         ({@link NumberFormatException} is a subclass of it)
     */
    public static Money of(String amount, String currencyCode) {
        return new Money(new BigDecimal(amount), Currency.getInstance(currencyCode));
    }

    public static Money zero(Currency currency) {
        return new Money(BigDecimal.ZERO, currency);
    }

    public Money plus(Money other) {
        requireSameCurrency(other);
        return new Money(amount.add(other.amount), currency);
    }

    public Money minus(Money other) {
        requireSameCurrency(other);
        return new Money(amount.subtract(other.amount), currency);
    }

    public Money negate() {
        return new Money(amount.negate(), currency);
    }

    public boolean isNegative() {
        return amount.signum() < 0;
    }

    public boolean isZero() {
        return amount.signum() == 0;
    }

    /**
     * The amount as text for JSON, events and requests to other services: plain notation, at least two
     * decimals, no superfluous zeros. 250 and 250.0000 both become "250.00"; 1.2345 stays "1.2345".
     * (A value read back from an Oracle NUMBER column has lost its trailing zeros, so the scale of
     * the BigDecimal cannot be relied on for display.)
     */
    public String amountText() {
        BigDecimal normalised = amount.stripTrailingZeros();
        BigDecimal padded = normalised.scale() < 2 ? normalised.setScale(2) : normalised;
        // toPlainString, not toString: toString may produce scientific notation such as "1E+3"
        return padded.toPlainString();
    }

    public boolean isGreaterThan(Money other) {
        requireSameCurrency(other);
        return amount.compareTo(other.amount) > 0;
    }

    /**
     * Number of digits after the decimal point that actually matter: 125.50 has 1, 100.00 has 0.
     * Used to reject API amounts with more than 2 decimal places.
     */
    public int decimalPlaces() {
        // stripTrailingZeros can give a negative scale (1000 becomes 1E+3, scale -3), hence max(0, ...)
        return Math.max(0, amount.stripTrailingZeros().scale());
    }

    /**
     * Rounds with {@link RoundingMode#HALF_EVEN} ("banker's rounding"): a tie goes to the even
     * neighbour (0.125 becomes 0.12, 0.135 becomes 0.14), so rounding errors do not pile up in one
     * direction over many operations.
     */
    public Money rounded(int scale) {
        return new Money(amount.setScale(scale, RoundingMode.HALF_EVEN), currency);
    }

    private void requireSameCurrency(Money other) {
        if (!currency.equals(other.currency)) {
            throw new CurrencyMismatchException(currency, other.currency);
        }
    }

    /**
     * The equals() a record generates would call {@code BigDecimal.equals}, which also compares the
     * scale and therefore says 10.0 is different from 10.00. Money compares the numeric value instead.
     */
    @Override
    public boolean equals(Object other) {
        return other instanceof Money that
                && amount.compareTo(that.amount) == 0
                && currency.equals(that.currency);
    }

    /**
     * Must agree with equals(): equal objects need equal hash codes, otherwise HashMap and HashSet
     * break. 10.0 and 10.00 have different BigDecimal hash codes, so the trailing zeros are removed first.
     */
    @Override
    public int hashCode() {
        return Objects.hash(amount.stripTrailingZeros(), currency);
    }

    @Override
    public String toString() {
        return amount.toPlainString() + " " + currency.getCurrencyCode();
    }
}
