package com.ledgerpay.common.money;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import tools.jackson.databind.DatabindException;
import tools.jackson.databind.json.JsonMapper;

class MoneyJacksonModuleTest {

    private final JsonMapper mapper = JsonMapper.builder().addModule(new MoneyJacksonModule()).build();

    /** A request body as a service would declare it: a record with a Money component. */
    record Payment(Money total, String description) {
    }

    @Test
    void serialize_writesAmountAsStringAndCurrencyCode() {
        String json = mapper.writeValueAsString(Money.of("125.50", "USD"));

        assertThat(json).isEqualTo("{\"amount\":\"125.50\",\"currency\":\"USD\"}");
    }

    @ParameterizedTest(name = "{0} is written as \"{1}\"")
    @CsvSource({"5, 5.00", "5.5, 5.50", "5.50, 5.50", "1.2345, 1.2345", "1E+3, 1000.00", "-0.1, -0.10"})
    void serialize_padsToTwoDecimalsButNeverTruncates(String amount, String expected) {
        String json = mapper.writeValueAsString(Money.of(amount, "EUR"));

        assertThat(json).contains("\"amount\":\"" + expected + "\"");
    }

    @Test
    void deserialize_stringAmount_readsExactValue() {
        Money money = mapper.readValue("{\"amount\":\"0.10\",\"currency\":\"INR\"}", Money.class);

        assertThat(money).isEqualTo(Money.of("0.10", "INR"));
    }

    @Test
    void roundTrip_moneyInsideARecord_survives() {
        Payment original = new Payment(Money.of("999.99", "USD"), "rent");

        Payment copy = mapper.readValue(mapper.writeValueAsString(original), Payment.class);

        assertThat(copy).isEqualTo(original);
    }

    @Test
    @DisplayName("a JSON number is rejected so the amount can never pass through a double")
    void deserialize_numericAmount_isRejected() {
        assertThatThrownBy(() -> mapper.readValue("{\"amount\":125.5,\"currency\":\"USD\"}", Money.class))
                .isInstanceOf(DatabindException.class)
                .hasMessageContaining("must be a string");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"currency\":\"USD\"}",
        "{\"amount\":\"10.00\"}",
        "{\"amount\":\"10.00\",\"currency\":840}",
        "{\"amount\":\"ten\",\"currency\":\"USD\"}",
        "{\"amount\":\"10.00\",\"currency\":\"DOLLARS\"}",
        "\"10.00 USD\"",
        "[]"
    })
    void deserialize_malformedMoney_isRejected(String json) {
        assertThatThrownBy(() -> mapper.readValue(json, Money.class)).isInstanceOf(DatabindException.class);
    }
}
