package com.ledgerpay.account;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Entry point of account-service: accounts and the double-entry ledger.
 *
 * <p>{@code @ConfigurationPropertiesScan} finds the {@code @ConfigurationProperties} records in
 * this package and registers them as beans.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class AccountServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(AccountServiceApplication.class, args);
    }
}
