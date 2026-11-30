package com.ledgerpay.common.money;


import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueSerializer;

/**
 * Writes a {@link Money} as {@code {"amount": "125.50", "currency": "USD"}}.
 *
 * <p>The amount is a JSON <em>string</em>, not a JSON number. Many clients (JavaScript above all)
 * parse JSON numbers into binary floating point and would turn 0.1 into 0.1000000000000000055.
 * A string reaches the client exactly as we wrote it.
 */
public class MoneySerializer extends ValueSerializer<Money> {

    @Override
    public void serialize(Money money, JsonGenerator generator, SerializationContext context) {
        generator.writeStartObject();
        generator.writeStringProperty("amount", money.amountText());
        generator.writeStringProperty("currency", money.currency().getCurrencyCode());
        generator.writeEndObject();
    }

}
