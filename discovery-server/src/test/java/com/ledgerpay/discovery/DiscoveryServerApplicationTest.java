package com.ledgerpay.discovery;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;

/**
 * Starts the Eureka server on a random free port and calls it over real HTTP.
 *
 * <p>MockMvc cannot be used here: Eureka's REST API ({@code /eureka/**}) is served by a Jersey
 * servlet filter, not by Spring MVC controllers, and MockMvc only knows the latter.
 *
 * <p>The Config Server is switched off ({@code spring.cloud.config.enabled=false}) so the test
 * needs nothing else to be running.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "spring.cloud.config.enabled=false")
class DiscoveryServerApplicationTest {

    private final HttpClient http = HttpClient.newHttpClient();

    /** Spring Boot publishes the port it actually chose under this property name. */
    @Value("${local.server.port}")
    private int port;

    private HttpResponse<String> get(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Accept", "application/json")
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void contextLoads_andReadinessIsUp() throws Exception {
        HttpResponse<String> response = get("/actuator/health/readiness");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"status\":\"UP\"");
    }

    @Test
    @DisplayName("the registry API answers; nobody has registered yet")
    void registryApi_answersWithAnApplicationList() throws Exception {
        HttpResponse<String> response = get("/eureka/apps");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"applications\"");
    }

    @Test
    @DisplayName("this server is the registry, so it must not try to register with itself")
    void doesNotRegisterItself() throws Exception {
        HttpResponse<String> response = get("/eureka/apps/DISCOVERY-SERVER");

        assertThat(response.statusCode()).isEqualTo(404);
    }
}
