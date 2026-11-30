package com.ledgerpay.account.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.ledgerpay.account.api.AccountDtos.AccountResponse;
import com.ledgerpay.account.api.AccountDtos.AccountSummaryResponse;
import com.ledgerpay.account.api.AccountDtos.DepositRequest;
import com.ledgerpay.account.api.AccountDtos.DepositResponse;
import com.ledgerpay.account.api.AccountDtos.OpenAccountRequest;
import com.ledgerpay.account.domain.TransferResult;
import com.ledgerpay.account.domain.TransferResult.Posted;
import com.ledgerpay.account.service.AccountService;
import com.ledgerpay.account.service.AccountService.TransactionLine;
import com.ledgerpay.account.service.LedgerPostingService.DepositCommand;
import com.ledgerpay.account.service.TransferService;
import com.ledgerpay.common.api.PageResponse;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

/**
 * A customer's own accounts. The caller's identity always comes from the verified JWT
 * ({@code authentication.getName()} is the {@code sub} claim) - never from the request body or
 * the URL, where the caller could write anybody's ID.
 */
@RestController
@RequestMapping("/api/v1/accounts")
@Tag(name = "Accounts")
@SecurityRequirement(name = "bearer-jwt")
@Validated
public class AccountController {

    private final AccountService accountService;
    private final TransferService transferService;

    public AccountController(AccountService accountService, TransferService transferService) {
        this.accountService = accountService;
        this.transferService = transferService;
    }

    private static UUID userId(Authentication authentication) {
        return UUID.fromString(authentication.getName());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Open an account for the logged-in customer")
    public AccountResponse open(@Valid @RequestBody OpenAccountRequest request, Authentication authentication) {
        return AccountResponse.of(
                accountService.open(userId(authentication), request.type(), request.currency(), request.nickname()));
    }

    @GetMapping
    @Operation(summary = "The logged-in customer's accounts")
    public List<AccountSummaryResponse> list(Authentication authentication) {
        return accountService.listOwnedBy(userId(authentication)).stream().map(AccountSummaryResponse::of).toList();
    }

    @GetMapping("/{accountId}")
    @Operation(summary = "One account; 404 if it is not the caller's")
    public AccountResponse get(@PathVariable UUID accountId, Authentication authentication) {
        return AccountResponse.of(accountService.getOwned(accountId, userId(authentication)));
    }

    @GetMapping("/{accountId}/transactions")
    @Operation(summary = "Ledger entries of an account, newest first")
    public PageResponse<TransactionLine> transactions(
            @PathVariable UUID accountId,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            // an upper limit, so nobody can ask for a million rows in one request
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            Authentication authentication) {
        return accountService.transactions(accountId, userId(authentication), from, to, page, size);
    }

    /**
     * Sandbox top-up. Requires an {@code Idempotency-Key}: sending the same request again (for
     * example after a network timeout) does not add the money twice. The first call answers 201;
     * a repeat answers 200 with the header {@code Idempotent-Replayed: true} and the original result.
     */
    @PostMapping("/{accountId}/deposits")
    @Operation(summary = "Add sandbox money to an account (idempotent)")
    public ResponseEntity<DepositResponse> deposit(@PathVariable UUID accountId,
                                                   @RequestHeader("Idempotency-Key") UUID idempotencyKey,
                                                   @Valid @RequestBody DepositRequest request,
                                                   Authentication authentication) {
        TransferResult result = transferService.deposit(new DepositCommand(
                "DEP-" + idempotencyKey, accountId, userId(authentication), request.toMoney()));

        // Rejected? Throw the matching business exception; GlobalExceptionHandler formats it.
        TransferResultMapper.toRejection(result).ifPresent(rejection -> {
            throw rejection;
        });

        Posted posted = (Posted) result;
        DepositResponse body = new DepositResponse(posted.journalId(), posted.reference(),
                accountService.getOwned(accountId, userId(authentication)).balance());
        if (posted.replayed()) {
            return ResponseEntity.ok().header("Idempotent-Replayed", "true").body(body);
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(body);
    }
}
