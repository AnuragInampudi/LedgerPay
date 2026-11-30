package com.ledgerpay.payment.config;

import java.math.BigDecimal;

import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.cloud.context.config.annotation.RefreshScope;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import com.ledgerpay.payment.domain.LimitProperties;

/**
 * The current payment limits - changeable while the service is running.
 *
 * <p>The demo: edit {@code config-repo/payment-service.yml}, call
 * {@code POST /actuator/refresh} on payment-service, and the next payment is checked against the
 * new limit. No restart, no redeploy.
 *
 * <p>How it works: {@code /actuator/refresh} asks the Config Server again and updates Spring's
 * {@code Environment}. A normal bean would not notice - it read its values once, at start-up.
 * A {@code @RefreshScope} bean is different: Spring hands out a proxy, and after a refresh the
 * real object behind the proxy is thrown away and built again on next use. Our constructor runs
 * again and binds the new values.
 *
 * <p>Why this small class instead of putting {@code @RefreshScope} on the properties record:
 * the proxy is a generated subclass, and a record is final - it cannot be subclassed. So the
 * immutable record is held inside this ordinary class, and everyone asks {@link #current()} each
 * time they need the limits instead of keeping a copy.
 */
@Component
@RefreshScope
public class LimitSettings {

    private final LimitProperties properties;

    public LimitSettings(Environment environment) {
        // Binder is what @ConfigurationProperties uses internally: it maps "ledgerpay.limits.*" onto the record.
        LimitProperties bound = Binder.get(environment)
                .bind("ledgerpay.limits", LimitProperties.class)
                .orElseThrow(() -> new IllegalStateException("ledgerpay.limits.* is not configured"));
        requirePositive(bound.dailyAmount(), "ledgerpay.limits.daily-amount");
        requirePositive(bound.singleTransferMax(), "ledgerpay.limits.single-transfer-max");
        this.properties = bound;
    }

    public LimitProperties current() {
        return properties;
    }

    private static void requirePositive(BigDecimal value, String name) {
        if (value == null || value.signum() <= 0) {
            throw new IllegalStateException(name + " must be a positive amount");
        }
    }
}
