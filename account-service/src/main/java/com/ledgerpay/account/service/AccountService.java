package com.ledgerpay.account.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ledgerpay.account.config.AccountProperties;
import com.ledgerpay.account.domain.Account;
import com.ledgerpay.account.domain.AccountNumberGenerator;
import com.ledgerpay.account.domain.AccountStatus;
import com.ledgerpay.account.domain.AccountType;
import com.ledgerpay.account.domain.AuditLogEntry.Action;
import com.ledgerpay.account.domain.LedgerEntry;
import com.ledgerpay.account.repository.AccountRepository;
import com.ledgerpay.account.repository.AccountRepository.AccountSummary;
import com.ledgerpay.account.repository.LedgerEntryRepository;
import com.ledgerpay.common.api.PageResponse;
import com.ledgerpay.common.error.BusinessRuleException;
import com.ledgerpay.common.error.NotFoundException;

/** Opening, reading and administering accounts. Moving money is in {@link TransferService}. */
@Service
public class AccountService {

    /** One line of an account statement. Built inside the transaction, so no entity leaves the service layer. */
    public record TransactionLine(String reference, String type, String description, String direction,
                                  BigDecimal amount, BigDecimal balanceAfter, Instant createdAt) {

        static TransactionLine of(LedgerEntry entry) {
            return new TransactionLine(entry.getJournal().getReference(), entry.getJournal().getType().name(),
                    entry.getJournal().getDescription(), entry.getDirection().name(), entry.getAmount(),
                    entry.getBalanceAfter(), entry.getCreatedAt());
        }
    }

    private static final Logger log = LoggerFactory.getLogger(AccountService.class);
    private static final int NUMBER_ATTEMPTS = 5;

    private final AccountRepository accounts;
    private final LedgerEntryRepository ledgerEntries;
    private final AccountNumberGenerator numberGenerator;
    private final AuditService auditService;
    private final AccountProperties properties;
    private final Clock clock;

    public AccountService(AccountRepository accounts, LedgerEntryRepository ledgerEntries,
                          AccountNumberGenerator numberGenerator, AuditService auditService,
                          AccountProperties properties, Clock clock) {
        this.accounts = accounts;
        this.ledgerEntries = ledgerEntries;
        this.numberGenerator = numberGenerator;
        this.auditService = auditService;
        this.properties = properties;
        this.clock = clock;
    }

    @Transactional
    public Account open(UUID ownerUserId, AccountType type, String currency, String nickname) {
        if (type.isSystem()) {
            throw new BusinessRuleException("INVALID_ACCOUNT_TYPE", "Customers cannot open system accounts");
        }
        if (!properties.supportedCurrencies().contains(currency)) {
            throw new BusinessRuleException("UNSUPPORTED_CURRENCY",
                    "Currency " + currency + " is not supported. Supported: " + properties.supportedCurrencies());
        }
        if (accounts.countByOwnerUserId(ownerUserId) >= properties.maxPerCustomer()) {
            throw new BusinessRuleException("ACCOUNT_LIMIT_REACHED",
                    "A customer can have at most " + properties.maxPerCustomer() + " accounts");
        }

        Account account = accounts.save(Account.open(ownerUserId, type, currency, nickname, newAccountNumber()));
        auditService.recordSuccess(ownerUserId.toString(), Action.ACCOUNT_OPENED, account.getPublicId(),
                type + " " + currency + " " + account.maskedNumber());
        log.info("Opened {} account {} for user {}", type, account.maskedNumber(), ownerUserId);
        return account;
    }

    /** Random numbers can collide; try a few times. The unique constraint is the final guard. */
    private String newAccountNumber() {
        for (int attempt = 0; attempt < NUMBER_ATTEMPTS; attempt++) {
            String candidate = numberGenerator.next();
            if (!accounts.existsByAccountNumber(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("Could not generate a free account number");
    }

    @Transactional(readOnly = true)
    public List<AccountSummary> listOwnedBy(UUID ownerUserId) {
        return accounts.findSummariesByOwner(ownerUserId);
    }

    /**
     * Returns the account only to its owner. Someone else's account and a non-existent account
     * give the same "not found": a 403 would confirm that the ID exists.
     */
    @Transactional(readOnly = true)
    public Account getOwned(UUID accountPublicId, UUID ownerUserId) {
        return accounts.findByPublicId(accountPublicId)
                .filter(account -> account.isOwnedBy(ownerUserId))
                .orElseThrow(AccountService::notFound);
    }

    /** For administrators and internal callers: no ownership check. */
    @Transactional(readOnly = true)
    public Account get(UUID accountPublicId) {
        return accounts.findByPublicId(accountPublicId).orElseThrow(AccountService::notFound);
    }

    @Transactional(readOnly = true)
    public PageResponse<TransactionLine> transactions(UUID accountPublicId, UUID ownerUserId, Instant from, Instant to,
                                                      int page, int size) {
        Account account = getOwned(accountPublicId, ownerUserId);
        Instant start = from != null ? from : Instant.EPOCH;
        Instant end = to != null ? to : clock.instant().plusSeconds(1);

        // newest first; ID as tie-breaker so the order is stable when timestamps are equal
        PageRequest pageRequest = PageRequest.of(page, size, Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id")));
        Page<LedgerEntry> entries = ledgerEntries.findStatement(account.getId(), start, end, pageRequest);

        List<TransactionLine> lines = entries.getContent().stream().map(TransactionLine::of).toList();
        return PageResponse.of(lines, page, size, entries.getTotalElements());
    }

    /**
     * Changes the status on behalf of an administrator, with OPTIMISTIC locking.
     *
     * <p>The admin read the account at some version and decided based on what they saw. If the
     * account was changed since (the version moved on), their decision may be outdated - we
     * refuse with 409 and they reload. Nothing is locked while a human thinks; the conflict is
     * detected at the moment of writing. Compare with the pessimistic lock used for transfers.
     *
     * @param expectedVersion the version the client saw, sent in the If-Match header
     */
    @Transactional
    public Account changeStatus(UUID accountPublicId, AccountStatus newStatus, String reason, int expectedVersion,
                                String adminUserId) {
        Account account = accounts.findByPublicId(accountPublicId).orElseThrow(AccountService::notFound);
        if (account.getVersion() != expectedVersion) {
            throw new OptimisticLockingFailureException("Account version is " + account.getVersion()
                    + " but the request expected " + expectedVersion);
        }
        AccountStatus oldStatus = account.getStatus();
        if (!oldStatus.canChangeTo(newStatus)) {
            throw new BusinessRuleException("INVALID_STATUS_TRANSITION",
                    "Account status cannot change from " + oldStatus + " to " + newStatus);
        }
        account.changeStatus(newStatus);
        // flush now so the returned entity already carries the incremented version; Hibernate also
        // repeats the version check in the UPDATE ... WHERE VERSION = ? for true concurrent writes
        accounts.saveAndFlush(account);
        auditService.recordSuccess(adminUserId, Action.STATUS_CHANGED, account.getPublicId(),
                oldStatus + " -> " + newStatus + (reason == null ? "" : ": " + reason));
        log.info("Account {} status {} -> {} by {}", account.maskedNumber(), oldStatus, newStatus, adminUserId);
        return account;
    }

    private static NotFoundException notFound() {
        return new NotFoundException("ACCOUNT_NOT_FOUND", "Account not found");
    }
}
