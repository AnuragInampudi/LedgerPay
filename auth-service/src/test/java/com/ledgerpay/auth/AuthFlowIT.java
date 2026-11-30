package com.ledgerpay.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.is;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.ledgerpay.auth.domain.Role;
import com.ledgerpay.auth.domain.ServiceClient;
import com.ledgerpay.auth.domain.User;
import com.ledgerpay.auth.repository.ServiceClientRepository;
import com.ledgerpay.auth.service.UserService;
import com.ledgerpay.auth.support.IntegrationTestSupport;
import com.ledgerpay.auth.support.MutableClock;
import com.ledgerpay.events.Destinations;
import com.ledgerpay.events.JmsHeaders;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;

import jakarta.jms.Message;
import jakarta.jms.TextMessage;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The whole service, started for real: Spring context, security filter chains, Hibernate on a
 * real Oracle, Flyway migrations, JMS to a real ActiveMQ, and RSA keys loaded from PEM files.
 * Only the HTTP transport is simulated (MockMvc) and time is controlled by a {@link MutableClock}.
 *
 * <p>Every test uses its own random e-mail address, so tests do not depend on each other.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AuthFlowIT.TestClock.class)
class AuthFlowIT extends IntegrationTestSupport {

    private static final String PASSWORD = "CorrectHorse9Battery";
    private static final Instant START = Instant.parse("2026-12-01T10:00:00Z");

    @TestConfiguration
    static class TestClock {
        /** Replaces the default system clock (it is @ConditionalOnMissingBean). */
        @Bean
        MutableClock clock() {
            return new MutableClock(START);
        }
    }

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private MutableClock clock;
    @Autowired
    private JsonMapper jsonMapper;
    @Autowired
    private UserService userService;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private ServiceClientRepository serviceClientRepository;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private JmsTemplate jmsTemplate;
    @Autowired
    private Clock applicationClock;

    @BeforeEach
    void resetClock() {
        clock.set(START);
    }

    private static String uniqueEmail() {
        return "user-" + UUID.randomUUID() + "@example.com";
    }

    private MvcResult register(String email) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "%s", "password": "%s", "fullName": "Sai Example"}
                                """.formatted(email, PASSWORD)))
                .andReturn();
    }

    private MvcResult login(String email, String password) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "%s", "password": "%s"}
                                """.formatted(email, password)))
                .andReturn();
    }

    private JsonNode body(MvcResult result) throws Exception {
        return jsonMapper.readTree(result.getResponse().getContentAsString());
    }

    private String accessTokenOf(String email) throws Exception {
        MvcResult result = login(email, PASSWORD);
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        return body(result).get("accessToken").stringValue();
    }

    @Test
    void clockBean_isTheTestClock() {
        assertThat(applicationClock).isSameAs(clock);
    }

    @Test
    @DisplayName("register, log in, call /me with the token")
    void registerLoginMe() throws Exception {
        String email = uniqueEmail();

        MvcResult registered = register(email);
        assertThat(registered.getResponse().getStatus()).isEqualTo(201);
        String userId = body(registered).get("userId").stringValue();

        String token = accessTokenOf(email);

        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId", is(userId)))
                .andExpect(jsonPath("$.email", is(email)))
                .andExpect(jsonPath("$.roles[0]", is("CUSTOMER")));
    }

    @Test
    void passwordIsStoredAsABcryptHash_neverInClearText() throws Exception {
        String email = uniqueEmail();
        register(email);

        String stored = jdbcTemplate.queryForObject("SELECT PASSWORD_HASH FROM USERS WHERE EMAIL = ?", String.class, email);

        assertThat(stored).startsWith("$2").isNotEqualTo(PASSWORD);
        assertThat(passwordEncoder.matches(PASSWORD, stored)).isTrue();
    }

    @Test
    void registeringTheSameEmailTwice_returns409() throws Exception {
        String email = uniqueEmail();
        assertThat(register(email).getResponse().getStatus()).isEqualTo(201);

        MvcResult second = register(email.toUpperCase());

        assertThat(second.getResponse().getStatus()).isEqualTo(409);
        assertThat(body(second).get("errorCode").stringValue()).isEqualTo("EMAIL_ALREADY_REGISTERED");
    }

    @Test
    @DisplayName("the access token verifies against the key published at /.well-known/jwks.json")
    void tokenVerifiesAgainstTheJwksEndpoint() throws Exception {
        String email = uniqueEmail();
        register(email);
        String token = accessTokenOf(email);

        String jwks = mockMvc.perform(get("/.well-known/jwks.json")).andReturn().getResponse().getContentAsString();
        RSAPublicKey publicKey = ((RSAKey) JWKSet.parse(jwks).getKeys().get(0)).toRSAPublicKey();
        Jwt decoded = NimbusJwtDecoder.withPublicKey(publicKey).build().decode(token);

        assertThat(decoded.getClaimAsString("email")).isEqualTo(email);
        assertThat(decoded.getClaimAsStringList("roles")).containsExactly("CUSTOMER");
        assertThat(decoded.getClaimAsString("iss")).isEqualTo("ledgerpay-auth");
        assertThat(decoded.getAudience()).containsExactly("ledgerpay");
        assertThat(Duration.between(decoded.getIssuedAt(), decoded.getExpiresAt())).isEqualTo(Duration.ofMinutes(15));
    }

    @Test
    void requestWithoutToken_orWithGarbage_returns401ProblemDetail() throws Exception {
        mockMvc.perform(get("/api/v1/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode", is("UNAUTHENTICATED")));
        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer not.a.jwt"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode", is("UNAUTHENTICATED")));
    }

    @Test
    void expiredToken_isRejected() throws Exception {
        String email = uniqueEmail();
        register(email);
        String token = accessTokenOf(email);

        clock.advance(Duration.ofMinutes(17));

        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("five wrong passwords lock the account; it opens again by itself after 15 minutes")
    void lockoutAndAutomaticUnlock() throws Exception {
        String email = uniqueEmail();
        register(email);

        for (int attempt = 1; attempt <= 5; attempt++) {
            MvcResult wrong = login(email, "WrongPassword123");
            assertThat(wrong.getResponse().getStatus()).as("attempt %d", attempt).isEqualTo(401);
        }

        // now even the correct password is refused
        MvcResult locked = login(email, PASSWORD);
        assertThat(locked.getResponse().getStatus()).isEqualTo(423);
        assertThat(body(locked).get("errorCode").stringValue()).isEqualTo("ACCOUNT_LOCKED");

        clock.advance(Duration.ofMinutes(14));
        assertThat(login(email, PASSWORD).getResponse().getStatus()).isEqualTo(423);

        clock.advance(Duration.ofMinutes(1));
        assertThat(login(email, PASSWORD).getResponse().getStatus()).isEqualTo(200);

        Integer failedCount = jdbcTemplate.queryForObject(
                "SELECT FAILED_LOGIN_COUNT FROM USERS WHERE EMAIL = ?", Integer.class, email);
        assertThat(failedCount).isZero();
    }

    @Test
    @DisplayName("the failed-login count is committed although the login request itself fails")
    void failedLoginCountSurvivesTheFailedRequest() throws Exception {
        String email = uniqueEmail();
        register(email);

        login(email, "WrongPassword123");
        login(email, "WrongPassword123");

        Integer failedCount = jdbcTemplate.queryForObject(
                "SELECT FAILED_LOGIN_COUNT FROM USERS WHERE EMAIL = ?", Integer.class, email);
        assertThat(failedCount).isEqualTo(2);
    }

    @Test
    void adminCanUnlockAUser_aCustomerCannot() throws Exception {
        String customerEmail = uniqueEmail();
        String userId = body(register(customerEmail)).get("userId").stringValue();
        for (int i = 0; i < 5; i++) {
            login(customerEmail, "WrongPassword123");
        }
        assertThat(login(customerEmail, PASSWORD).getResponse().getStatus()).isEqualTo(423);

        String adminEmail = uniqueEmail();
        userService.createUser(adminEmail, passwordEncoder.encode(PASSWORD), "Admin", Set.of(Role.ADMIN));
        String adminToken = accessTokenOf(adminEmail);

        String otherCustomerEmail = uniqueEmail();
        register(otherCustomerEmail);
        String customerToken = accessTokenOf(otherCustomerEmail);

        mockMvc.perform(post("/api/v1/admin/users/{id}/unlock", userId).header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode", is("ACCESS_DENIED")));

        mockMvc.perform(post("/api/v1/admin/users/{id}/unlock", userId).header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNoContent());

        assertThat(login(customerEmail, PASSWORD).getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("a service client exchanges its credentials for a token with scope 'internal'")
    void serviceToken() throws Exception {
        String clientId = "client-" + UUID.randomUUID();
        String secret = "secret-" + UUID.randomUUID();
        serviceClientRepository.save(ServiceClient.create(clientId, passwordEncoder.encode(secret), "internal", clock.instant()));

        mockMvc.perform(post("/api/v1/auth/service-token").with(httpBasic(clientId, "wrong-secret")))
                .andExpect(status().isUnauthorized());

        MvcResult result = mockMvc.perform(post("/api/v1/auth/service-token").with(httpBasic(clientId, secret)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expiresIn", is(300)))
                .andReturn();

        String jwks = mockMvc.perform(get("/.well-known/jwks.json")).andReturn().getResponse().getContentAsString();
        RSAPublicKey publicKey = ((RSAKey) JWKSet.parse(jwks).getKeys().get(0)).toRSAPublicKey();
        Jwt decoded = NimbusJwtDecoder.withPublicKey(publicKey).build().decode(body(result).get("accessToken").stringValue());

        assertThat(decoded.getSubject()).isEqualTo(clientId);
        assertThat(decoded.getClaimAsString("scope")).isEqualTo("internal");
    }

    @Test
    @DisplayName("registration puts a UserRegistered event on the user.events queue (outbox -> JMS)")
    void registrationPublishesUserRegisteredEvent() throws Exception {
        String email = uniqueEmail();
        String userId = body(register(email)).get("userId").stringValue();

        // Awaitility polls until the condition holds (or fails after the timeout) - no Thread.sleep.
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(jdbcTemplate.queryForObject(
                        "SELECT STATUS FROM OUTBOX_EVENTS WHERE AGGREGATE_ID = ?", String.class, userId))
                        .isEqualTo("PUBLISHED"));

        String eventId = jdbcTemplate.queryForObject(
                "SELECT EVENT_ID FROM OUTBOX_EVENTS WHERE AGGREGATE_ID = ?", String.class, userId);

        // A selector picks OUR message out of the queue; other tests put messages there too.
        jmsTemplate.setReceiveTimeout(10_000);
        Message message = jmsTemplate.receiveSelected(Destinations.USER_EVENTS, JmsHeaders.EVENT_ID + " = '" + eventId + "'");

        assertThat(message).isInstanceOf(TextMessage.class);
        assertThat(message.getStringProperty(JmsHeaders.EVENT_TYPE)).isEqualTo("UserRegistered");
        assertThat(message.getIntProperty(JmsHeaders.EVENT_VERSION)).isEqualTo(1);
        assertThat(message.getStringProperty(JmsHeaders.OCCURRED_AT)).isEqualTo(START.toString());
        assertThat(message.getStringProperty(JmsHeaders.CORRELATION_ID)).isNotBlank();

        JsonNode event = jsonMapper.readTree(((TextMessage) message).getText());
        assertThat(event.get("eventId").stringValue()).isEqualTo(eventId);
        assertThat(event.get("userId").stringValue()).isEqualTo(userId);
        assertThat(event.get("email").stringValue()).isEqualTo(email);
        assertThat(event.get("fullName").stringValue()).isEqualTo("Sai Example");
    }

    @Test
    void seedingIsOffInTests_soNoAdminExists() {
        Integer admins = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM USERS WHERE EMAIL = 'admin@ledgerpay.dev'", Integer.class);
        assertThat(admins).isZero();
    }

    @Test
    void user_domainEqualityHoldsAcrossLoads() {
        String email = uniqueEmail();
        User created = userService.createUser(email, "hash", "Sai", Set.of(Role.CUSTOMER));

        assertThat(userService.getByPublicId(created.getPublicId())).isEqualTo(created);
    }
}
