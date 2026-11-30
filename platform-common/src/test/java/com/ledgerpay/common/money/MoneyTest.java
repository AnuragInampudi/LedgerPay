package com.ledgerpay.common.money;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class MoneyTest {

    private static final Currency USD = Currency.getInstance("USD");
    private static final Currency EUR = Currency.getInstance("EUR");

    @Nested
    @DisplayName("creation")
    class Creation {

        @Test
        void of_stringAmountAndCurrencyCode_createsMoney() {
            Money money = Money.of("125.50", "USD");

            assertThat(money.amount()).isEqualByComparingTo("125.50");
            assertThat(money.currency()).isEqualTo(USD);
        }

        @Test
        void zero_givenCurrency_hasZeroAmount() {
            Money zero = Money.zero(USD);

            assertThat(zero.isZero()).isTrue();
            assertThat(zero.currency()).isEqualTo(USD);
        }

        @Test
        void constructor_nullAmount_isRejected() {
            assertThatThrownBy(() -> new Money(null, USD))
                    .isInstanceOf(NullPointerException.class)
                    .hasMessageContaining("amount");
        }

        @Test
        void constructor_nullCurrency_isRejected() {
            assertThatThrownBy(() -> new Money(BigDecimal.ONE, null))
                    .isInstanceOf(NullPointerException.class)
                    .hasMessageContaining("currency");
        }

        @Test
        void of_textThatIsNotANumber_isRejected() {
            assertThatThrownBy(() -> Money.of("ten", "USD"))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void of_unknownCurrencyCode_isRejected() {
            assertThatThrownBy(() -> Money.of("10.00", "XXL"))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Nested
    @DisplayName("equality")
    class Equality {

        @Test
        @DisplayName("10.0 USD equals 10.00 USD although the BigDecimal scales differ")
        void equals_sameValueDifferentScale_isEqual() {
            Money oneDecimal = Money.of("10.0", "USD");
            Money twoDecimals = Money.of("10.00", "USD");

            // Proves why we cannot rely on BigDecimal.equals: it says these two are different.
            assertThat(new BigDecimal("10.0")).isNotEqualTo(new BigDecimal("10.00"));

            assertThat(oneDecimal).isEqualTo(twoDecimals);
        }

        @Test
        @DisplayName("equal Money objects have equal hash codes (the equals/hashCode contract)")
        void hashCode_sameValueDifferentScale_isSame() {
            Money oneDecimal = Money.of("10.0", "USD");
            Money twoDecimals = Money.of("10.00", "USD");

            assertThat(oneDecimal).hasSameHashCodeAs(twoDecimals);

            // The practical consequence: a HashSet treats them as one element.
            Set<Money> set = new HashSet<>();
            set.add(oneDecimal);
            set.add(twoDecimals);
            assertThat(set).hasSize(1);
        }

        @Test
        void equals_differentAmount_isNotEqual() {
            assertThat(Money.of("10.00", "USD")).isNotEqualTo(Money.of("10.01", "USD"));
        }

        @Test
        void equals_sameAmountDifferentCurrency_isNotEqual() {
            assertThat(Money.of("10.00", "USD")).isNotEqualTo(Money.of("10.00", "EUR"));
        }

        @Test
        void equals_nullOrOtherType_isNotEqual() {
            Money money = Money.of("10.00", "USD");

            assertThat(money).isNotEqualTo(null);
            assertThat(money).isNotEqualTo("10.00 USD");
        }
    }

    @Nested
    @DisplayName("arithmetic")
    class Arithmetic {

        @Test
        @DisplayName("0.10 + 0.20 is exactly 0.30 (with double it would be 0.30000000000000004)")
        void plus_decimalFractions_isExact() {
            Money sum = Money.of("0.10", "USD").plus(Money.of("0.20", "USD"));

            assertThat(sum).isEqualTo(Money.of("0.30", "USD"));
        }

        @Test
        void minus_smallerAmount_returnsDifference() {
            Money result = Money.of("100.00", "USD").minus(Money.of("30.25", "USD"));

            assertThat(result).isEqualTo(Money.of("69.75", "USD"));
        }

        @Test
        void minus_largerAmount_returnsNegativeMoney() {
            Money result = Money.of("10.00", "USD").minus(Money.of("25.00", "USD"));

            assertThat(result).isEqualTo(Money.of("-15.00", "USD"));
            assertThat(result.isNegative()).isTrue();
        }

        @Test
        void negate_positiveAmount_flipsSign() {
            assertThat(Money.of("5.00", "USD").negate()).isEqualTo(Money.of("-5.00", "USD"));
        }

        @Test
        void plus_doesNotChangeTheOriginalObjects() {
            Money original = Money.of("10.00", "USD");

            original.plus(Money.of("5.00", "USD"));

            assertThat(original).isEqualTo(Money.of("10.00", "USD"));
        }

        @Test
        void plus_differentCurrency_throwsCurrencyMismatch() {
            Money dollars = Money.of("10.00", "USD");
            Money euros = Money.of("10.00", "EUR");

            assertThatThrownBy(() -> dollars.plus(euros))
                    .isInstanceOf(CurrencyMismatchException.class)
                    .hasMessageContaining("USD")
                    .hasMessageContaining("EUR");
        }

        @Test
        void minus_differentCurrency_throwsCurrencyMismatch() {
            assertThatThrownBy(() -> Money.of("10.00", "USD").minus(Money.zero(EUR)))
                    .isInstanceOf(CurrencyMismatchException.class);
        }
    }

    @Nested
    @DisplayName("comparison")
    class Comparison {

        @ParameterizedTest(name = "{0} is negative: {1}")
        @CsvSource({"-0.01, true", "0.00, false", "0.01, false"})
        void isNegative_variousAmounts(String amount, boolean expected) {
            assertThat(Money.of(amount, "USD").isNegative()).isEqualTo(expected);
        }

        @ParameterizedTest(name = "{0} is zero: {1}")
        @CsvSource({"0, true", "0.00, true", "0.01, false", "-0.01, false"})
        void isZero_variousAmounts(String amount, boolean expected) {
            assertThat(Money.of(amount, "USD").isZero()).isEqualTo(expected);
        }

        @ParameterizedTest(name = "{0} > {1}: {2}")
        @CsvSource({"10.01, 10.00, true", "10.00, 10.00, false", "10.0, 10.00, false", "9.99, 10.00, false"})
        void isGreaterThan_variousAmounts(String left, String right, boolean expected) {
            assertThat(Money.of(left, "USD").isGreaterThan(Money.of(right, "USD"))).isEqualTo(expected);
        }

        @Test
        void isGreaterThan_differentCurrency_throwsCurrencyMismatch() {
            assertThatThrownBy(() -> Money.of("10.00", "USD").isGreaterThan(Money.of("1.00", "EUR")))
                    .isInstanceOf(CurrencyMismatchException.class);
        }
    }

    @Nested
    @DisplayName("scale and rounding")
    class ScaleAndRounding {

        @ParameterizedTest(name = "{0} has {1} decimal place(s)")
        @CsvSource({"125, 0", "125.5, 1", "125.50, 1", "125.55, 2", "125.555, 3", "100.00, 0", "1E+3, 0"})
        void decimalPlaces_ignoresTrailingZeros(String amount, int expected) {
            assertThat(Money.of(amount, "USD").decimalPlaces()).isEqualTo(expected);
        }

        @ParameterizedTest(name = "{0} rounded to 2 places is {1}")
        @CsvSource({
            // HALF_EVEN ("banker's rounding"): a tie goes to the EVEN neighbour
            "0.125, 0.12",
            "0.135, 0.14",
            "0.145, 0.14",
            "0.155, 0.16",
            // not a tie: normal rounding
            "0.1251, 0.13",
            "0.1249, 0.12"
        })
        void rounded_usesHalfEven(String amount, String expected) {
            assertThat(Money.of(amount, "USD").rounded(2)).isEqualTo(Money.of(expected, "USD"));
        }

        @ParameterizedTest(name = "{0} is shown as {1}")
        @CsvSource({"250, 250.00", "250.0000, 250.00", "250.5, 250.50", "1.2345, 1.2345", "1E+3, 1000.00", "-0.1, -0.10", "0, 0.00"})
        void amountText_hasAtLeastTwoDecimalsAndNoSuperfluousZeros(String amount, String expected) {
            assertThat(Money.of(amount, "USD").amountText()).isEqualTo(expected);
        }

        @Test
        void toString_showsPlainAmountAndCurrency() {
            assertThat(Money.of("125.50", "USD")).hasToString("125.50 USD");
        }
    }
}
