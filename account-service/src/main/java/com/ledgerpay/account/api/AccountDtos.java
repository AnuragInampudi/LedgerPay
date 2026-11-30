package com.ledgerpay.account.api;

import java.time.Instant;
import java.util.Currency;
import java.util.UUID;

import com.ledgerpay.account.domain.Account;
import com.ledgerpay.account.domain.AccountStatus;
import com.ledgerpay.account.domain.AccountType;
import com.ledgerpay.account.domain.AuditLogEntry;
import com.ledgerpay.account.domain.TransferResult.Posted;
import com.ledgerpay.account.repository.AccountRepository.AccountSummary;
import com.ledgerpay.common.logging.Masking;
import com.ledgerpay.common.money.Money;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Request and response bodies of account-service. Entities are mapped to these in the controllers. */
public final class AccountDtos {

    /**
     * A positive amount with at most 2 decimal places, as text: "125.50", "10", "0.01".
     * More decimals, a sign, or scientific notation do not match and give HTTP 400.
     */
    public static final String AMOUNT_PATTERN = "^\\d{1,13}(\\.\\d{1,2})?$";
    public static final String AMOUNT_MESSAGE = "must be a positive number with at most 2 decimal places";
    public static final String CURRENCY_PATTERN = "^[A-Z]{3}$";

    private AccountDtos() {
        // holder for the nested records
    }

    public record OpenAccountRequest(
            @Schema(example = "CHECKING") @NotNull AccountType type,
            @Schema(example = "USD") @NotBlank @Pattern(regexp = CURRENCY_PATTERN, message = "must be a 3-letter ISO code") String currency,
            @Schema(example = "Everyday") @Size(max = 100) String nickname) {
    }

    /**
     * @param accountNumber the full number for the owner, a masked one in lists
     * @param version       send it back in the If-Match header when changing the status
     */
    public record AccountResponse(UUID id, String accountNumber, AccountType type, Money balance,
                                  AccountStatus status, String nickname, int version) {

        static AccountResponse of(Account account) {
            return new AccountResponse(account.getPublicId(), account.getAccountNumber(), account.getType(),
                    account.balance(), account.getStatus(), account.getNickname(), account.getVersion());
        }
    }

    public record AccountSummaryResponse(UUID id, String accountNumberMasked, AccountType type, Money balance,
                                         AccountStatus status, String nickname) {

        static AccountSummaryResponse of(AccountSummary summary) {
            return new AccountSummaryResponse(summary.publicId(), Masking.accountNumber(summary.accountNumber()),
                    summary.type(), new Money(summary.balance(), Currency.getInstance(summary.currency())),
                    summary.status(), summary.nickname());
        }
    }

    public record DepositRequest(
            @Schema(example = "1000.00") @NotBlank @Pattern(regexp = AMOUNT_PATTERN, message = AMOUNT_MESSAGE) String amount,
            @Schema(example = "USD") @NotBlank @Pattern(regexp = CURRENCY_PATTERN, message = "must be a 3-letter ISO code") String currency) {

        Money toMoney() {
            return Money.of(amount, currency);
        }
    }

    public record DepositResponse(UUID journalId, String reference, Money balanceAfter) {
    }

    public record ChangeStatusRequest(@NotNull AccountStatus status, @Size(max = 200) String reason) {
    }

    public record AuditEntryResponse(String actorUserId, String action, String outcome, String details,
                                     String correlationId, Instant createdAt) {

        static AuditEntryResponse of(AuditLogEntry entry) {
            return new AuditEntryResponse(entry.getActorUserId(), entry.getAction().name(), entry.getOutcome().name(),
                    entry.getDetails(), entry.getCorrelationId(), entry.getCreatedAt());
        }
    }

    /** Body of POST /internal/v1/transfers, sent by payment-service. */
    public record TransferRequest(
            @NotBlank @Size(max = 64) String reference,
            @NotNull UUID sourceAccountPublicId,
            @NotBlank @Pattern(regexp = "^\\d{12}$", message = "must be 12 digits") String destinationAccountNumber,
            @NotBlank @Pattern(regexp = AMOUNT_PATTERN, message = AMOUNT_MESSAGE) String amount,
            @NotBlank @Pattern(regexp = CURRENCY_PATTERN, message = "must be a 3-letter ISO code") String currency,
            @NotNull UUID initiatedByUserId,
            @Size(max = 200) String description) {
    }

    public record TransferResponse(UUID journalId, String reference, String status, Money sourceBalanceAfter) {

        static TransferResponse of(Posted posted) {
            return new TransferResponse(posted.journalId(), posted.reference(), "POSTED", posted.sourceBalanceAfter());
        }
    }

    /** For payment-service only (internal endpoint): it needs the number to refuse a payment to the same account. */
    public record AccountOwnerResponse(UUID accountId, UUID ownerUserId, String currency, AccountStatus status,
                                       String accountNumber) {
    }
}
