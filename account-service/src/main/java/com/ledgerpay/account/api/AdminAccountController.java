package com.ledgerpay.account.api;

import java.util.List;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.ledgerpay.account.api.AccountDtos.AccountResponse;
import com.ledgerpay.account.api.AccountDtos.AuditEntryResponse;
import com.ledgerpay.account.api.AccountDtos.ChangeStatusRequest;
import com.ledgerpay.account.domain.Account;
import com.ledgerpay.account.service.AccountService;
import com.ledgerpay.account.service.AuditService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;

/** Administration of any account. Protected by the URL rule and by {@code @PreAuthorize}. */
@RestController
@RequestMapping("/api/v1/admin/accounts")
@Tag(name = "Account administration")
@SecurityRequirement(name = "bearer-jwt")
@PreAuthorize("hasRole('ADMIN')")
public class AdminAccountController {

    private final AccountService accountService;
    private final AuditService auditService;

    public AdminAccountController(AccountService accountService, AuditService auditService) {
        this.accountService = accountService;
        this.auditService = auditService;
    }

    @GetMapping("/{accountId}")
    @Operation(summary = "Read any account; the ETag header carries its version")
    public ResponseEntity<AccountResponse> get(@PathVariable UUID accountId) {
        Account account = accountService.get(accountId);
        return ResponseEntity.ok().eTag(etag(account)).body(AccountResponse.of(account));
    }

    /**
     * {@code If-Match} carries the version the administrator last saw (HTTP's standard way of
     * saying "only if it has not changed since"). A stale version answers 409.
     */
    @PatchMapping("/{accountId}/status")
    @Operation(summary = "Freeze, unfreeze or close an account (optimistic locking via If-Match)")
    public ResponseEntity<AccountResponse> changeStatus(@PathVariable UUID accountId,
                                                        @RequestHeader("If-Match") String ifMatch,
                                                        @Valid @RequestBody ChangeStatusRequest request,
                                                        Authentication authentication) {
        Account account = accountService.changeStatus(accountId, request.status(), request.reason(),
                parseVersion(ifMatch), authentication.getName());
        return ResponseEntity.ok().eTag(etag(account)).body(AccountResponse.of(account));
    }

    @GetMapping("/{accountId}/audit")
    @Operation(summary = "Audit trail of an account, newest first")
    public List<AuditEntryResponse> audit(@PathVariable UUID accountId) {
        accountService.get(accountId); // 404 for an unknown account
        return auditService.trailOf(accountId).stream().map(AuditEntryResponse::of).toList();
    }

    private static String etag(Account account) {
        return "\"" + account.getVersion() + "\"";
    }

    /** Accepts the plain number {@code 3} as well as the quoted ETag form {@code "3"}. */
    private static int parseVersion(String ifMatch) {
        try {
            return Integer.parseInt(ifMatch.replace("\"", "").trim());
        } catch (NumberFormatException e) {
            throw new com.ledgerpay.common.error.BusinessRuleException("INVALID_IF_MATCH",
                    "If-Match must be the account version, e.g. \"3\"");
        }
    }
}
