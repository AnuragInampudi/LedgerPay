package com.ledgerpay.notification.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * Settings of notification-service (block {@code ledgerpay.notifications}).
 *
 * @param from                   sender address of every e-mail
 * @param maxRedeliveries        how often the broker delivers a failed message again before the dead-letter queue
 * @param initialRedeliveryDelay pause before the first redelivery; doubled before each further one
 * @param listenerConcurrency    consumers per queue as "min-max"; they grow and shrink with the load
 */
@ConfigurationProperties("ledgerpay.notifications")
@Validated
public record NotificationProperties(
        @NotBlank String from,
        @Min(0) int maxRedeliveries,
        @NotNull Duration initialRedeliveryDelay,
        @NotBlank String listenerConcurrency) {
}
