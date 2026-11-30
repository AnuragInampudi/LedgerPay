package com.ledgerpay.gateway.config;

import java.util.List;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import com.ledgerpay.common.security.LedgerPayJwtAuthenticationConverter;
import com.ledgerpay.common.security.SecurityProblemHandler;
import com.ledgerpay.common.security.UserIdMdcFilter;
import com.ledgerpay.common.web.CorrelationIdFilter;
import com.ledgerpay.gateway.config.GatewayProperties.CorsProperties;

/**
 * Security at the edge.
 *
 * <p>The gateway verifies the JWT of every request that needs one, so an unauthenticated request
 * is stopped here and never reaches a service. The services verify the token again - "defence in
 * depth": if someone reaches a service directly, bypassing the gateway, they still need a token.
 *
 * <p>The gateway does coarse checks only (token valid? admin area?). Fine-grained rules such as
 * "is this YOUR account?" need data and stay in the service that owns that data.
 */
@Configuration
public class SecurityConfig {

    @Bean
    SecurityFilterChain gatewayFilterChain(HttpSecurity http, LedgerPayJwtAuthenticationConverter jwtConverter,
                                           SecurityProblemHandler problems) throws Exception {
        return http
                .authorizeHttpRequests(requests -> requests
                        // These two are answered by BlockedPathController with 404. They are "permitted"
                        // here only so that a caller without a token also gets 404 rather than 401:
                        // the answer must not reveal that something exists behind these paths.
                        .requestMatchers("/internal/**", "/api/v1/auth/service-token").permitAll()

                        // public endpoints of auth-service
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/register", "/api/v1/auth/login").permitAll()
                        .requestMatchers(HttpMethod.GET, "/.well-known/jwks.json").permitAll()

                        // the gateway's own endpoints
                        .requestMatchers("/actuator/health/**", "/actuator/info").permitAll()
                        .requestMatchers("/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs/**", "/docs/**").permitAll()
                        // a fallback is reached by an internal forward, also for public routes such as login
                        .requestMatchers("/fallback/**").permitAll()
                        // a browser's CORS pre-flight request never carries a token
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()

                        .requestMatchers("/api/v1/admin/**").hasRole("ADMIN")
                        .anyRequest().authenticated())
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtConverter))
                        .authenticationEntryPoint(problems)
                        .accessDeniedHandler(problems))
                .exceptionHandling(errors -> errors.authenticationEntryPoint(problems).accessDeniedHandler(problems))
                .addFilterAfter(new UserIdMdcFilter(), BearerTokenAuthenticationFilter.class)
                // uses the CorsConfigurationSource bean below
                .cors(cors -> { })
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable())
                .build();
    }

    /**
     * CORS ("cross-origin resource sharing") is a rule enforced by BROWSERS: JavaScript loaded
     * from one origin (say http://localhost:3000) may only read responses from another origin
     * (this gateway) if that server says so in its response headers. Before a non-trivial request
     * the browser asks first with an OPTIONS "pre-flight" request.
     *
     * <p>It is configured here, at the edge, and nowhere else. CORS does not protect the API
     * against non-browser clients (curl ignores it) - it protects users of a browser.
     */
    @Bean
    CorsConfigurationSource corsConfigurationSource(CorsProperties properties) {
        CorsConfiguration cors = new CorsConfiguration();
        cors.setAllowedOrigins(properties.allowedOrigins());
        cors.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        cors.setAllowedHeaders(List.of("Authorization", "Content-Type", "Idempotency-Key", "If-Match",
                CorrelationIdFilter.HEADER_NAME));
        // headers a browser script is allowed to READ from the response
        cors.setExposedHeaders(List.of(CorrelationIdFilter.HEADER_NAME, "Idempotent-Replayed", "ETag"));
        cors.setMaxAge(3600L); // the browser may remember the pre-flight answer for an hour

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", cors);
        return source;
    }
}
