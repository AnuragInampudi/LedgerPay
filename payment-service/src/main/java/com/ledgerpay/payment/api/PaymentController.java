package com.ledgerpay.payment.api;

import java.time.Instant;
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
import org.springframework.web.bind.annotation.RestController;

import com.ledgerpay.common.api.PageResponse;
import com.ledgerpay.payment.domain.PaymentStatus;
import com.ledgerpay.payment.service.PaymentService;
import com.ledgerpay.payment.service.PaymentService.LimitsView;
import com.ledgerpay.payment.service.PaymentService.PaymentCommand;
import com.ledgerpay.payment.service.PaymentService.PaymentResult;
import com.ledgerpay.payment.service.PaymentView;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** A customer's payments. The payer is always the user in the JWT, never a field of the request. */
@RestController
@RequestMapping("/api/v1/payments")
@Tag(name = "Payments")
@SecurityRequirement(name = "bearer-jwt")
@Validated
public class PaymentController {

    /** Body of POST /api/v1/payments. The amount is text with at most 2 decimal places. */
    public record CreatePaymentRequest(
            @NotNull UUID sourceAccountId,
            @Schema(example = "223456781235") @NotBlank @Pattern(regexp = "^\\d{12}$", message = "must be 12 digits")
            String destinationAccountNumber,
            @Schema(example = "250.00") @NotBlank
            @Pattern(regexp = "^\\d{1,13}(\\.\\d{1,2})?$", message = "must be a positive number with at most 2 decimal places")
            String amount,
            @Schema(example = "USD") @NotBlank @Pattern(regexp = "^[A-Z]{3}$", message = "must be a 3-letter ISO code")
            String currency,
            @Size(max = 200) String description) {
    }

    private final PaymentService paymentService;

    public PaymentController(PaymentService paymentService) {
        this.paymentService = paymentService;
    }

    private static UUID userId(Authentication authentication) {
        return UUID.fromString(authentication.getName());
    }

    /**
     * Creates a payment. The {@code Idempotency-Key} header (a UUID chosen by the client) is
     * required: if the client does not get our answer and sends the request again with the same
     * key, the money still moves only once and the client receives the original answer -
     * HTTP 200 and the header {@code Idempotent-Replayed: true} instead of 201.
     *
     * <p>The answer is 201 for every outcome of a NEW payment; read {@code status} in the body:
     * COMPLETED, FAILED (with failureCode) or PENDING_VERIFICATION (outcome not known yet).
     */
    @PostMapping
    @Operation(summary = "Pay from one of your accounts to an account number (idempotent)")
    public ResponseEntity<PaymentView> create(@RequestHeader("Idempotency-Key") UUID idempotencyKey,
                                              @Valid @RequestBody CreatePaymentRequest request,
                                              Authentication authentication) {
        PaymentResult result = paymentService.pay(userId(authentication), idempotencyKey,
                new PaymentCommand(request.sourceAccountId(), request.destinationAccountNumber(), request.amount(),
                        request.currency(), request.description()));

        if (result.replayed()) {
            return ResponseEntity.ok().header("Idempotent-Replayed", "true").body(result.payment());
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(result.payment());
    }

    /** Declared before "/{paymentId}" for the reader; Spring prefers the literal path anyway. */
    @GetMapping("/limits")
    @Operation(summary = "Daily limit, amount used today and what is left")
    public LimitsView limits(@RequestParam(defaultValue = "USD") @Pattern(regexp = "^[A-Z]{3}$") String currency,
                             Authentication authentication) {
        return paymentService.limits(userId(authentication), currency);
    }

    @GetMapping("/{paymentId}")
    @Operation(summary = "One payment; 404 if it is not the caller's")
    public PaymentView get(@PathVariable UUID paymentId, Authentication authentication) {
        return paymentService.get(paymentId, userId(authentication));
    }

    @GetMapping
    @Operation(summary = "The caller's payments, newest first, optionally filtered")
    public PageResponse<PaymentView> list(@RequestParam(required = false) PaymentStatus status,
                                          @RequestParam(required = false) Instant from,
                                          @RequestParam(required = false) Instant to,
                                          @RequestParam(defaultValue = "0") @Min(0) int page,
                                          @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
                                          Authentication authentication) {
        return paymentService.list(userId(authentication), status, from, to, page, size);
    }
}
