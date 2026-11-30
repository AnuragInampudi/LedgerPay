package com.ledgerpay.e2e;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.notNullValue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;

import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;

/**
 * The whole demo flow against the running Docker Compose stack, through the API gateway only:
 *
 * <pre>
 *   register -> login -> open 2 accounts -> deposit -> pay -> check balances
 *            -> e-mails in Mailpit -> notification history
 *            -> run the reconciliation job as administrator -> 0 mismatches
 * </pre>
 *
 * <p>Unlike the other tests in this project, the steps build on each other (the payment needs the
 * accounts, the accounts need the login). So the methods run in a fixed order and share state in
 * static fields. If one step fails, the later ones fail too - that is intended: it is ONE scenario.
 *
 * <p>Every run registers a new user with a random e-mail address, so the test can be repeated
 * against the same stack as often as you like.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class LedgerPayE2EIT {

    private static final String GATEWAY = setting("E2E_GATEWAY_URL", "http://localhost:8080");
    private static final String MAILPIT = setting("E2E_MAILPIT_URL", "http://localhost:8025");
    /** The seeded administrator. The password comes from the environment (scripts/e2e reads infra/.env). */
    private static final String ADMIN_EMAIL = setting("E2E_ADMIN_EMAIL", "admin@ledgerpay.dev");
    private static final String ADMIN_PASSWORD = setting("E2E_ADMIN_PASSWORD", "");

    private static final Duration PATIENCE = Duration.ofSeconds(90);

    private static final String RUN = UUID.randomUUID().toString().substring(0, 8);
    private static final String EMAIL = "e2e-" + RUN + "@example.com";
    private static final String PASSWORD = "E2e-" + UUID.randomUUID() + "-Aa1!";
    /** One ID for the payment request; it must show up in the logs of every service the payment touches. */
    private static final String CORRELATION_ID = "e2e-" + UUID.randomUUID();

    private static String token;
    private static String sourceAccountId;
    private static String destinationAccountId;
    private static String destinationAccountNumber;
    private static String paymentId;

    private static String setting(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    @BeforeAll
    static void pointRestAssuredAtTheGateway() {
        RestAssured.baseURI = GATEWAY;
        RestAssured.enableLoggingOfRequestAndResponseIfValidationFails();
    }

    private static RequestSpecification asCustomer() {
        return given().header("Authorization", "Bearer " + token).contentType(ContentType.JSON);
    }

    private static String login(String email, String password) {
        return given().contentType(ContentType.JSON)
                .body("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, password))
                .when().post("/api/v1/auth/login")
                .then().statusCode(200)
                .extract().path("accessToken");
    }

    private static String balanceOf(String accountId) {
        return asCustomer().when().get("/api/v1/accounts/{id}", accountId)
                .then().statusCode(200)
                .extract().path("balance.amount");
    }

    // ------------------------------------------------------------------ the scenario

    @Test
    @Order(1)
    @DisplayName("1. a new customer registers and logs in")
    void registerAndLogin() {
        given().contentType(ContentType.JSON)
                .body("{\"email\":\"%s\",\"password\":\"%s\",\"fullName\":\"E2E Customer\"}".formatted(EMAIL, PASSWORD))
                .when().post("/api/v1/auth/register")
                .then().statusCode(201);

        token = login(EMAIL, PASSWORD);

        asCustomer().when().get("/api/v1/auth/me")
                .then().statusCode(200)
                .body("email", equalTo(EMAIL))
                .body("roles", hasItem("CUSTOMER"));
    }

    @Test
    @Order(2)
    @DisplayName("2. opens two accounts")
    void openTwoAccounts() {
        sourceAccountId = openAccount("CHECKING", "E2E everyday").getString("id");
        JsonPath destination = openAccount("SAVINGS", "E2E savings");
        destinationAccountId = destination.getString("id");
        destinationAccountNumber = destination.getString("accountNumber");

        assertThat(sourceAccountId).isNotBlank();
        assertThat(destinationAccountNumber).hasSize(12);
    }

    private static JsonPath openAccount(String type, String nickname) {
        return asCustomer()
                .body("{\"type\":\"%s\",\"currency\":\"USD\",\"nickname\":\"%s\"}".formatted(type, nickname))
                .when().post("/api/v1/accounts")
                .then().statusCode(201)
                .extract().jsonPath();
    }

    @Test
    @Order(3)
    @DisplayName("3. deposits 1000.00")
    void deposit() {
        asCustomer().header("Idempotency-Key", UUID.randomUUID().toString())
                .body("{\"amount\":\"1000.00\",\"currency\":\"USD\"}")
                .when().post("/api/v1/accounts/{id}/deposits", sourceAccountId)
                .then().statusCode(201);

        assertThat(balanceOf(sourceAccountId)).isEqualTo("1000.00");
    }

    @Test
    @Order(4)
    @DisplayName("4. pays 250.00 to the second account; sending the same request again does not pay twice")
    void pay() throws Exception {
        String idempotencyKey = UUID.randomUUID().toString();
        String body = """
                {"sourceAccountId":"%s","destinationAccountNumber":"%s","amount":"250.00","currency":"USD","description":"e2e payment"}
                """.formatted(sourceAccountId, destinationAccountNumber);

        Response first = asCustomer()
                .header("Idempotency-Key", idempotencyKey)
                .header("X-Correlation-Id", CORRELATION_ID)
                .body(body)
                .when().post("/api/v1/payments");

        first.then().statusCode(201)
                .body("status", equalTo("COMPLETED"))
                .body("id", notNullValue())
                // the gateway answers with the same correlation ID it was given
                .header("X-Correlation-Id", equalTo(CORRELATION_ID));
        paymentId = first.path("id");

        asCustomer().header("Idempotency-Key", idempotencyKey).body(body)
                .when().post("/api/v1/payments")
                .then().statusCode(200)
                .header("Idempotent-Replayed", equalTo("true"))
                .body("id", equalTo(paymentId));

        // scripts/e2e reads this file and searches the logs of every container for the ID
        Files.writeString(Path.of("target", "e2e-correlation-id.txt"), CORRELATION_ID);
    }

    @Test
    @Order(5)
    @DisplayName("5. the money moved exactly once: 750.00 and 250.00")
    void balances() {
        assertThat(balanceOf(sourceAccountId)).isEqualTo("750.00");
        assertThat(balanceOf(destinationAccountId)).isEqualTo("250.00");

        asCustomer().when().get("/api/v1/payments/{id}", paymentId)
                .then().statusCode(200)
                .body("status", equalTo("COMPLETED"));
    }

    @Test
    @Order(6)
    @DisplayName("6. the welcome mail and the payment mail arrive in Mailpit")
    void emails() {
        // Asynchronous: outbox -> ActiveMQ -> notification-service -> SMTP. Wait, do not sleep.
        await().atMost(PATIENCE).pollInterval(Duration.ofSeconds(2)).untilAsserted(() -> {
            List<String> subjects = given().baseUri(MAILPIT).queryParam("query", "to:" + EMAIL)
                    .when().get("/api/v1/search")
                    .then().statusCode(200)
                    .extract().path("messages.Subject");
            assertThat(subjects).contains("Welcome to LedgerPay", "Payment of 250.00 USD completed");
        });
    }

    @Test
    @Order(7)
    @DisplayName("7. the notification history shows the payment mail as SENT")
    void notificationHistory() {
        asCustomer().when().get("/api/v1/notifications")
                .then().statusCode(200)
                .body("content.template", hasItem("PAYMENT_COMPLETED"))
                .body("content.status", hasItem("SENT"));
    }

    @Test
    @Order(8)
    @DisplayName("8. a customer may not start batch jobs")
    void customerCannotStartJobs() {
        asCustomer().body("{\"params\":{\"businessDate\":\"2026-01-01\"}}")
                .when().post("/api/v1/admin/jobs/dailyReconciliationJob/runs")
                .then().statusCode(403);
    }

    @Test
    @Order(9)
    @DisplayName("9. the administrator runs reconciliation: every balance matches the ledger")
    void reconciliation() {
        assertThat(ADMIN_PASSWORD).as("E2E_ADMIN_PASSWORD must be set (scripts/e2e does it)").isNotBlank();
        String adminToken = login(ADMIN_EMAIL, ADMIN_PASSWORD);
        String today = LocalDate.now(ZoneOffset.UTC).toString();

        int executionId = given().header("Authorization", "Bearer " + adminToken).contentType(ContentType.JSON)
                // runTag: a new job instance on every test run
                .body("{\"params\":{\"businessDate\":\"%s\",\"runTag\":\"e2e-%s\"}}".formatted(today, RUN))
                .when().post("/api/v1/admin/jobs/dailyReconciliationJob/runs")
                .then().statusCode(202)
                .extract().path("executionId");

        await().atMost(PATIENCE).pollInterval(Duration.ofSeconds(1)).untilAsserted(() ->
                given().header("Authorization", "Bearer " + adminToken)
                        .when().get("/api/v1/admin/jobs/dailyReconciliationJob/runs/{id}", executionId)
                        .then().statusCode(200)
                        .body("status", equalTo("COMPLETED")));

        // the newest run of today is first in the list
        given().header("Authorization", "Bearer " + adminToken).queryParam("date", today)
                .when().get("/api/v1/admin/recon/runs")
                .then().statusCode(200)
                .body("[0].run.status", equalTo("COMPLETED"))
                .body("[0].run.mismatches", equalTo(0))
                .body("[0].run.unbalancedJournals", equalTo(0));
    }
}
