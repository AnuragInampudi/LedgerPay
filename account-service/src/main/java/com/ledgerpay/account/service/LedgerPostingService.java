package com.ledgerpay.account.service;

import java.time.Clock;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ledgerpay.account.domain.Account;
import com.ledgerpay.account.domain.AccountType;
import com.ledgerpay.account.domain.AuditLogEntry.Action;
import com.ledgerpay.account.domain.JournalEntry;
import com.ledgerpay.account.domain.LedgerEntry;
import com.ledgerpay.account.domain.TransferResult;
import com.ledgerpay.account.domain.TransferResult.AccountNotActive;
import com.ledgerpay.account.domain.TransferResult.CurrencyMismatch;
import com.ledgerpay.account.domain.TransferResult.DestinationAccountNotFound;
import com.ledgerpay.account.domain.TransferResult.InsufficientFunds;
import com.ledgerpay.account.domain.TransferResult.NotOwner;
import com.ledgerpay.account.domain.TransferResult.Posted;
import com.ledgerpay.account.domain.TransferResult.SameAccount;
import com.ledgerpay.account.domain.TransferResult.SourceAccountNotFound;
import com.ledgerpay.account.repository.AccountRepository;
import com.ledgerpay.account.repository.JournalEntryRepository;
import com.ledgerpay.common.error.ConflictException;
import com.ledgerpay.common.money.Money;

/**
 * Moves money. Each public method is ONE database transaction: either the journal, both ledger
 * entries, both new balances and the audit row are all written, or none of them is.
 *
 * <h2>The two problems this class solves</h2>
 *
 * <b>1. Lost updates.</b> Two payments of 80 from an account holding 100, at the same moment.
 * Without protection both read "balance 100", both decide "enough", both write 20 - and 160
 * left an account that had 100. Fix: {@code SELECT ... FOR UPDATE} on the account row
 * (pessimistic lock). The second transaction waits until the first commits and then reads 20.
 *
 * <b>2. Deadlocks.</b> A pays B while B pays A. Transaction 1 locks A and waits for B;
 * transaction 2 locks B and waits for A; neither can ever continue. Fix: always lock the rows in
 * the same order - ascending ID - whoever is source or destination. Then both transactions try
 * A first, one gets it, the other waits, and a cycle cannot form.
 */
@Service
public class LedgerPostingService {

    /** The request to move money between two customer accounts. */
    public record TransferCommand(String reference, UUID sourceAccountPublicId, String destinationAccountNumber,
                                  Money amount, UUID initiatedByUserId, String description) {
    }

    /** The request to add sandbox money to a customer account from the system funding account. */
    public record DepositCommand(String reference, UUID accountPublicId, UUID ownerUserId, Money amount) {
    }

    private static final Logger log = LoggerFactory.getLogger(LedgerPostingService.class);

    private final AccountRepository accounts;
    private final JournalEntryRepository journals;
    private final AuditService auditService;
    private final Clock clock;

    public LedgerPostingService(AccountRepository accounts, JournalEntryRepository journals,
                                AuditService auditService, Clock clock) {
        this.accounts = accounts;
        this.journals = journals;
        this.auditService = auditService;
        this.clock = clock;
    }

    @Transactional
    public TransferResult transfer(TransferCommand command) {
        // Step 1 - idempotency. The same reference was already booked: answer with the original
        // result and book nothing. This is what makes a retry by the caller safe.
        Optional<Posted> alreadyPosted = findPosted(command.reference(), command.amount());
        if (alreadyPosted.isPresent()) {
            return alreadyPosted.get();
        }

        // Step 2 - find out WHICH rows to lock (IDs only; nothing is loaded yet).
        Optional<Long> sourceId = accounts.findIdByPublicId(command.sourceAccountPublicId());
        if (sourceId.isEmpty()) {
            return new SourceAccountNotFound();
        }
        Optional<Long> destinationId = accounts.findIdByAccountNumber(command.destinationAccountNumber());
        if (destinationId.isEmpty()) {
            return new DestinationAccountNotFound();
        }
        if (sourceId.get().equals(destinationId.get())) {
            return new SameAccount();
        }

        return post(command.reference(), JournalEntry.Type.TRANSFER, command.description(), sourceId.get(),
                destinationId.get(), command.amount(), command.initiatedByUserId(), true);
    }

    @Transactional
    public TransferResult deposit(DepositCommand command) {
        Optional<Posted> alreadyPosted = findPosted(command.reference(), command.amount());
        if (alreadyPosted.isPresent()) {
            return alreadyPosted.get();
        }

        Optional<Long> accountId = accounts.findIdByPublicId(command.accountPublicId());
        if (accountId.isEmpty()) {
            return new SourceAccountNotFound();
        }
        String currency = command.amount().currency().getCurrencyCode();
        Long fundingId = accounts.findIdByTypeAndCurrency(AccountType.SYSTEM_FUNDING, currency)
                .orElseThrow(() -> new IllegalStateException("No system funding account for " + currency));

        // A deposit is an ordinary journal: DEBIT the funding account, CREDIT the customer.
        return post(command.reference(), JournalEntry.Type.DEPOSIT, "Sandbox deposit", fundingId, accountId.get(),
                command.amount(), command.ownerUserId(), false);
    }

    /**
     * @param actorOwnsSource true for a transfer (the actor must own the account money leaves),
     *                        false for a deposit (the actor must own the account money arrives on)
     */
    private TransferResult post(String reference, JournalEntry.Type type, String description, Long sourceId,
                                Long destinationId, Money amount, UUID actor, boolean actorOwnsSource) {
        // Step 3 - lock both rows, ALWAYS in ascending ID order (deadlock prevention).
        Long firstId = Math.min(sourceId, destinationId);
        Long secondId = Math.max(sourceId, destinationId);
        Account first = accounts.lockById(firstId).orElseThrow();
        Account second = accounts.lockById(secondId).orElseThrow();
        Account source = firstId.equals(sourceId) ? first : second;
        Account destination = firstId.equals(sourceId) ? second : first;

        // Step 4 - check again now that we hold the locks. Two identical requests may both have
        // passed step 1; the second one waited for the lock, and by now the first has committed.
        Optional<Posted> postedMeanwhile = findPosted(reference, amount);
        if (postedMeanwhile.isPresent()) {
            return postedMeanwhile.get();
        }

        // Step 5 - business rules, on data that cannot change under us any more.
        Account ownedByActor = actorOwnsSource ? source : destination;
        if (!ownedByActor.isOwnedBy(actor)) {
            return new NotOwner();
        }
        if (!source.canTransact()) {
            return new AccountNotActive(source.maskedNumber(), source.getStatus());
        }
        if (!destination.canTransact()) {
            return new AccountNotActive(destination.maskedNumber(), destination.getStatus());
        }
        String currency = amount.currency().getCurrencyCode();
        if (!source.getCurrency().equals(currency)) {
            return new CurrencyMismatch(source.getCurrency(), currency);
        }
        if (!destination.getCurrency().equals(source.getCurrency())) {
            return new CurrencyMismatch(source.getCurrency(), destination.getCurrency());
        }
        if (!source.hasSufficientFunds(amount)) {
            return new InsufficientFunds(source.maskedNumber());
        }

        // Step 6 - book it. saveAndFlush sends the INSERT now, so a violation of the unique
        // REFERENCE constraint surfaces here and not at some later, harder-to-understand point.
        JournalEntry journal = JournalEntry.post(reference, type, description, source, destination, amount,
                actor.toString(), clock.instant());
        journals.saveAndFlush(journal);

        Action action = type == JournalEntry.Type.DEPOSIT ? Action.DEPOSIT : Action.TRANSFER;
        auditService.recordSuccess(actor.toString(), action, ownedByActor.getPublicId(),
                "%s %s %s from %s to %s".formatted(reference, amount.amount().toPlainString(), currency,
                        source.maskedNumber(), destination.maskedNumber()));

        log.info("Posted {} {}: {} -> {}", type, reference, source.maskedNumber(), destination.maskedNumber());
        return new Posted(journal.getPublicId(), reference, source.balance(), false);
    }

    /** Looks a posted journal up by reference. Used for replays and by payment-service's recovery job. */
    @Transactional(readOnly = true)
    public Optional<Posted> findPosted(String reference) {
        return journals.findByReference(reference).map(LedgerPostingService::toReplay);
    }

    /**
     * Same, but also checks that the replay asks for the same amount. A reference that comes back
     * with a different amount is not a retry - it is a bug or an attack, and must not be answered
     * with "already done".
     */
    private Optional<Posted> findPosted(String reference, Money amount) {
        Optional<JournalEntry> existing = journals.findByReference(reference);
        if (existing.isPresent() && !existing.get().amount().equals(amount)) {
            throw new ConflictException("REFERENCE_REUSED",
                    "Reference " + reference + " was already used for a different amount");
        }
        return existing.map(LedgerPostingService::toReplay);
    }

    private static Posted toReplay(JournalEntry journal) {
        LedgerEntry debit = journal.debitEntry();
        // the balance right after the original posting, not today's balance
        Money balanceAfter = new Money(debit.getBalanceAfter(), journal.amount().currency());
        return new Posted(journal.getPublicId(), journal.getReference(), balanceAfter, true);
    }
}
