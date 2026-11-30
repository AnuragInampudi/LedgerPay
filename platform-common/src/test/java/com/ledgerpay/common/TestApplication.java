package com.ledgerpay.common;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;

import com.ledgerpay.common.security.UserIdMdcFilter;

/**
 * A tiny application that exists only in the tests. platform-common is a library and has no
 * main class, so the Spring tests need something to boot: this plays the role of a service that
 * has platform-common on its classpath.
 */
@SpringBootApplication
public class TestApplication {

    /** Everything is open; the tests decide per request who the caller is. */
    @Bean
    SecurityFilterChain testSecurityFilterChain(HttpSecurity http) throws Exception {
        return http
                .csrf(csrf -> csrf.disable())
                .authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
                .addFilterAfter(new UserIdMdcFilter(), AnonymousAuthenticationFilter.class)
                .build();
    }
}
