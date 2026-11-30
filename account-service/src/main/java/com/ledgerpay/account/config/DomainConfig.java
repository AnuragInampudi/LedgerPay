package com.ledgerpay.account.config;

import java.security.SecureRandom;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.ledgerpay.account.domain.AccountNumberGenerator;

/** Turns framework-free domain classes into Spring beans. The domain itself has no Spring annotations. */
@Configuration
public class DomainConfig {

    /** SecureRandom: account numbers should not be predictable from earlier ones. */
    @Bean
    AccountNumberGenerator accountNumberGenerator() {
        return new AccountNumberGenerator(new SecureRandom());
    }
}
