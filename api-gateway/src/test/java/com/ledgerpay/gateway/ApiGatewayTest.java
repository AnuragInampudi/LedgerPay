package com.ledgerpay.gateway;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JCircuitBreakerFactory;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.http.Fault;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Starts the real gateway on a random port and calls it over real HTTP.
 *
 * <p>The backend services are played by one <strong>WireMock</strong> server: an HTTP server
 * inside the test that answers the way we tell it to ("stub") and remembers every request it
 * received ("verify"). Every route is pointed at it by URL, so no Eureka is needed. WireMock also
 * serves the JWKS document, so the gateway verifies tokens exactly as it does in production -
 * only the key belongs to this test.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class ApiGatewayTest {

    private static final WireMockServer BACKEND = new WireMockServer(options().dynamicPort());
    private static final TestTokens TOKENS = new TestTokens();

    static {
        BACKEND.start();
    }

    @DynamicPropertySource
    static void pointRoutesAtWireMock(DynamicPropertyRegistry registry) {
        registry.add("ledgerpay.gateway.targets.auth-service", BACKEND::baseUrl);
        registry.add("ledgerpay.gateway.targets.account-service", BACKEND::baseUrl);
        registry.add("ledgerpay.gateway.targets.payment-service", BACKEND::baseUrl);
        registry.add("ledgerpay.gateway.targets.batch-service", BACKEND::baseUrl);
        // port 1 is never open: this "service" is down
        registry.add("ledgerpay.gateway.targets.notification-service", () -> "http://localhost:1");
        registry.add("ledgerpay.security.resource-server.jwk-set-uri", () -> BACKEND.baseUrl() + "/.well-known/jwks.json");
    }

    private final HttpClient http = HttpClient.newHttpClient();
    private final JsonMapper json = JsonMapper.builder().build();

    @Value("${local.server.port}")
    private int port;

    @Autowired
    private Resilience4JCircuitBreakerFactory circuitBreakerFactory;

    @BeforeEach
    void resetBackend() {
        BACKEND.resetAll(); // forget stubs and recorded requests of the previous test
        BACKEND.stubFor(get(urlEqualTo("/.well-known/jwks.json"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody(TOKENS.jwksJson())));
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
    }

    private HttpResponse<String> send(HttpRequest.Builder builder) throws Exception {
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpRequest.Builder withToken(HttpRequest.Builder builder, String token) {
        return builder.header("Authorization", "Bearer " + token);
    }

    private JsonNode problem(HttpResponse<String> response) {
        assertThat(response.headers().firstValue("Content-Type").orElse("")).startsWith("application/problem+json");
        return json.readTree(response.body());
    }

    @Nested
    @DisplayName("public routes")
    class PublicRoutes {

        @Test
        void login_isRoutedToAuthServiceWithoutAToken() throws Exception {
            BACKEND.stubFor(post(urlEqualTo("/api/v1/auth/login"))
                    .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                            .withBody("{\"accessToken\":\"abc\",\"tokenType\":\"Bearer\",\"expiresIn\":900}")));

            HttpResponse<String> response = send(request("/api/v1/auth/login")
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"email\":\"sai@example.com\",\"password\":\"x\"}")));

            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.body()).contains("\"accessToken\":\"abc\"");
            // the body reached the backend unchanged
            BACKEND.verify(postRequestedFor(urlEqualTo("/api/v1/auth/login"))
                    .withRequestBody(equalTo("{\"email\":\"sai@example.com\",\"password\":\"x\"}")));
        }

        @Test
        void jwks_isPublic() throws Exception {
            HttpResponse<String> response = send(request("/.well-known/jwks.json").GET());

            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.body()).contains("\"kty\":\"RSA\"");
        }

        @Test
        void health_isPublic() throws Exception {
            HttpResponse<String> response = send(request("/actuator/health").GET());

            assertThat(response.statusCode()).isEqualTo(200);
        }

        @Test
        @DisplayName("a business error from a service passes through untouched (no fallback)")
        void backendError_isPassedThrough() throws Exception {
            BACKEND.stubFor(post(urlEqualTo("/api/v1/auth/login"))
                    .willReturn(aResponse().withStatus(401).withHeader("Content-Type", "application/problem+json")
                            .withBody("{\"status\":401,\"errorCode\":\"INVALID_CREDENTIALS\"}")));

            HttpResponse<String> response = send(request("/api/v1/auth/login")
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{}")));

            assertThat(response.statusCode()).isEqualTo(401);
            assertThat(response.body()).contains("INVALID_CREDENTIALS");
        }
    }

    @Nested
    @DisplayName("protected routes")
    class ProtectedRoutes {

        @BeforeEach
        void accountsAnswer() {
            BACKEND.stubFor(get(urlPathEqualTo("/api/v1/accounts"))
                    .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json").withBody("[]")));
        }

        @Test
        void withoutToken_returns401_andTheServiceIsNeverCalled() throws Exception {
            HttpResponse<String> response = send(request("/api/v1/accounts").GET());

            assertThat(response.statusCode()).isEqualTo(401);
            assertThat(problem(response).get("errorCode").stringValue()).isEqualTo("UNAUTHENTICATED");
            BACKEND.verify(0, getRequestedFor(urlPathEqualTo("/api/v1/accounts")));
        }

        @Test
        void withValidToken_isRouted_andTheTokenIsForwarded() throws Exception {
            String token = TOKENS.customer();

            HttpResponse<String> response = send(withToken(request("/api/v1/accounts?page=0"), token).GET());

            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.body()).isEqualTo("[]");
            // the service needs the token too: it verifies it again and reads the user ID from it
            BACKEND.verify(getRequestedFor(urlEqualTo("/api/v1/accounts?page=0"))
                    .withHeader("Authorization", equalTo("Bearer " + token)));
        }

        @Test
        void expiredToken_returns401() throws Exception {
            assertThat(send(withToken(request("/api/v1/accounts"), TOKENS.expired()).GET()).statusCode()).isEqualTo(401);
        }

        @Test
        @DisplayName("a token signed with another key is rejected although it names our key ID")
        void forgedToken_returns401() throws Exception {
            assertThat(send(withToken(request("/api/v1/accounts"), TOKENS.forged()).GET()).statusCode()).isEqualTo(401);
        }

        @Test
        void tokenForAnotherAudience_returns401() throws Exception {
            assertThat(send(withToken(request("/api/v1/accounts"), TOKENS.forAnotherAudience()).GET()).statusCode())
                    .isEqualTo(401);
        }

        @Test
        void garbageToken_returns401() throws Exception {
            assertThat(send(withToken(request("/api/v1/accounts"), "not.a.jwt").GET()).statusCode()).isEqualTo(401);
            BACKEND.verify(0, getRequestedFor(urlPathEqualTo("/api/v1/accounts")));
        }

        @Test
        void unknownPath_withToken_returns404() throws Exception {
            HttpResponse<String> response = send(withToken(request("/api/v1/does-not-exist"), TOKENS.customer()).GET());

            assertThat(response.statusCode()).isEqualTo(404);
            assertThat(problem(response).get("errorCode").stringValue()).isEqualTo("NOT_FOUND");
        }
    }

    @Nested
    @DisplayName("admin routes")
    class AdminRoutes {

        @BeforeEach
        void jobsAnswer() {
            BACKEND.stubFor(post(urlPathMatching("/api/v1/admin/jobs/.*"))
                    .willReturn(aResponse().withStatus(202).withHeader("Content-Type", "application/json")
                            .withBody("{\"executionId\":1}")));
        }

        @Test
        void customerToken_returns403_andTheServiceIsNeverCalled() throws Exception {
            HttpResponse<String> response = send(withToken(request("/api/v1/admin/jobs/dailyReconciliationJob/runs"),
                    TOKENS.customer()).POST(HttpRequest.BodyPublishers.noBody()));

            assertThat(response.statusCode()).isEqualTo(403);
            assertThat(problem(response).get("errorCode").stringValue()).isEqualTo("ACCESS_DENIED");
            BACKEND.verify(0, anyRequestedFor(urlPathMatching("/api/v1/admin/.*")));
        }

        @Test
        void adminToken_isRoutedToBatchService() throws Exception {
            HttpResponse<String> response = send(withToken(request("/api/v1/admin/jobs/dailyReconciliationJob/runs"),
                    TOKENS.admin()).POST(HttpRequest.BodyPublishers.noBody()));

            assertThat(response.statusCode()).isEqualTo(202);
            BACKEND.verify(postRequestedFor(urlEqualTo("/api/v1/admin/jobs/dailyReconciliationJob/runs")));
        }
    }

    @Nested
    @DisplayName("paths that are never exposed")
    class BlockedPaths {

        @BeforeEach
        void backendWouldAnswerAnything() {
            BACKEND.stubFor(any(urlPathMatching("/internal/.*")).willReturn(aResponse().withStatus(200)));
            BACKEND.stubFor(any(urlEqualTo("/api/v1/auth/service-token")).willReturn(aResponse().withStatus(200)));
        }

        @Test
        void internal_withoutToken_returns404() throws Exception {
            HttpResponse<String> response = send(request("/internal/v1/transfers")
                    .POST(HttpRequest.BodyPublishers.ofString("{}")));

            assertThat(response.statusCode()).isEqualTo(404);
            assertThat(problem(response).get("errorCode").stringValue()).isEqualTo("NOT_FOUND");
        }

        @Test
        @DisplayName("/internal is 404 even for an administrator")
        void internal_withAdminToken_returns404() throws Exception {
            HttpResponse<String> response = send(withToken(request("/internal/v1/transfers/some-reference"), TOKENS.admin()).GET());

            assertThat(response.statusCode()).isEqualTo(404);
        }

        @Test
        void serviceTokenEndpoint_returns404() throws Exception {
            HttpResponse<String> response = send(request("/api/v1/auth/service-token")
                    .header("Authorization", "Basic cGF5bWVudC1zZXJ2aWNlOnNlY3JldA==")
                    .POST(HttpRequest.BodyPublishers.noBody()));

            assertThat(response.statusCode()).isEqualTo(404);
        }

        @Test
        void noBlockedRequestEverReachesABackend() throws Exception {
            send(request("/internal/v1/transfers").POST(HttpRequest.BodyPublishers.ofString("{}")));
            send(withToken(request("/internal/v1/accounts/x/owner"), TOKENS.admin()).GET());
            send(request("/api/v1/auth/service-token").POST(HttpRequest.BodyPublishers.noBody()));

            BACKEND.verify(0, anyRequestedFor(urlPathMatching("/internal/.*")));
            BACKEND.verify(0, anyRequestedFor(urlEqualTo("/api/v1/auth/service-token")));
        }
    }

    @Nested
    @DisplayName("correlation ID")
    class CorrelationId {

        @BeforeEach
        void accountsAnswer() {
            BACKEND.stubFor(get(urlPathEqualTo("/api/v1/accounts")).willReturn(aResponse().withStatus(200).withBody("[]")));
        }

        @Test
        void clientId_isForwardedToTheServiceAndEchoedToTheClient() throws Exception {
            HttpResponse<String> response = send(withToken(request("/api/v1/accounts"), TOKENS.customer())
                    .header("X-Correlation-Id", "client-chosen-id-1").GET());

            assertThat(response.headers().firstValue("X-Correlation-Id")).contains("client-chosen-id-1");
            BACKEND.verify(getRequestedFor(urlPathEqualTo("/api/v1/accounts"))
                    .withHeader("X-Correlation-Id", equalTo("client-chosen-id-1")));
        }

        @Test
        @DisplayName("without a client ID the gateway creates one, and the service receives that same ID")
        void generatedId_isTheSameForClientAndService() throws Exception {
            HttpResponse<String> response = send(withToken(request("/api/v1/accounts"), TOKENS.customer()).GET());

            String generated = response.headers().firstValue("X-Correlation-Id").orElseThrow();
            assertThat(UUID.fromString(generated)).isNotNull();
            BACKEND.verify(getRequestedFor(urlPathEqualTo("/api/v1/accounts"))
                    .withHeader("X-Correlation-Id", equalTo(generated)));
        }

        @Test
        void rejectedRequest_stillGetsACorrelationId() throws Exception {
            HttpResponse<String> response = send(request("/api/v1/accounts").GET());

            assertThat(response.statusCode()).isEqualTo(401);
            String header = response.headers().firstValue("X-Correlation-Id").orElseThrow();
            assertThat(problem(response).get("correlationId").stringValue()).isEqualTo(header);
        }
    }

    @Nested
    @DisplayName("fallbacks and circuit breaker")
    class Fallbacks {

        @Test
        void brokenConnection_returns503ProblemDetail() throws Exception {
            BACKEND.stubFor(get(urlPathEqualTo("/api/v1/payments"))
                    .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

            HttpResponse<String> response = send(withToken(request("/api/v1/payments"), TOKENS.customer())
                    .header("X-Correlation-Id", "corr-503").GET());

            assertThat(response.statusCode()).isEqualTo(503);
            JsonNode body = problem(response);
            assertThat(body.get("errorCode").stringValue()).isEqualTo("SERVICE_UNAVAILABLE");
            assertThat(body.get("status").intValue()).isEqualTo(503);
            assertThat(body.get("correlationId").stringValue()).isEqualTo("corr-503");
            // the client is told the path IT asked for, not the internal /fallback path
            assertThat(body.get("instance").stringValue()).isEqualTo("/api/v1/payments");
        }

        @Test
        @DisplayName("a service that answers too slowly is cut off after the timeout")
        void slowBackend_returns503() throws Exception {
            BACKEND.stubFor(get(urlPathEqualTo("/api/v1/payments/slow"))
                    .willReturn(aResponse().withStatus(200).withFixedDelay(4000)));

            long start = System.nanoTime();
            HttpResponse<String> response = send(withToken(request("/api/v1/payments/slow"), TOKENS.customer()).GET());
            long elapsedMillis = (System.nanoTime() - start) / 1_000_000;

            assertThat(response.statusCode()).isEqualTo(503);
            assertThat(problem(response).get("errorCode").stringValue()).isEqualTo("SERVICE_UNAVAILABLE");
            assertThat(elapsedMillis).as("the 1 s test timeout, not the 4 s delay").isLessThan(3500);
        }

        @Test
        void fallbackForAPublicRoute_needsNoToken() throws Exception {
            BACKEND.stubFor(post(urlEqualTo("/api/v1/auth/register"))
                    .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

            HttpResponse<String> response = send(request("/api/v1/auth/register")
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{}")));

            assertThat(response.statusCode()).isEqualTo(503);
        }

        @Test
        @DisplayName("after 20 failed calls the circuit breaker of that service is OPEN and answers at once")
        void serviceDown_opensTheCircuitBreaker() throws Exception {
            String token = TOKENS.customer();
            // notification-service points at a closed port in this test
            for (int call = 1; call <= 20; call++) {
                HttpResponse<String> response = send(withToken(request("/api/v1/notifications"), token).GET());
                assertThat(response.statusCode()).as("call %d", call).isEqualTo(503);
            }

            CircuitBreaker notifications = circuitBreakerFactory.getCircuitBreakerRegistry().circuitBreaker("notification-service");
            assertThat(notifications.getState()).isEqualTo(CircuitBreaker.State.OPEN);

            // OPEN = "do not even try": the fallback still answers 503
            assertThat(send(withToken(request("/api/v1/notifications"), token).GET()).statusCode()).isEqualTo(503);

            // each backend has its own breaker: the others are unaffected
            CircuitBreaker accounts = circuitBreakerFactory.getCircuitBreakerRegistry().circuitBreaker("account-service");
            assertThat(accounts.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        }
    }

    @Nested
    @DisplayName("CORS")
    class Cors {

        private HttpResponse<String> preflight(String origin) throws Exception {
            return send(request("/api/v1/accounts")
                    .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                    .header("Origin", origin)
                    .header("Access-Control-Request-Method", "GET")
                    .header("Access-Control-Request-Headers", "authorization"));
        }

        @Test
        void preflightFromTheAllowedOrigin_isAccepted() throws Exception {
            HttpResponse<String> response = preflight("http://localhost:3000");

            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.headers().firstValue("Access-Control-Allow-Origin")).contains("http://localhost:3000");
            assertThat(response.headers().firstValue("Access-Control-Allow-Methods").orElse("")).contains("GET");
        }

        @Test
        void preflightFromAnotherOrigin_isRejected() throws Exception {
            HttpResponse<String> response = preflight("http://evil.example.com");

            assertThat(response.statusCode()).isEqualTo(403);
            assertThat(response.headers().firstValue("Access-Control-Allow-Origin")).isEmpty();
        }

        @Test
        void preflightNeverReachesABackend() throws Exception {
            preflight("http://localhost:3000");

            BACKEND.verify(0, anyRequestedFor(anyUrl()).withHeader("Origin", matching(".*")));
        }
    }

    @Nested
    @DisplayName("API documentation")
    class Docs {

        @Test
        void serviceOpenApiDocument_isServedThroughTheGatewayWithThePrefixStripped() throws Exception {
            BACKEND.stubFor(get(urlEqualTo("/v3/api-docs"))
                    .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                            .withBody("{\"openapi\":\"3.1.0\"}")));

            HttpResponse<String> response = send(request("/docs/auth-service/v3/api-docs").GET());

            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.body()).contains("openapi");
        }
    }
}
