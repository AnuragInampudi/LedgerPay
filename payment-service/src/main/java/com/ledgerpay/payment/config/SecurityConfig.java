package com.ledgerpay.payment.config;

import java.util.List;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;

import com.ledgerpay.common.security.LedgerPayJwtAuthenticationConverter;
import com.ledgerpay.common.security.SecurityProblemHandler;
import com.ledgerpay.common.security.UserIdMdcFilter;
import com.ledgerpay.payment.domain.DailyAmountLimitRule;
import com.ledgerpay.payment.domain.LimitRule;
import com.ledgerpay.payment.domain.LimitRules;
import com.ledgerpay.payment.domain.SelfTransferRule;
import com.ledgerpay.payment.domain.SingleTransferMaxRule;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;

/**
 * Security rules, plus the two small beans that turn framework-free domain classes into beans.
 *
 * <p>payment-service is a resource server like account-service: customers call
 * {@code /api/v1/payments/**}; the operational actuator endpoints (refresh, circuit breakers)
 * are for administrators.
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    SecurityFilterChain paymentFilterChain(HttpSecurity http, LedgerPayJwtAuthenticationConverter jwtConverter,
                                           SecurityProblemHandler problems) throws Exception {
        return http
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers("/actuator/health/**", "/actuator/info").permitAll()
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        // changing limits at runtime and seeing circuit states is not for customers
                        .requestMatchers("/actuator/**").hasRole("ADMIN")
                        .requestMatchers("/api/v1/payments/**").hasRole("CUSTOMER")
                        .anyRequest().authenticated())
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtConverter))
                        .authenticationEntryPoint(problems)
                        .accessDeniedHandler(problems))
                .exceptionHandling(errors -> errors.authenticationEntryPoint(problems).accessDeniedHandler(problems))
                .addFilterAfter(new UserIdMdcFilter(), BearerTokenAuthenticationFilter.class)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable())
                .build();
    }

    /**
     * The limit rules that are in force, in the order they are checked. To add a rule: write a
     * class implementing {@link LimitRule} and add it to this list. Nothing else changes.
     */
    @Bean
    LimitRules limitRules() {
        List<LimitRule> rules = List.of(new SelfTransferRule(), new SingleTransferMaxRule(), new DailyAmountLimitRule());
        return new LimitRules(rules);
    }

    @Bean
    OpenAPI paymentServiceOpenApi() {
        return new OpenAPI()
                .info(new Info().title("LedgerPay payment-service").version("v1")
                        .description("Payments with idempotency keys, limits and recovery from unknown outcomes"))
                .components(new Components().addSecuritySchemes("bearer-jwt",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")));
    }
}
