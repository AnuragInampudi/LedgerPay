package com.ledgerpay.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Entry point of api-gateway, the single door into LedgerPay.
 *
 * <p>Clients know one address (port 8080). The gateway
 * <ul>
 *   <li>routes each request to the right service (the routes are in {@code application.yml});</li>
 *   <li>rejects requests without a valid JWT before they reach any service;</li>
 *   <li>gives every request a correlation ID and passes it on;</li>
 *   <li>hides everything under {@code /internal/**};</li>
 *   <li>answers with a clean 503 when a service is down (circuit breaker + fallback).</li>
 * </ul>
 * It contains no business logic and has no database.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class ApiGatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(ApiGatewayApplication.class, args);
    }
}
