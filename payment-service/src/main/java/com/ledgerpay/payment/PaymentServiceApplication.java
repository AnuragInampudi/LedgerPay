package com.ledgerpay.payment;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Entry point of payment-service: the payment lifecycle, idempotency, limits and recovery.
 *
 * <p>{@code @EnableFeignClients} finds the {@code @FeignClient} interfaces in this package and
 * generates their implementations. {@code @EnableScheduling} switches on the {@code @Scheduled}
 * jobs (outbox publisher, payment verification, idempotency cleanup).
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableFeignClients
@EnableScheduling
public class PaymentServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(PaymentServiceApplication.class, args);
    }
}
