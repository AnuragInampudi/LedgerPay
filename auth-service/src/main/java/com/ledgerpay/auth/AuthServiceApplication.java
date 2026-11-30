package com.ledgerpay.auth;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Entry point of auth-service: users, login, RS256 JWT issuing, JWKS and service tokens.
 *
 * <p>{@code @ConfigurationPropertiesScan} finds the {@code @ConfigurationProperties} records in
 * this package (see {@code AuthProperties}) and registers them as beans.
 * {@code @EnableScheduling} switches on {@code @Scheduled} methods (the outbox publisher).
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class AuthServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(AuthServiceApplication.class, args);
    }
}
