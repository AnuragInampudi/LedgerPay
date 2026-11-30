package com.ledgerpay.configserver;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.config.server.EnableConfigServer;

/**
 * Entry point of config-server.
 *
 * <p>{@code @EnableConfigServer} turns this application into a Spring Cloud Config server: it
 * reads the YAML files in {@code config-repo/} and serves them over HTTP. Every other service
 * asks it for its configuration at start-up, e.g. {@code GET /payment-service/docker}.
 *
 * <p>Why: configuration lives in one place, can differ per environment (profile), and some of it
 * can be changed while the services keep running (see {@code /actuator/refresh} in Phase 6).
 */
@SpringBootApplication
@EnableConfigServer
public class ConfigServerApplication {

    public static void main(String[] args) {
        SpringApplication.run(ConfigServerApplication.class, args);
    }
}
