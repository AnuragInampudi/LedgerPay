package com.ledgerpay.configserver.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Who may call the Config Server.
 *
 * <p>Configuration tells an attacker a lot about a system, so every configuration endpoint needs
 * a login. The clients are other services, not people, so the login is HTTP Basic: the client
 * sends {@code Authorization: Basic base64(user:password)} with each request. The one user comes
 * from {@code spring.security.user.*}, which is filled from environment variables.
 *
 * <p>Only the health and info endpoints are open, because Docker and Kubernetes probe them
 * without credentials.
 */
@Configuration
public class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        return http
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers("/actuator/health/**", "/actuator/info").permitAll()
                        .anyRequest().authenticated())
                .httpBasic(Customizer.withDefaults())
                // No browser, no cookies, no session: each request carries its own credentials.
                // CSRF attacks abuse a browser's session cookie, so without one CSRF protection is not needed.
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable())
                .build();
    }
}
