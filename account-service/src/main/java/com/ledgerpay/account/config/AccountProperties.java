package com.ledgerpay.account.config;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;

/**
 * Business settings of account-service (block {@code ledgerpay.accounts} in application.yml).
 *
 * @param maxPerCustomer      how many accounts one customer may open
 * @param supportedCurrencies ISO 4217 codes customers may choose; each needs a system funding account
 */
@ConfigurationProperties("ledgerpay.accounts")
@Validated
public record AccountProperties(@Min(1) int maxPerCustomer, @NotEmpty List<String> supportedCurrencies) {
}
