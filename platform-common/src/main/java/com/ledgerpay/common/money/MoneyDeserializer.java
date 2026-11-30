package com.ledgerpay.common.money;

import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ValueDeserializer;

/**
 * Reads a {@link Money} from {@code {"amount": "125.50", "currency": "USD"}}.
 *
 * <p>The amount MUST be a JSON string. A JSON number such as {@code 125.5} is rejected, so that a
 * value can never pass through a floating-point type on its way in. Any problem is reported as a
 * Jackson input mismatch, which the API answers with HTTP 400.
 */
public class MoneyDeserializer extends ValueDeserializer<Money> {

    @Override
    public Money deserialize(JsonParser parser, DeserializationContext context) {
        JsonNode node = context.readTree(parser);
        if (!node.isObject()) {
            return context.reportInputMismatch(Money.class, "money must be an object with 'amount' and 'currency'");
        }

        JsonNode amount = node.get("amount");
        JsonNode currency = node.get("currency");
        if (amount == null || !amount.isString()) {
            return context.reportInputMismatch(Money.class, "'amount' is required and must be a string, e.g. \"125.50\"");
        }
        if (currency == null || !currency.isString()) {
            return context.reportInputMismatch(Money.class, "'currency' is required and must be a string, e.g. \"USD\"");
        }

        try {
            return Money.of(amount.stringValue(), currency.stringValue());
        } catch (IllegalArgumentException e) {
            // not a number, or not an ISO 4217 currency code
            return context.reportInputMismatch(Money.class, "'amount' must be a decimal number and 'currency' an ISO 4217 code");
        }
    }
}
