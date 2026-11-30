package com.ledgerpay.auth.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;

import com.ledgerpay.auth.config.AuthProperties.PasswordProperties;
import com.ledgerpay.auth.service.ServiceClientDetailsService;
import com.ledgerpay.common.security.LedgerPayJwtAuthenticationConverter;
import com.ledgerpay.common.security.SecurityProblemHandler;
import com.ledgerpay.common.security.UserIdMdcFilter;

/**
 * Who may call what.
 *
 * <p>Spring Security is a chain of servlet filters in front of the controllers. A
 * {@link SecurityFilterChain} bean describes one such chain. This service has TWO, because it
 * accepts two different kinds of credentials:
 *
 * <ol>
 *   <li>{@code /api/v1/auth/service-token} - another service proves who it is with a client ID
 *       and secret (HTTP Basic).</li>
 *   <li>everything else - a person proves who they are with a JWT ({@code Authorization: Bearer}).</li>
 * </ol>
 *
 * For each request Spring Security uses the FIRST chain whose {@code securityMatcher} matches,
 * in {@code @Order}. The first chain matches one URL; the second has no matcher and takes the rest.
 *
 * <p>{@code @EnableMethodSecurity} switches on {@code @PreAuthorize} on controller and service methods.
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    PasswordEncoder passwordEncoder(PasswordProperties properties) {
        return new BCryptPasswordEncoder(properties.bcryptStrength());
    }

    @Bean
    @Order(1)
    SecurityFilterChain serviceTokenChain(HttpSecurity http, ServiceClientDetailsService serviceClients,
                                          SecurityProblemHandler problems) throws Exception {
        return http
                .securityMatcher("/api/v1/auth/service-token")
                .authorizeHttpRequests(requests -> requests.anyRequest().authenticated())
                // look the client up in SERVICE_CLIENTS and compare the secret with its BCrypt hash
                .userDetailsService(serviceClients)
                .httpBasic(basic -> basic.authenticationEntryPoint(problems))
                .exceptionHandling(errors -> errors.authenticationEntryPoint(problems).accessDeniedHandler(problems))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable())
                .build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain apiChain(HttpSecurity http, LedgerPayJwtAuthenticationConverter jwtConverter,
                                 SecurityProblemHandler problems) throws Exception {
        return http
                .authorizeHttpRequests(requests -> requests
                        // Rules are checked top to bottom; the first match wins.
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/register", "/api/v1/auth/login").permitAll()
                        .requestMatchers(HttpMethod.GET, "/.well-known/jwks.json").permitAll()
                        .requestMatchers("/actuator/health/**", "/actuator/info").permitAll()
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        .requestMatchers("/api/v1/admin/**").hasRole("ADMIN")
                        // "Deny by default": anything not listed above needs a valid token.
                        .anyRequest().authenticated())
                // Resource server = "I accept JWTs". The JwtDecoder bean verifies the token; the
                // converter turns its roles/scope claims into Spring Security authorities.
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtConverter))
                        .authenticationEntryPoint(problems)
                        .accessDeniedHandler(problems))
                .exceptionHandling(errors -> errors.authenticationEntryPoint(problems).accessDeniedHandler(problems))
                // after the token was verified, put the user ID into the logging MDC
                .addFilterAfter(new UserIdMdcFilter(), BearerTokenAuthenticationFilter.class)
                // No HTTP session: every request must bring its own token.
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // CSRF abuses a browser's automatic cookies. There are no cookies here.
                .csrf(csrf -> csrf.disable())
                .build();
    }
}
