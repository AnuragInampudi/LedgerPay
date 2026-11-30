package com.ledgerpay.auth.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;

/** Title and security schemes of the generated OpenAPI document (/v3/api-docs, /swagger-ui.html). */
@Configuration
public class OpenApiConfig {

    @Bean
    OpenAPI authServiceOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("LedgerPay auth-service")
                        .version("v1")
                        .description("Registration, login, RS256 access tokens, JWKS and service tokens"))
                .components(new Components()
                        // gives Swagger UI its "Authorize" button for a pasted JWT
                        .addSecuritySchemes("bearer-jwt", new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT"))
                        .addSecuritySchemes("service-client-basic", new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP).scheme("basic")));
    }
}
