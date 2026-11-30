package com.ledgerpay.payment.client;

import java.util.UUID;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

/**
 * The REST API of account-service, as a Java interface.
 *
 * <p><strong>OpenFeign</strong> generates the implementation at start-up: calling
 * {@code transfer(...)} sends {@code POST /internal/v1/transfers} with the argument as JSON and
 * turns the JSON answer into a {@code TransferResponse}. We write no HTTP code.
 *
 * <p>Where is account-service? {@code name} is its name in Eureka; the client-side load balancer
 * picks an instance. When {@code ledgerpay.clients.account-service.url} is set (Kubernetes,
 * tests), that URL is used instead and Eureka is not involved.
 *
 * <p>{@code configuration} adds what every call needs: the service token, the correlation ID and
 * the translation of error responses (see {@link AccountClientConfig}).
 */
@FeignClient(name = "account-service", url = "${ledgerpay.clients.account-service.url:}",
        configuration = AccountClientConfig.class)
public interface AccountClient {

    record TransferRequest(String reference, UUID sourceAccountPublicId, String destinationAccountNumber,
                           String amount, String currency, UUID initiatedByUserId, String description) {
    }

    /** Only the fields payment-service needs; unknown fields in the answer are ignored. */
    record TransferResponse(UUID journalId, String reference, String status) {
    }

    record AccountInfo(UUID accountId, UUID ownerUserId, String currency, String status, String accountNumber) {
    }

    @PostMapping("/internal/v1/transfers")
    TransferResponse transfer(@RequestBody TransferRequest request);

    @GetMapping("/internal/v1/transfers/{reference}")
    TransferResponse findTransfer(@PathVariable("reference") String reference);

    @GetMapping("/internal/v1/accounts/{accountId}/owner")
    AccountInfo accountInfo(@PathVariable("accountId") UUID accountId);
}
