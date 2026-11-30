package com.ledgerpay.discovery;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.netflix.eureka.server.EnableEurekaServer;

/**
 * Entry point of discovery-server.
 *
 * <p>{@code @EnableEurekaServer} turns this application into a Eureka registry - the "phone book"
 * of the system. Each service registers itself here at start-up ("I am payment-service, reachable
 * at 172.18.0.7:8083") and then sends a heartbeat every 30 seconds. A service that wants to call
 * another one asks the registry for its current addresses instead of using a hard-coded URL.
 *
 * <p>Dashboard: http://localhost:8761
 */
@SpringBootApplication
@EnableEurekaServer
public class DiscoveryServerApplication {

    public static void main(String[] args) {
        SpringApplication.run(DiscoveryServerApplication.class, args);
    }
}
