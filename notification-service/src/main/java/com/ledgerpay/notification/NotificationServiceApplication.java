package com.ledgerpay.notification;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Entry point of notification-service: consumes events from JMS, sends e-mails, keeps a history.
 *
 * <p>It is the "asynchronous" end of the system. payment-service does not call it and does not
 * wait for it; it only leaves an event on a queue. If this service is down, payments still work
 * and the e-mails go out when it is back.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class NotificationServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(NotificationServiceApplication.class, args);
    }
}
