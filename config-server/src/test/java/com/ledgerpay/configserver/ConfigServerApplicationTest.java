package com.ledgerpay.configserver;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Starts the real Config Server against the real {@code config-repo/} folder of this repository
 * (Maven runs tests from the module folder, so the default {@code ../config-repo} resolves).
 * A YAML mistake in config-repo therefore fails this test.
 */
@SpringBootTest(properties = {
    "CONFIG_SERVER_USER=test-client",
    "CONFIG_SERVER_PASSWORD=test-password"
})
@AutoConfigureMockMvc
class ConfigServerApplicationTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    @DisplayName("GET /payment-service/default returns the shared file and the service's own file")
    void servesPaymentServiceConfiguration() throws Exception {
        mockMvc.perform(get("/payment-service/default").with(httpBasic("test-client", "test-password")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name", is("payment-service")))
                // most specific file first: payment-service.yml overrides application.yml
                .andExpect(jsonPath("$.propertySources[0].name", containsString("payment-service.yml")))
                .andExpect(jsonPath("$.propertySources[0].source['ledgerpay.limits.daily-amount']", is("5000.00")))
                .andExpect(jsonPath("$.propertySources[0].source['ledgerpay.limits.single-transfer-max']", is("2000.00")))
                .andExpect(jsonPath("$.propertySources[*].name", hasItem(containsString("application.yml"))));
    }

    @Test
    @DisplayName("a profile adds its own file on top: /payment-service/docker includes application-docker.yml")
    void profileSpecificFileIsAdded() throws Exception {
        mockMvc.perform(get("/payment-service/docker").with(httpBasic("test-client", "test-password")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.propertySources[*].name", hasItem(containsString("application-docker.yml"))));
    }

    @Test
    void configurationWithoutCredentials_isRejected() throws Exception {
        mockMvc.perform(get("/payment-service/default"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void configurationWithWrongPassword_isRejected() throws Exception {
        mockMvc.perform(get("/payment-service/default").with(httpBasic("test-client", "wrong")))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("health is open, because Docker and Kubernetes probe it without credentials")
    void healthIsPublic() throws Exception {
        mockMvc.perform(get("/actuator/health/readiness"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("UP")));
    }
}
