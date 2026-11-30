package com.ledgerpay.auth.api;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.ledgerpay.auth.config.AuthProperties.PasswordProperties;
import com.ledgerpay.auth.config.JwtTestFixture;
import com.ledgerpay.auth.config.SecurityConfig;
import com.ledgerpay.auth.domain.AuthErrors.AccountLockedException;
import com.ledgerpay.auth.domain.AuthErrors.EmailAlreadyRegisteredException;
import com.ledgerpay.auth.domain.AuthErrors.InvalidCredentialsException;
import com.ledgerpay.auth.domain.AuthErrors.UserNotFoundException;
import com.ledgerpay.auth.domain.Role;
import com.ledgerpay.auth.domain.User;
import com.ledgerpay.auth.service.JwtTokenService;
import com.ledgerpay.auth.service.JwtTokenService.IssuedToken;
import com.ledgerpay.auth.service.LoginService;
import com.ledgerpay.auth.service.RegistrationService;
import com.ledgerpay.auth.service.ServiceClientDetailsService;
import com.ledgerpay.auth.service.UserService;
import com.ledgerpay.common.autoconfigure.PlatformCommonAutoConfiguration;
import com.nimbusds.jose.jwk.JWKSet;

/**
 * A "slice" test: {@code @WebMvcTest} starts only the web layer - the three controllers, JSON
 * conversion, validation and the security filter chains. There is no database; the services are
 * Mockito mocks ({@code @MockitoBean}). It answers: does HTTP map to the right call, and do
 * validation, security and error formatting behave?
 */
@WebMvcTest({AuthController.class, AdminUserController.class, JwksController.class})
@Import({SecurityConfig.class, AuthApiWebMvcTest.SliceConfig.class})
// the slice does not load third-party auto-configuration, so the shared error handling is named explicitly
@ImportAutoConfiguration(PlatformCommonAutoConfiguration.class)
@ActiveProfiles("test")
class AuthApiWebMvcTest {

    private static final String CLIENT_SECRET = "service-secret-for-this-test";

    @TestConfiguration
    static class SliceConfig {
        @Bean
        PasswordProperties passwordProperties() {
            return new PasswordProperties(4);
        }

        @Bean
        JWKSet jwkSet() {
            return new JwtTestFixture().jwkSet;
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private RegistrationService registrationService;
    @MockitoBean
    private LoginService loginService;
    @MockitoBean
    private UserService userService;
    @MockitoBean
    private JwtTokenService jwtTokenService;
    @MockitoBean
    private ServiceClientDetailsService serviceClientDetailsService;
    /** Needed for the resource-server configuration to start; the jwt() helper below bypasses it. */
    @MockitoBean
    private JwtDecoder jwtDecoder;

    private static String json(String email, String password, String fullName) {
        return """
                {"email": "%s", "password": "%s", "fullName": "%s"}
                """.formatted(email, password, fullName);
    }

    /** Pretends the request carries a valid JWT for this user with these roles. */
    private static RequestPostProcessor tokenOf(UUID userId, String... roles) {
        List<GrantedAuthority> authorities = List.of(roles).stream()
                .<GrantedAuthority>map(role -> new SimpleGrantedAuthority("ROLE_" + role)).toList();
        return jwt().jwt(token -> token.subject(userId.toString())).authorities(authorities);
    }

    @Nested
    @DisplayName("POST /api/v1/auth/register")
    class Register {

        @Test
        void validRequest_returns201WithTheNewUser() throws Exception {
            User created = User.register("sai@example.com", "hash", "Sai Example", Set.of(Role.CUSTOMER));
            when(registrationService.registerCustomer("sai@example.com", "CorrectHorse9Battery", "Sai Example"))
                    .thenReturn(created);

            mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                            .content(json("sai@example.com", "CorrectHorse9Battery", "Sai Example")))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.userId", is(created.getPublicId().toString())))
                    .andExpect(jsonPath("$.email", is("sai@example.com")))
                    // the response must never echo the password or the hash
                    .andExpect(content().string(not(containsString("CorrectHorse9Battery"))))
                    .andExpect(content().string(not(containsString("hash"))));
        }

        @Test
        void invalidFields_return400WithOneEntryPerField_andNothingIsCreated() throws Exception {
            mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                            .content(json("not-an-email", "short", " ")))
                    .andExpect(status().isBadRequest())
                    .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                    .andExpect(jsonPath("$.errorCode", is("VALIDATION_FAILED")))
                    .andExpect(jsonPath("$.fieldErrors[*].field", hasItem("email")))
                    .andExpect(jsonPath("$.fieldErrors[*].field", hasItem("password")))
                    .andExpect(jsonPath("$.fieldErrors[*].field", hasItem("fullName")));

            verifyNoInteractions(registrationService);
        }

        @Test
        @DisplayName("a weak password is answered with exactly what is missing")
        void weakPassword_explainsWhatIsMissing() throws Exception {
            mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                            .content(json("sai@example.com", "alllowercase", "Sai Example")))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.fieldErrors[0].field", is("password")))
                    .andExpect(jsonPath("$.fieldErrors[0].message", is("must contain an upper-case letter, a digit")));
        }

        @Test
        void duplicateEmail_returns409() throws Exception {
            when(registrationService.registerCustomer(anyString(), anyString(), anyString()))
                    .thenThrow(new EmailAlreadyRegisteredException());

            mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                            .content(json("sai@example.com", "CorrectHorse9Battery", "Sai Example")))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.errorCode", is("EMAIL_ALREADY_REGISTERED")));
        }
    }

    @Nested
    @DisplayName("POST /api/v1/auth/login")
    class Login {

        private static final String BODY = """
                {"email": "sai@example.com", "password": "CorrectHorse9Battery"}
                """;

        @Test
        void correctCredentials_returnABearerToken() throws Exception {
            when(loginService.login("sai@example.com", "CorrectHorse9Battery")).thenReturn(new IssuedToken("the.jwt.value", 900));

            mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON).content(BODY))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.accessToken", is("the.jwt.value")))
                    .andExpect(jsonPath("$.tokenType", is("Bearer")))
                    .andExpect(jsonPath("$.expiresIn", is(900)));
        }

        @Test
        void wrongCredentials_return401() throws Exception {
            when(loginService.login(anyString(), anyString())).thenThrow(new InvalidCredentialsException());

            mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON).content(BODY))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.errorCode", is("INVALID_CREDENTIALS")));
        }

        @Test
        void lockedAccount_returns423() throws Exception {
            when(loginService.login(anyString(), anyString()))
                    .thenThrow(new AccountLockedException(Instant.parse("2026-12-01T10:15:00Z")));

            mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON).content(BODY))
                    .andExpect(status().isLocked())
                    .andExpect(jsonPath("$.errorCode", is("ACCOUNT_LOCKED")))
                    .andExpect(jsonPath("$.detail", containsString("2026-12-01T10:15:00Z")));
        }

        @Test
        void blankFields_return400() throws Exception {
            mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"email\": \"\", \"password\": \"\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode", is("VALIDATION_FAILED")));

            verifyNoInteractions(loginService);
        }
    }

    @Nested
    @DisplayName("GET /api/v1/auth/me")
    class Me {

        @Test
        void withoutAToken_returns401ProblemDetail() throws Exception {
            mockMvc.perform(get("/api/v1/auth/me"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                    .andExpect(jsonPath("$.errorCode", is("UNAUTHENTICATED")));
        }

        @Test
        void withAToken_returnsTheProfileOfTheTokenSubject() throws Exception {
            User user = User.register("sai@example.com", "hash", "Sai Example", Set.of(Role.CUSTOMER));
            when(userService.getByPublicId(user.getPublicId())).thenReturn(user);

            mockMvc.perform(get("/api/v1/auth/me").with(tokenOf(user.getPublicId(), "CUSTOMER")))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.userId", is(user.getPublicId().toString())))
                    .andExpect(jsonPath("$.email", is("sai@example.com")))
                    .andExpect(jsonPath("$.fullName", is("Sai Example")))
                    .andExpect(jsonPath("$.roles[0]", is("CUSTOMER")))
                    .andExpect(jsonPath("$.passwordHash").doesNotExist());
        }
    }

    @Nested
    @DisplayName("POST /api/v1/admin/users/{id}/unlock")
    class AdminUnlock {

        private final UUID target = UUID.randomUUID();

        @Test
        void asAdmin_returns204() throws Exception {
            mockMvc.perform(post("/api/v1/admin/users/{id}/unlock", target).with(tokenOf(UUID.randomUUID(), "ADMIN")))
                    .andExpect(status().isNoContent());

            verify(userService).unlock(target);
        }

        @Test
        void asCustomer_returns403ProblemDetail() throws Exception {
            mockMvc.perform(post("/api/v1/admin/users/{id}/unlock", target).with(tokenOf(UUID.randomUUID(), "CUSTOMER")))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.errorCode", is("ACCESS_DENIED")));

            verifyNoInteractions(userService);
        }

        @Test
        void withoutAToken_returns401() throws Exception {
            mockMvc.perform(post("/api/v1/admin/users/{id}/unlock", target)).andExpect(status().isUnauthorized());
        }

        @Test
        void unknownUser_returns404() throws Exception {
            doThrow(new UserNotFoundException(target)).when(userService).unlock(target);

            mockMvc.perform(post("/api/v1/admin/users/{id}/unlock", target).with(tokenOf(UUID.randomUUID(), "ADMIN")))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.errorCode", is("USER_NOT_FOUND")));
        }

        @Test
        void malformedUserId_returns400() throws Exception {
            mockMvc.perform(post("/api/v1/admin/users/not-a-uuid/unlock").with(tokenOf(UUID.randomUUID(), "ADMIN")))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode", is("INVALID_PARAMETER")));
        }
    }

    @Nested
    @DisplayName("POST /api/v1/auth/service-token")
    class ServiceToken {

        private void paymentServiceIsAKnownClient() {
            when(serviceClientDetailsService.loadUserByUsername("payment-service")).thenReturn(
                    org.springframework.security.core.userdetails.User.withUsername("payment-service")
                            .password(new BCryptPasswordEncoder(4).encode(CLIENT_SECRET))
                            .authorities("SCOPE_internal")
                            .build());
        }

        @Test
        void validClientCredentials_returnAServiceToken() throws Exception {
            paymentServiceIsAKnownClient();
            when(jwtTokenService.issueServiceToken(eq("payment-service"), eq(List.of("internal"))))
                    .thenReturn(new IssuedToken("service.jwt", 300));

            mockMvc.perform(post("/api/v1/auth/service-token").with(httpBasic("payment-service", CLIENT_SECRET)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.accessToken", is("service.jwt")))
                    .andExpect(jsonPath("$.expiresIn", is(300)));
        }

        @Test
        void wrongSecret_returns401() throws Exception {
            paymentServiceIsAKnownClient();

            mockMvc.perform(post("/api/v1/auth/service-token").with(httpBasic("payment-service", "wrong")))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.errorCode", is("UNAUTHENTICATED")));

            verify(jwtTokenService, org.mockito.Mockito.never()).issueServiceToken(any(), any());
        }

        @Test
        void noCredentials_returns401() throws Exception {
            mockMvc.perform(post("/api/v1/auth/service-token")).andExpect(status().isUnauthorized());
        }

        @Test
        @DisplayName("a user's JWT is not accepted here: this endpoint only takes client credentials")
        void userToken_isNotAccepted() throws Exception {
            mockMvc.perform(post("/api/v1/auth/service-token").header("Authorization", "Bearer some.user.jwt"))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Nested
    @DisplayName("GET /.well-known/jwks.json")
    class Jwks {

        @Test
        void isPublicAndContainsOnlyThePublicKey() throws Exception {
            mockMvc.perform(get("/.well-known/jwks.json"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.keys[0].kty", is("RSA")))
                    .andExpect(jsonPath("$.keys[0].alg", is("RS256")))
                    .andExpect(jsonPath("$.keys[0].use", is("sig")))
                    .andExpect(jsonPath("$.keys[0].kid").exists())
                    .andExpect(jsonPath("$.keys[0].n").exists())
                    .andExpect(jsonPath("$.keys[0].d").doesNotExist());
        }
    }
}
