package com.ledgerpay.account.api;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.MediaType;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.ledgerpay.account.config.SecurityConfig;
import com.ledgerpay.account.domain.Account;
import com.ledgerpay.account.domain.AccountStatus;
import com.ledgerpay.account.domain.AccountType;
import com.ledgerpay.account.domain.TransferResult;
import com.ledgerpay.account.domain.TransferResult.Posted;
import com.ledgerpay.account.service.AccountService;
import com.ledgerpay.account.service.AuditService;
import com.ledgerpay.account.service.TransferService;
import com.ledgerpay.common.autoconfigure.PlatformCommonAutoConfiguration;
import com.ledgerpay.common.error.NotFoundException;
import com.ledgerpay.common.money.Money;

/**
 * Web-layer slice: controllers, validation, security rules and error format, with the services
 * mocked. The question here is "who may call what, and what does a refusal look like".
 */
@WebMvcTest({AccountController.class, AdminAccountController.class, InternalTransferController.class})
@Import(SecurityConfig.class)
@ImportAutoConfiguration(PlatformCommonAutoConfiguration.class)
@ActiveProfiles("test")
class AccountApiWebMvcTest {

    private static final UUID ALICE = UUID.randomUUID();

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AccountService accountService;
    @MockitoBean
    private TransferService transferService;
    @MockitoBean
    private AuditService auditService;
    @MockitoBean
    private JwtDecoder jwtDecoder;

    private static RequestPostProcessor tokenWith(UUID subject, String... authorities) {
        List<GrantedAuthority> granted = List.of(authorities).stream()
                .<GrantedAuthority>map(SimpleGrantedAuthority::new).toList();
        return jwt().jwt(token -> token.subject(subject.toString())).authorities(granted);
    }

    private static RequestPostProcessor customer(UUID userId) {
        return tokenWith(userId, "ROLE_CUSTOMER");
    }

    private static Account aliceAccount() {
        return Account.open(ALICE, AccountType.CHECKING, "USD", "Everyday", "123456781236");
    }

    private static final String TRANSFER_BODY = """
            {"reference": "PAY-1", "sourceAccountPublicId": "%s", "destinationAccountNumber": "223456781235",
             "amount": "%s", "currency": "USD", "initiatedByUserId": "%s", "description": "rent"}
            """;

    @Nested
    @DisplayName("customer endpoints")
    class CustomerEndpoints {

        @Test
        void ownAccount_isReturnedWithMoneyAsStrings() throws Exception {
            Account account = aliceAccount();
            when(accountService.getOwned(account.getPublicId(), ALICE)).thenReturn(account);

            mockMvc.perform(get("/api/v1/accounts/{id}", account.getPublicId()).with(customer(ALICE)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.id", is(account.getPublicId().toString())))
                    .andExpect(jsonPath("$.balance.amount", is("0.00")))
                    .andExpect(jsonPath("$.balance.currency", is("USD")))
                    .andExpect(jsonPath("$.status", is("ACTIVE")));
        }

        @Test
        @DisplayName("another customer's account answers 404, not 403")
        void otherUsersAccount_is404() throws Exception {
            UUID bob = UUID.randomUUID();
            Account account = aliceAccount();
            when(accountService.getOwned(account.getPublicId(), bob))
                    .thenThrow(new NotFoundException("ACCOUNT_NOT_FOUND", "Account not found"));

            mockMvc.perform(get("/api/v1/accounts/{id}", account.getPublicId()).with(customer(bob)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.errorCode", is("ACCOUNT_NOT_FOUND")));
        }

        @Test
        void withoutToken_is401() throws Exception {
            mockMvc.perform(get("/api/v1/accounts")).andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.errorCode", is("UNAUTHENTICATED")));
        }

        @Test
        @DisplayName("a service token (scope internal, no role) cannot use customer endpoints")
        void serviceToken_cannotCallCustomerEndpoints() throws Exception {
            mockMvc.perform(get("/api/v1/accounts").with(tokenWith(UUID.randomUUID(), "SCOPE_internal")))
                    .andExpect(status().isForbidden());
        }

        @Test
        void openAccount_validatesTheBody() throws Exception {
            mockMvc.perform(post("/api/v1/accounts").with(customer(ALICE)).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"type\": \"CHECKING\", \"currency\": \"dollars\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.fieldErrors[*].field", hasItem("currency")));
            verifyNoInteractions(accountService);
        }

        @Test
        void openAccount_returns201() throws Exception {
            when(accountService.open(ALICE, AccountType.CHECKING, "USD", "Everyday")).thenReturn(aliceAccount());

            mockMvc.perform(post("/api/v1/accounts").with(customer(ALICE)).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"type\": \"CHECKING\", \"currency\": \"USD\", \"nickname\": \"Everyday\"}"))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.accountNumber", is("123456781236")));
        }

        @Test
        @DisplayName("an amount with 3 decimal places is rejected with 400")
        void deposit_withThreeDecimals_is400() throws Exception {
            mockMvc.perform(post("/api/v1/accounts/{id}/deposits", UUID.randomUUID()).with(customer(ALICE))
                            .header("Idempotency-Key", UUID.randomUUID())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"amount\": \"10.005\", \"currency\": \"USD\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.fieldErrors[0].field", is("amount")));
            verifyNoInteractions(transferService);
        }

        @Test
        void deposit_withoutIdempotencyKey_is400() throws Exception {
            mockMvc.perform(post("/api/v1/accounts/{id}/deposits", UUID.randomUUID()).with(customer(ALICE))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"amount\": \"10.00\", \"currency\": \"USD\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode", is("MISSING_HEADER")));
        }

        @Test
        @DisplayName("first deposit answers 201; a repeat answers 200 with Idempotent-Replayed: true")
        void deposit_firstCallAndReplay() throws Exception {
            Account account = aliceAccount();
            when(accountService.getOwned(account.getPublicId(), ALICE)).thenReturn(account);
            Posted first = new Posted(UUID.randomUUID(), "DEP-1", Money.of("-10.00", "USD"), false);
            Posted replay = new Posted(first.journalId(), "DEP-1", Money.of("-10.00", "USD"), true);
            when(transferService.deposit(any())).thenReturn(first, replay);
            String body = "{\"amount\": \"10.00\", \"currency\": \"USD\"}";
            UUID key = UUID.randomUUID();

            mockMvc.perform(post("/api/v1/accounts/{id}/deposits", account.getPublicId()).with(customer(ALICE))
                            .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isCreated())
                    .andExpect(header().doesNotExist("Idempotent-Replayed"));

            mockMvc.perform(post("/api/v1/accounts/{id}/deposits", account.getPublicId()).with(customer(ALICE))
                            .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Idempotent-Replayed", "true"))
                    .andExpect(jsonPath("$.journalId", is(first.journalId().toString())));
        }

        @Test
        void pageSizeAboveTheLimit_is400() throws Exception {
            mockMvc.perform(get("/api/v1/accounts/{id}/transactions", UUID.randomUUID()).param("size", "5000")
                            .with(customer(ALICE)))
                    .andExpect(status().isBadRequest());
        }
    }

    @Nested
    @DisplayName("internal endpoints")
    class InternalEndpoints {

        @Test
        @DisplayName("a customer token (no internal scope) gets 403 on /internal")
        void missingScope_is403() throws Exception {
            mockMvc.perform(post("/internal/v1/transfers").with(customer(ALICE)).contentType(MediaType.APPLICATION_JSON)
                            .content(TRANSFER_BODY.formatted(UUID.randomUUID(), "10.00", ALICE)))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.errorCode", is("ACCESS_DENIED")));
            verifyNoInteractions(transferService);
        }

        @Test
        void withoutToken_is401() throws Exception {
            mockMvc.perform(get("/internal/v1/transfers/PAY-1")).andExpect(status().isUnauthorized());
        }

        @Test
        void transfer_firstCall201_replay200() throws Exception {
            Posted first = new Posted(UUID.randomUUID(), "PAY-1", Money.of("90.00", "USD"), false);
            Posted replay = new Posted(first.journalId(), "PAY-1", Money.of("90.00", "USD"), true);
            when(transferService.transfer(any())).thenReturn(first, replay);
            String body = TRANSFER_BODY.formatted(UUID.randomUUID(), "10.00", ALICE);
            RequestPostProcessor service = tokenWith(UUID.randomUUID(), "SCOPE_internal");

            mockMvc.perform(post("/internal/v1/transfers").with(service).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.status", is("POSTED")))
                    .andExpect(jsonPath("$.reference", is("PAY-1")))
                    .andExpect(jsonPath("$.sourceBalanceAfter.amount", is("90.00")));
            mockMvc.perform(post("/internal/v1/transfers").with(service).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.journalId", is(first.journalId().toString())));
        }

        @Test
        void rejectedTransfer_is422WithTheBusinessErrorCode() throws Exception {
            when(transferService.transfer(any())).thenReturn(new TransferResult.InsufficientFunds("********1236"));

            mockMvc.perform(post("/internal/v1/transfers").with(tokenWith(UUID.randomUUID(), "SCOPE_internal"))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(TRANSFER_BODY.formatted(UUID.randomUUID(), "10.00", ALICE)))
                    .andExpect(status().isUnprocessableContent())
                    .andExpect(jsonPath("$.errorCode", is("INSUFFICIENT_FUNDS")));
        }

        @Test
        void lookup_knownReference200_unknown404() throws Exception {
            RequestPostProcessor service = tokenWith(UUID.randomUUID(), "SCOPE_internal");
            when(transferService.findPosted("PAY-1"))
                    .thenReturn(Optional.of(new Posted(UUID.randomUUID(), "PAY-1", Money.of("1.00", "USD"), true)));
            when(transferService.findPosted("PAY-2")).thenReturn(Optional.empty());

            mockMvc.perform(get("/internal/v1/transfers/PAY-1").with(service)).andExpect(status().isOk());
            mockMvc.perform(get("/internal/v1/transfers/PAY-2").with(service))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.errorCode", is("TRANSFER_NOT_FOUND")));
        }

        @Test
        void owner_returnsOwnerCurrencyAndStatus() throws Exception {
            Account account = aliceAccount();
            when(accountService.get(account.getPublicId())).thenReturn(account);

            mockMvc.perform(get("/internal/v1/accounts/{id}/owner", account.getPublicId())
                            .with(tokenWith(UUID.randomUUID(), "SCOPE_internal")))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.ownerUserId", is(ALICE.toString())))
                    .andExpect(jsonPath("$.currency", is("USD")))
                    .andExpect(jsonPath("$.accountNumber", is("123456781236")));
        }
    }

    @Nested
    @DisplayName("admin endpoints")
    class AdminEndpoints {

        @Test
        void customer_cannotChangeStatus() throws Exception {
            mockMvc.perform(patch("/api/v1/admin/accounts/{id}/status", UUID.randomUUID()).with(customer(ALICE))
                            .header("If-Match", "0").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"status\": \"FROZEN\"}"))
                    .andExpect(status().isForbidden());
        }

        @Test
        void admin_changesStatus_andGetsTheNewVersionAsETag() throws Exception {
            Account account = aliceAccount();
            account.changeStatus(AccountStatus.FROZEN);
            UUID admin = UUID.randomUUID();
            when(accountService.changeStatus(eq(account.getPublicId()), eq(AccountStatus.FROZEN), eq("check"), eq(3),
                    eq(admin.toString()))).thenReturn(account);

            mockMvc.perform(patch("/api/v1/admin/accounts/{id}/status", account.getPublicId())
                            .with(tokenWith(admin, "ROLE_ADMIN")).header("If-Match", "\"3\"")
                            .contentType(MediaType.APPLICATION_JSON).content("{\"status\": \"FROZEN\", \"reason\": \"check\"}"))
                    .andExpect(status().isOk())
                    .andExpect(header().exists("ETag"))
                    .andExpect(jsonPath("$.status", is("FROZEN")));
        }

        @Test
        @DisplayName("a stale If-Match version answers 409")
        void staleVersion_is409() throws Exception {
            when(accountService.changeStatus(any(), any(), any(), eq(1), any()))
                    .thenThrow(new OptimisticLockingFailureException("stale"));

            mockMvc.perform(patch("/api/v1/admin/accounts/{id}/status", UUID.randomUUID())
                            .with(tokenWith(UUID.randomUUID(), "ROLE_ADMIN")).header("If-Match", "1")
                            .contentType(MediaType.APPLICATION_JSON).content("{\"status\": \"FROZEN\"}"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.errorCode", is("CONCURRENT_MODIFICATION")));
        }

        @Test
        void missingIfMatch_is400_andNonNumericIs422() throws Exception {
            RequestPostProcessor admin = tokenWith(UUID.randomUUID(), "ROLE_ADMIN");

            mockMvc.perform(patch("/api/v1/admin/accounts/{id}/status", UUID.randomUUID()).with(admin)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"status\": \"FROZEN\"}"))
                    .andExpect(status().isBadRequest());
            mockMvc.perform(patch("/api/v1/admin/accounts/{id}/status", UUID.randomUUID()).with(admin)
                            .header("If-Match", "abc").contentType(MediaType.APPLICATION_JSON).content("{\"status\": \"FROZEN\"}"))
                    .andExpect(status().isUnprocessableContent())
                    .andExpect(jsonPath("$.errorCode", is("INVALID_IF_MATCH")));
        }

        @Test
        void auditTrail_isAdminOnly() throws Exception {
            UUID accountId = UUID.randomUUID();
            when(accountService.get(accountId)).thenReturn(aliceAccount());
            when(auditService.trailOf(accountId)).thenReturn(List.of());

            mockMvc.perform(get("/api/v1/admin/accounts/{id}/audit", accountId).with(customer(ALICE)))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/api/v1/admin/accounts/{id}/audit", accountId).with(tokenWith(UUID.randomUUID(), "ROLE_ADMIN")))
                    .andExpect(status().isOk());
        }
    }
}
