package com.ledgerpay.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.ledgerpay.batch.support.IntegrationTestSupport;

import tools.jackson.databind.json.JsonMapper;

/** The admin API end to end: HTTP request -> JobOperator -> job on Oracle -> status over HTTP. */
@SpringBootTest
@AutoConfigureMockMvc
class JobAdminApiIT extends IntegrationTestSupport {

    private static final String RECON_RUNS = "/api/v1/admin/jobs/dailyReconciliationJob/runs";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JsonMapper jsonMapper;

    private static RequestPostProcessor as(String authority) {
        List<GrantedAuthority> granted = List.of(new SimpleGrantedAuthority(authority));
        return jwt().jwt(token -> token.subject(UUID.randomUUID().toString())).authorities(granted);
    }

    private static RequestPostProcessor admin() {
        return as("ROLE_ADMIN");
    }

    private long start(String url, String body) throws Exception {
        String response = mockMvc.perform(post(url).with(admin()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        return jsonMapper.readTree(response).get("executionId").asLong();
    }

    @Test
    @DisplayName("start -> 202 with an execution ID; the status shows COMPLETED with step counters; recon result is readable")
    void startReconciliation_thenReadStatusAndResult() throws Exception {
        long system = ledger.systemAccount(Instant.parse("2026-10-01T08:00:00Z"));
        long alice = ledger.customerAccount(UUID.randomUUID().toString(), Instant.parse("2026-10-01T08:00:00Z"));
        ledger.transfer(system, alice, "100.00", Instant.parse("2026-10-02T10:00:00Z"));
        ledger.corruptBalance(alice, "1.50");
        String runTag = UUID.randomUUID().toString();
        String body = "{\"params\":{\"businessDate\":\"2026-10-15\",\"runTag\":\"" + runTag + "\"}}";

        long executionId = start(RECON_RUNS, body);
        assertThat(waitForEnd(executionId).getStatus()).isEqualTo(BatchStatus.COMPLETED);

        mockMvc.perform(get(RECON_RUNS + "/" + executionId).with(admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jobName", is("dailyReconciliationJob")))
                .andExpect(jsonPath("$.status", is("COMPLETED")))
                .andExpect(jsonPath("$.parameters.businessDate", is("2026-10-15")))
                .andExpect(jsonPath("$.steps", hasSize(4)))
                .andExpect(jsonPath("$.steps[*].name", hasItem("reconcileBalances")))
                .andExpect(jsonPath("$.steps[?(@.name == 'reconcileBalances')].readCount", hasItem(2)))
                .andExpect(jsonPath("$.steps[?(@.name == 'reconcileBalances')].writeCount", hasItem(1)));

        mockMvc.perform(get("/api/v1/admin/recon/runs").param("date", "2026-10-15").with(admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].run.status", is("COMPLETED")))
                .andExpect(jsonPath("$[0].run.accountsChecked", is(2)))
                .andExpect(jsonPath("$[0].run.mismatches", is(1)))
                .andExpect(jsonPath("$[0].discrepancies[0].type", is("BALANCE_MISMATCH")));

        // the same parameters again: that job instance is finished
        mockMvc.perform(post(RECON_RUNS).with(admin()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode", is("JOB_ALREADY_COMPLETED")));

        // and a completed run cannot be restarted
        mockMvc.perform(post(RECON_RUNS + "/" + executionId + "/restart").with(admin()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode", is("JOB_NOT_RESTARTABLE")));
    }

    @Test
    void startStatementJob_isAccepted() throws Exception {
        long executionId = start("/api/v1/admin/jobs/monthlyStatementJob/runs",
                "{\"params\":{\"period\":\"2026-10\",\"runTag\":\"" + UUID.randomUUID() + "\"}}");

        assertThat(waitForEnd(executionId).getStatus()).isEqualTo(BatchStatus.COMPLETED);
    }

    @Test
    void onlyAdministratorsMayUseTheApi() throws Exception {
        String body = "{\"params\":{\"businessDate\":\"2026-10-15\"}}";

        mockMvc.perform(post(RECON_RUNS).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode", is("UNAUTHENTICATED")));
        mockMvc.perform(post(RECON_RUNS).with(as("ROLE_CUSTOMER")).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/admin/recon/runs").param("date", "2026-10-15").with(as("ROLE_CUSTOMER")))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(RECON_RUNS + "/1").with(as("ROLE_SERVICE"))).andExpect(status().isForbidden());
    }

    @Test
    void mistakesAreAnsweredWithProblemDetails() throws Exception {
        mockMvc.perform(post("/api/v1/admin/jobs/noSuchJob/runs").with(admin())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"params\":{}}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode", is("JOB_NOT_FOUND")));

        mockMvc.perform(post(RECON_RUNS).with(admin())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"params\":{\"businessDate\":\"15/10/2026\"}}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.errorCode", is("INVALID_JOB_PARAMETERS")))
                .andExpect(jsonPath("$.correlationId").exists());

        mockMvc.perform(post(RECON_RUNS).with(admin())) // no body at all
                .andExpect(status().isUnprocessableContent());

        mockMvc.perform(get(RECON_RUNS + "/999999999").with(admin()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode", is("JOB_EXECUTION_NOT_FOUND")));

        mockMvc.perform(get("/api/v1/admin/recon/runs").param("date", "not-a-date").with(admin()))
                .andExpect(status().isBadRequest());
    }
}
