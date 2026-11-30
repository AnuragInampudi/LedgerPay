package com.ledgerpay.account.api;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.ledgerpay.account.api.AccountDtos.AccountOwnerResponse;
import com.ledgerpay.account.api.AccountDtos.TransferRequest;
import com.ledgerpay.account.api.AccountDtos.TransferResponse;
import com.ledgerpay.account.domain.Account;
import com.ledgerpay.account.domain.TransferResult;
import com.ledgerpay.account.domain.TransferResult.Posted;
import com.ledgerpay.account.service.AccountService;
import com.ledgerpay.account.service.LedgerPostingService.TransferCommand;
import com.ledgerpay.account.service.TransferService;
import com.ledgerpay.common.money.Money;

import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;

/**
 * Service-to-service endpoints, called only by payment-service.
 *
 * <p>Three things keep them internal: the gateway answers 404 for {@code /internal/**}; the
 * caller needs a token with scope {@code internal}, which only a registered service client can
 * obtain; and {@code @Hidden} keeps them out of the public OpenAPI document.
 */
@RestController
@RequestMapping("/internal/v1")
@PreAuthorize("hasAuthority('SCOPE_internal')")
@Hidden
public class InternalTransferController {

    private final TransferService transferService;
    private final AccountService accountService;

    public InternalTransferController(TransferService transferService, AccountService accountService) {
        this.transferService = transferService;
        this.accountService = accountService;
    }

    /**
     * Moves money. Idempotent on {@code reference}: the first call answers 201, a repeat with the
     * same reference answers 200 with the same result and books nothing. That is what allows
     * payment-service to retry safely after a timeout.
     */
    @PostMapping("/transfers")
    public ResponseEntity<TransferResponse> transfer(@Valid @RequestBody TransferRequest request) {
        TransferResult result = transferService.transfer(new TransferCommand(
                request.reference(), request.sourceAccountPublicId(), request.destinationAccountNumber(),
                Money.of(request.amount(), request.currency()), request.initiatedByUserId(), request.description()));

        TransferResultMapper.toRejection(result).ifPresent(rejection -> {
            throw rejection;
        });

        Posted posted = (Posted) result;
        HttpStatus status = posted.replayed() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(TransferResponse.of(posted));
    }

    /**
     * "Did this transfer happen?" - asked by payment-service after a timeout, when it does not
     * know whether its request arrived. 200 = it was booked; 404 = it was not.
     */
    @GetMapping("/transfers/{reference}")
    public ResponseEntity<TransferResponse> find(@PathVariable String reference) {
        return transferService.findPosted(reference)
                .map(posted -> ResponseEntity.ok(TransferResponse.of(posted)))
                .orElseThrow(() -> new com.ledgerpay.common.error.NotFoundException("TRANSFER_NOT_FOUND",
                        "No transfer with reference " + reference));
    }

    @GetMapping("/accounts/{accountId}/owner")
    public AccountOwnerResponse owner(@PathVariable UUID accountId) {
        Account account = accountService.get(accountId);
        return new AccountOwnerResponse(account.getPublicId(), account.getOwnerUserId(), account.getCurrency(),
                account.getStatus(), account.getAccountNumber());
    }
}
