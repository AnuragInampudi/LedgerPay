package com.ledgerpay.common.money;

import tools.jackson.databind.module.SimpleModule;

/**
 * A Jackson module is a bundle of serializers and deserializers. Spring Boot registers every module
 * bean with the application's {@code JsonMapper}, so declaring this class as a bean (see
 * {@code PlatformCommonAutoConfiguration}) is all a service needs to read and write {@link Money}.
 */
public class MoneyJacksonModule extends SimpleModule {

    public MoneyJacksonModule() {
        super("ledgerpay-money");
        addSerializer(Money.class, new MoneySerializer());
        addDeserializer(Money.class, new MoneyDeserializer());
    }
}
