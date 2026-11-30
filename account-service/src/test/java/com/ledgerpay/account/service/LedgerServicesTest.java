package com.ledgerpay.account.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import com.ledgerpay.account.config.AccountProperties;
import com.ledgerpay.account.domain.Account;
import com.ledgerpay.account.domain.AccountNumberGenerator;
import com.ledgerpay.account.domain.AccountStatus;
import com.ledgerpay.account.domain.AccountType;
import com.ledgerpay.account.domain.AuditLogEntry;
import com.ledgerpay.account.domain.AuditLogEntry.Action;
import com.ledgerpay.account.domain.JournalEntry;
import com.ledgerpay.account.domain.TransferResult;
import com.ledgerpay.account.domain.TransferResult.Posted;
import com.ledgerpay.account.repository.AccountRepository;
import com.ledgerpay.account.repository.AuditLogRepository;
import com.ledgerpay.account.repository.JournalEntryRepository;
import com.ledgerpay.account.repository.LedgerEntryRepository;
import com.ledgerpay.account.service.AccountService.TransactionLine;
import com.ledgerpay.account.service.LedgerPostingService.DepositCommand;
import com.ledgerpay.account.service.LedgerPostingService.TransferCommand;
import com.ledgerpay.account.support.MutableClock;
import com.ledgerpay.common.api.PageResponse;
import com.ledgerpay.common.error.BusinessRuleException;
import com.ledgerpay.common.error.ConflictException;
import com.ledgerpay.common.error.NotFoundException;
import com.ledgerpay.common.money.Money;

/**
 * Mockito unit tests of the service layer: repositories are mocks, so these run without a
 * database and check the DECISIONS of each service. That the SQL, the locks and the constraints
 * really work is the job of {@code LedgerIT}.
 */
@ExtendWith(MockitoExtension.class)
class LedgerServicesTest {

    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");
    private static final UUID ALICE = UUID.randomUUID();
    private static final UUID BOB = UUID.randomUUID();

    @Mock
    private AccountRepository accounts;
    @Mock
    private JournalEntryRepository journals;
    @Mock
    private LedgerEntryRepository ledgerEntries;
    @Mock
    private AuditLogRepository auditLog;
    @Mock
    private AuditService auditService;

    private final MutableClock clock = new MutableClock(NOW);

    private static Money usd(String amount) {
        return Money.of(amount, "USD");
    }

    private static Account account(UUID owner, String currency, String number) {
        return Account.open(owner, AccountType.CHECKING, currency, null, number);
    }

    /** An account that already holds money (booked through a real journal, like in production). */
    private static Account funded(UUID owner, String number, String balance) {
        Account account = account(owner, "USD", number);
        Account funding = Account.open(Account.SYSTEM_OWNER, AccountType.SYSTEM_FUNDING, "USD", null, "900000000019");
        JournalEntry.post("SETUP-" + UUID.randomUUID(), JournalEntry.Type.DEPOSIT, null, funding, account,
                usd(balance), "test", NOW);
        return account;
    }

    @Nested
    @DisplayName("LedgerPostingService.transfer")
    class Transfer {

        private LedgerPostingService posting;
        private Account source;
        private Account destination;

        @BeforeEach
        void setUp() {
            posting = new LedgerPostingService(accounts, journals, auditService, clock);
            source = funded(ALICE, "123456781236", "100.00");
            destination = account(BOB, "USD", "223456781235");
        }

        private TransferCommand command(String amount) {
            return new TransferCommand("PAY-1", source.getPublicId(), destination.getAccountNumber(), usd(amount), ALICE, "rent");
        }

        /** Source has database ID {@code sourceId}, destination {@code destinationId}. */
        private void accountsExistWithIds(long sourceId, long destinationId) {
            when(journals.findByReference("PAY-1")).thenReturn(Optional.empty());
            when(accounts.findIdByPublicId(source.getPublicId())).thenReturn(Optional.of(sourceId));
            when(accounts.findIdByAccountNumber(destination.getAccountNumber())).thenReturn(Optional.of(destinationId));
            lenient().when(accounts.lockById(sourceId)).thenReturn(Optional.of(source));
            lenient().when(accounts.lockById(destinationId)).thenReturn(Optional.of(destination));
        }

        @Test
        void happyPath_booksTheJournalAndAuditsInTheSameTransaction() {
            accountsExistWithIds(1L, 2L);

            TransferResult result = posting.transfer(command("40.00"));

            assertThat(result).isInstanceOfSatisfying(Posted.class, posted -> {
                assertThat(posted.replayed()).isFalse();
                assertThat(posted.reference()).isEqualTo("PAY-1");
                assertThat(posted.sourceBalanceAfter()).isEqualTo(usd("60.00"));
            });
            assertThat(source.balance()).isEqualTo(usd("60.00"));
            assertThat(destination.balance()).isEqualTo(usd("40.00"));

            ArgumentCaptor<JournalEntry> saved = ArgumentCaptor.forClass(JournalEntry.class);
            verify(journals).saveAndFlush(saved.capture());
            assertThat(saved.getValue().isBalanced()).isTrue();
            assertThat(saved.getValue().getCreatedAt()).isEqualTo(NOW);
            verify(auditService).recordSuccess(eq(ALICE.toString()), eq(Action.TRANSFER), eq(source.getPublicId()),
                    contains("********1236"));
        }

        @Test
        @DisplayName("locks are taken in ascending ID order when the source has the smaller ID")
        void locksInAscendingOrder_sourceFirst() {
            accountsExistWithIds(1L, 2L);

            posting.transfer(command("1.00"));

            InOrder order = inOrder(accounts);
            order.verify(accounts).lockById(1L);
            order.verify(accounts).lockById(2L);
        }

        @Test
        @DisplayName("... and ALSO when the source has the larger ID: the order never depends on the direction")
        void locksInAscendingOrder_destinationFirst() {
            accountsExistWithIds(9L, 4L);

            TransferResult result = posting.transfer(command("1.00"));

            InOrder order = inOrder(accounts);
            order.verify(accounts).lockById(4L);
            order.verify(accounts).lockById(9L);
            assertThat(result.isPosted()).isTrue();
            assertThat(source.balance()).isEqualTo(usd("99.00")); // still debited from the right account
        }

        @Test
        void knownReference_isReplayedWithoutLockingOrBooking() {
            JournalEntry earlier = JournalEntry.post("PAY-1", JournalEntry.Type.TRANSFER, null, source, destination,
                    usd("40.00"), ALICE.toString(), NOW);
            when(journals.findByReference("PAY-1")).thenReturn(Optional.of(earlier));

            TransferResult result = posting.transfer(command("40.00"));

            assertThat(result).isInstanceOfSatisfying(Posted.class, posted -> {
                assertThat(posted.replayed()).isTrue();
                assertThat(posted.journalId()).isEqualTo(earlier.getPublicId());
                assertThat(posted.sourceBalanceAfter()).isEqualTo(usd("60.00"));
            });
            verify(accounts, never()).lockById(anyLong());
            verify(journals, never()).saveAndFlush(any());
        }

        @Test
        void knownReferenceWithAnotherAmount_isAConflict() {
            JournalEntry earlier = JournalEntry.post("PAY-1", JournalEntry.Type.TRANSFER, null, source, destination,
                    usd("40.00"), ALICE.toString(), NOW);
            when(journals.findByReference("PAY-1")).thenReturn(Optional.of(earlier));

            assertThatThrownBy(() -> posting.transfer(command("41.00"))).isInstanceOf(ConflictException.class);
        }

        @Test
        @DisplayName("a duplicate that passed the first check is caught by the second check after the lock")
        void referencePostedWhileWaitingForTheLock_isReplayed() {
            JournalEntry byTheOtherRequest = JournalEntry.post("PAY-1", JournalEntry.Type.TRANSFER, null,
                    funded(ALICE, "323456781234", "100.00"), account(BOB, "USD", "423456781233"), usd("40.00"), "x", NOW);
            accountsExistWithIds(1L, 2L);
            // first look: nothing; second look (after locking): the other request has committed
            when(journals.findByReference("PAY-1")).thenReturn(Optional.empty(), Optional.of(byTheOtherRequest));

            TransferResult result = posting.transfer(command("40.00"));

            assertThat(((Posted) result).replayed()).isTrue();
            verify(journals, never()).saveAndFlush(any());
            assertThat(source.balance()).isEqualTo(usd("100.00"));
        }

        @Test
        void unknownSource_unknownDestination_sameAccount() {
            when(journals.findByReference("PAY-1")).thenReturn(Optional.empty());
            when(accounts.findIdByPublicId(source.getPublicId())).thenReturn(Optional.empty());
            assertThat(posting.transfer(command("1.00"))).isInstanceOf(TransferResult.SourceAccountNotFound.class);

            when(accounts.findIdByPublicId(source.getPublicId())).thenReturn(Optional.of(1L));
            when(accounts.findIdByAccountNumber(destination.getAccountNumber())).thenReturn(Optional.empty());
            assertThat(posting.transfer(command("1.00"))).isInstanceOf(TransferResult.DestinationAccountNotFound.class);

            when(accounts.findIdByAccountNumber(destination.getAccountNumber())).thenReturn(Optional.of(1L));
            assertThat(posting.transfer(command("1.00"))).isInstanceOf(TransferResult.SameAccount.class);

            verify(accounts, never()).lockById(anyLong());
        }

        @Test
        void notTheOwner_isRejected() {
            accountsExistWithIds(1L, 2L);
            TransferCommand byBob = new TransferCommand("PAY-1", source.getPublicId(), destination.getAccountNumber(),
                    usd("1.00"), BOB, null);

            assertThat(posting.transfer(byBob)).isInstanceOf(TransferResult.NotOwner.class);
            verify(journals, never()).saveAndFlush(any());
        }

        @Test
        void frozenSourceOrDestination_isRejected() {
            accountsExistWithIds(1L, 2L);
            destination.changeStatus(AccountStatus.FROZEN);
            assertThat(posting.transfer(command("1.00"))).isInstanceOfSatisfying(TransferResult.AccountNotActive.class,
                    rejected -> assertThat(rejected.accountMasked()).isEqualTo("********1235"));

            destination.changeStatus(AccountStatus.ACTIVE);
            source.changeStatus(AccountStatus.CLOSED);
            assertThat(posting.transfer(command("1.00"))).isInstanceOfSatisfying(TransferResult.AccountNotActive.class,
                    rejected -> assertThat(rejected.status()).isEqualTo(AccountStatus.CLOSED));
        }

        @Test
        void wrongCurrency_isRejected() {
            accountsExistWithIds(1L, 2L);
            TransferCommand inEuro = new TransferCommand("PAY-1", source.getPublicId(), destination.getAccountNumber(),
                    Money.of("1.00", "EUR"), ALICE, null);
            assertThat(posting.transfer(inEuro)).isInstanceOf(TransferResult.CurrencyMismatch.class);

            destination = account(BOB, "EUR", "223456781235");
            when(accounts.lockById(2L)).thenReturn(Optional.of(destination));
            assertThat(posting.transfer(command("1.00"))).isInstanceOf(TransferResult.CurrencyMismatch.class);
        }

        @Test
        void insufficientFunds_isRejectedAndNothingChanges() {
            accountsExistWithIds(1L, 2L);

            assertThat(posting.transfer(command("100.01"))).isInstanceOfSatisfying(TransferResult.InsufficientFunds.class,
                    rejected -> assertThat(rejected.sourceAccountMasked()).isEqualTo("********1236"));

            assertThat(source.balance()).isEqualTo(usd("100.00"));
            verify(journals, never()).saveAndFlush(any());
            verifyNoInteractions(auditService);
        }
    }

    @Nested
    @DisplayName("LedgerPostingService.deposit")
    class Deposit {

        private LedgerPostingService posting;
        private Account customer;
        private Account funding;

        @BeforeEach
        void setUp() {
            posting = new LedgerPostingService(accounts, journals, auditService, clock);
            customer = account(ALICE, "USD", "123456781236");
            funding = Account.open(Account.SYSTEM_OWNER, AccountType.SYSTEM_FUNDING, "USD", null, "900000000019");
            lenient().when(journals.findByReference("DEP-1")).thenReturn(Optional.empty());
        }

        @Test
        void deposit_debitsTheFundingAccountAndCreditsTheCustomer() {
            when(accounts.findIdByPublicId(customer.getPublicId())).thenReturn(Optional.of(7L));
            when(accounts.findIdByTypeAndCurrency(AccountType.SYSTEM_FUNDING, "USD")).thenReturn(Optional.of(1L));
            when(accounts.lockById(1L)).thenReturn(Optional.of(funding));
            when(accounts.lockById(7L)).thenReturn(Optional.of(customer));

            TransferResult result = posting.deposit(new DepositCommand("DEP-1", customer.getPublicId(), ALICE, usd("500.00")));

            assertThat(result.isPosted()).isTrue();
            assertThat(customer.balance()).isEqualTo(usd("500.00"));
            assertThat(funding.balance()).isEqualTo(usd("-500.00"));
            verify(auditService).recordSuccess(eq(ALICE.toString()), eq(Action.DEPOSIT), eq(customer.getPublicId()), anyString());
        }

        @Test
        void depositToSomeoneElsesAccount_isRejected() {
            when(accounts.findIdByPublicId(customer.getPublicId())).thenReturn(Optional.of(7L));
            when(accounts.findIdByTypeAndCurrency(AccountType.SYSTEM_FUNDING, "USD")).thenReturn(Optional.of(1L));
            when(accounts.lockById(1L)).thenReturn(Optional.of(funding));
            when(accounts.lockById(7L)).thenReturn(Optional.of(customer));

            assertThat(posting.deposit(new DepositCommand("DEP-1", customer.getPublicId(), BOB, usd("500.00"))))
                    .isInstanceOf(TransferResult.NotOwner.class);
            assertThat(customer.balance().isZero()).isTrue();
        }

        @Test
        void unknownAccount_orMissingFundingAccount() {
            when(accounts.findIdByPublicId(customer.getPublicId())).thenReturn(Optional.empty());
            assertThat(posting.deposit(new DepositCommand("DEP-1", customer.getPublicId(), ALICE, usd("1.00"))))
                    .isInstanceOf(TransferResult.SourceAccountNotFound.class);

            when(accounts.findIdByPublicId(customer.getPublicId())).thenReturn(Optional.of(7L));
            when(accounts.findIdByTypeAndCurrency(AccountType.SYSTEM_FUNDING, "USD")).thenReturn(Optional.empty());
            assertThatThrownBy(() -> posting.deposit(new DepositCommand("DEP-1", customer.getPublicId(), ALICE, usd("1.00"))))
                    .isInstanceOf(IllegalStateException.class);
        }

        @Test
        void findPosted_unknownReference_isEmpty() {
            when(journals.findByReference("nope")).thenReturn(Optional.empty());

            assertThat(posting.findPosted("nope")).isEmpty();
        }
    }

    @Nested
    @DisplayName("TransferService (outside the transaction)")
    class Facade {

        @Mock
        private LedgerPostingService posting;

        private TransferService transferService;
        private final TransferCommand command =
                new TransferCommand("PAY-1", UUID.randomUUID(), "223456781235", usd("1.00"), ALICE, null);

        @BeforeEach
        void setUp() {
            transferService = new TransferService(posting, auditService);
        }

        @Test
        void postedResult_isReturnedAndNotAuditedAsRejection() {
            Posted posted = new Posted(UUID.randomUUID(), "PAY-1", usd("9.00"), false);
            when(posting.transfer(command)).thenReturn(posted);

            assertThat(transferService.transfer(command)).isSameAs(posted);
            verifyNoInteractions(auditService);
        }

        @Test
        void rejectedResult_isAuditedWithItsReason() {
            when(posting.transfer(command)).thenReturn(new TransferResult.InsufficientFunds("********1236"));

            transferService.transfer(command);

            verify(auditService).recordRejection(eq(ALICE.toString()), eq(Action.TRANSFER),
                    eq(command.sourceAccountPublicId()), contains("InsufficientFunds"));
        }

        @Test
        @DisplayName("losing the duplicate-reference race still answers 'posted' with the winner's journal")
        void uniqueConstraintViolation_returnsTheWinnersResult() {
            Posted winner = new Posted(UUID.randomUUID(), "PAY-1", usd("9.00"), true);
            when(posting.transfer(command)).thenThrow(new DataIntegrityViolationException("UK_JOURNAL_REFERENCE"));
            when(posting.findPosted("PAY-1")).thenReturn(Optional.of(winner));

            assertThat(transferService.transfer(command)).isSameAs(winner);
        }

        @Test
        void otherIntegrityViolation_isNotSwallowed() {
            when(posting.transfer(command)).thenThrow(new DataIntegrityViolationException("something else"));
            when(posting.findPosted("PAY-1")).thenReturn(Optional.empty());

            assertThatThrownBy(() -> transferService.transfer(command)).isInstanceOf(DataIntegrityViolationException.class);
        }

        @Test
        void deposit_behavesTheSameWay() {
            DepositCommand deposit = new DepositCommand("DEP-1", UUID.randomUUID(), ALICE, usd("5.00"));
            Posted winner = new Posted(UUID.randomUUID(), "DEP-1", usd("5.00"), true);
            when(posting.deposit(deposit)).thenThrow(new DataIntegrityViolationException("dup"));
            when(posting.findPosted("DEP-1")).thenReturn(Optional.of(winner));
            assertThat(transferService.deposit(deposit)).isSameAs(winner);

            DepositCommand rejected = new DepositCommand("DEP-2", UUID.randomUUID(), ALICE, usd("5.00"));
            when(posting.deposit(rejected)).thenReturn(new TransferResult.NotOwner());
            transferService.deposit(rejected);
            verify(auditService).recordRejection(eq(ALICE.toString()), eq(Action.DEPOSIT), eq(rejected.accountPublicId()),
                    contains("NotOwner"));

            when(posting.findPosted("x")).thenReturn(Optional.empty());
            assertThat(transferService.findPosted("x")).isEmpty();
        }
    }

    @Nested
    @DisplayName("AccountService")
    class Accounts {

        private AccountService accountService;

        @BeforeEach
        void setUp() {
            accountService = new AccountService(accounts, ledgerEntries, new AccountNumberGenerator(new Random(1)),
                    auditService, new AccountProperties(5, List.of("USD", "EUR", "INR")), clock);
        }

        @Test
        void open_savesAnActiveAccountWithAValidNumber_andAudits() {
            when(accounts.countByOwnerUserId(ALICE)).thenReturn(0L);
            when(accounts.existsByAccountNumber(anyString())).thenReturn(false);
            when(accounts.save(any(Account.class))).thenAnswer(call -> call.getArgument(0));

            Account opened = accountService.open(ALICE, AccountType.SAVINGS, "EUR", "Holiday");

            assertThat(opened.getStatus()).isEqualTo(AccountStatus.ACTIVE);
            assertThat(opened.getCurrency()).isEqualTo("EUR");
            assertThat(com.ledgerpay.common.util.Luhn.isValid(opened.getAccountNumber())).isTrue();
            verify(auditService).recordSuccess(eq(ALICE.toString()), eq(Action.ACCOUNT_OPENED), eq(opened.getPublicId()), anyString());
        }

        @Test
        void open_retriesWhenTheGeneratedNumberIsTaken() {
            when(accounts.countByOwnerUserId(ALICE)).thenReturn(0L);
            when(accounts.existsByAccountNumber(anyString())).thenReturn(true, true, false);
            when(accounts.save(any(Account.class))).thenAnswer(call -> call.getArgument(0));

            accountService.open(ALICE, AccountType.CHECKING, "USD", null);

            verify(accounts, times(3)).existsByAccountNumber(anyString());
        }

        @Test
        void open_givesUpWhenNoFreeNumberIsFound() {
            when(accounts.countByOwnerUserId(ALICE)).thenReturn(0L);
            when(accounts.existsByAccountNumber(anyString())).thenReturn(true);

            assertThatThrownBy(() -> accountService.open(ALICE, AccountType.CHECKING, "USD", null))
                    .isInstanceOf(IllegalStateException.class);
        }

        @Test
        void open_refusesSystemTypeUnsupportedCurrencyAndTheSixthAccount() {
            assertThatThrownBy(() -> accountService.open(ALICE, AccountType.SYSTEM_FUNDING, "USD", null))
                    .isInstanceOf(BusinessRuleException.class).hasMessageContaining("system");
            assertThatThrownBy(() -> accountService.open(ALICE, AccountType.CHECKING, "GBP", null))
                    .isInstanceOf(BusinessRuleException.class).hasMessageContaining("GBP");

            when(accounts.countByOwnerUserId(ALICE)).thenReturn(5L);
            assertThatThrownBy(() -> accountService.open(ALICE, AccountType.CHECKING, "USD", null))
                    .isInstanceOfSatisfying(BusinessRuleException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo("ACCOUNT_LIMIT_REACHED"));
            verify(accounts, never()).save(any());
        }

        @Test
        @DisplayName("someone else's account and a missing account give the same NotFound")
        void getOwned_hidesOtherPeoplesAccounts() {
            Account alices = account(ALICE, "USD", "123456781236");
            when(accounts.findByPublicId(alices.getPublicId())).thenReturn(Optional.of(alices));
            UUID unknown = UUID.randomUUID();
            when(accounts.findByPublicId(unknown)).thenReturn(Optional.empty());

            assertThat(accountService.getOwned(alices.getPublicId(), ALICE)).isSameAs(alices);
            assertThatThrownBy(() -> accountService.getOwned(alices.getPublicId(), BOB))
                    .isInstanceOf(NotFoundException.class).hasMessage("Account not found");
            assertThatThrownBy(() -> accountService.getOwned(unknown, ALICE))
                    .isInstanceOf(NotFoundException.class).hasMessage("Account not found");
            assertThat(accountService.get(alices.getPublicId())).isSameAs(alices);
            assertThatThrownBy(() -> accountService.get(unknown)).isInstanceOf(NotFoundException.class);
        }

        @Test
        void listOwnedBy_delegatesToTheProjectionQuery() {
            when(accounts.findSummariesByOwner(ALICE)).thenReturn(List.of());

            assertThat(accountService.listOwnedBy(ALICE)).isEmpty();
        }

        @Test
        void changeStatus_withTheCurrentVersion_changesAndAudits() {
            Account target = account(ALICE, "USD", "123456781236");
            when(accounts.findByPublicId(target.getPublicId())).thenReturn(Optional.of(target));

            accountService.changeStatus(target.getPublicId(), AccountStatus.FROZEN, "fraud check", 0, "admin-1");

            assertThat(target.getStatus()).isEqualTo(AccountStatus.FROZEN);
            verify(accounts).saveAndFlush(target);
            verify(auditService).recordSuccess(eq("admin-1"), eq(Action.STATUS_CHANGED), eq(target.getPublicId()),
                    eq("ACTIVE -> FROZEN: fraud check"));
        }

        @Test
        void changeStatus_withAStaleVersion_isAnOptimisticLockFailure() {
            Account target = account(ALICE, "USD", "123456781236");
            when(accounts.findByPublicId(target.getPublicId())).thenReturn(Optional.of(target));

            assertThatThrownBy(() -> accountService.changeStatus(target.getPublicId(), AccountStatus.FROZEN, null, 7, "admin-1"))
                    .isInstanceOf(OptimisticLockingFailureException.class);
            assertThat(target.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        }

        @Test
        void changeStatus_illegalTransition_isABusinessError() {
            Account target = account(ALICE, "USD", "123456781236");
            target.changeStatus(AccountStatus.CLOSED);
            when(accounts.findByPublicId(target.getPublicId())).thenReturn(Optional.of(target));

            assertThatThrownBy(() -> accountService.changeStatus(target.getPublicId(), AccountStatus.ACTIVE, null, 0, "admin-1"))
                    .isInstanceOfSatisfying(BusinessRuleException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo("INVALID_STATUS_TRANSITION"));
            verify(accounts, never()).saveAndFlush(any());
        }

        @Test
        void transactions_mapsEntriesToLinesAndBuildsThePage() {
            Account alices = funded(ALICE, "123456781236", "100.00");
            Account bobs = account(BOB, "USD", "223456781235");
            JournalEntry journal = JournalEntry.post("PAY-9", JournalEntry.Type.TRANSFER, "rent", alices, bobs,
                    usd("30.00"), ALICE.toString(), NOW);
            when(accounts.findByPublicId(alices.getPublicId())).thenReturn(Optional.of(alices));
            when(ledgerEntries.findStatement(any(), any(), any(), any(Pageable.class)))
                    .thenReturn(new PageImpl<>(List.of(journal.debitEntry()), Pageable.ofSize(20), 41));

            PageResponse<TransactionLine> page = accountService.transactions(alices.getPublicId(), ALICE, null, null, 0, 20);

            assertThat(page.totalElements()).isEqualTo(41);
            assertThat(page.totalPages()).isEqualTo(3);
            TransactionLine line = page.content().get(0);
            assertThat(line.reference()).isEqualTo("PAY-9");
            assertThat(line.type()).isEqualTo("TRANSFER");
            assertThat(line.description()).isEqualTo("rent");
            assertThat(line.direction()).isEqualTo("DEBIT");
            assertThat(line.amount()).isEqualByComparingTo("30.00");
            assertThat(line.balanceAfter()).isEqualByComparingTo("70.00");
        }
    }

    @Nested
    @DisplayName("AuditService")
    class Audit {

        @Test
        void writesSuccessAndRejectionRowsWithTheCurrentTime() {
            AuditService audit = new AuditService(auditLog, clock);
            UUID accountId = UUID.randomUUID();

            audit.recordSuccess("user-1", Action.TRANSFER, accountId, "ok");
            audit.recordRejection("user-1", Action.TRANSFER, accountId, "refused");

            ArgumentCaptor<AuditLogEntry> rows = ArgumentCaptor.forClass(AuditLogEntry.class);
            verify(auditLog, times(2)).save(rows.capture());
            assertThat(rows.getAllValues()).extracting(row -> row.getOutcome().name()).containsExactly("SUCCESS", "REJECTED");
            assertThat(rows.getAllValues()).allSatisfy(row -> {
                assertThat(row.getEntityType()).isEqualTo("Account");
                assertThat(row.getEntityId()).isEqualTo(accountId.toString());
                assertThat(row.getCreatedAt()).isEqualTo(NOW);
                assertThat(row.getActorUserId()).isEqualTo("user-1");
            });

            when(auditLog.findByEntityTypeAndEntityIdOrderByCreatedAtDescIdDesc("Account", accountId.toString()))
                    .thenReturn(rows.getAllValues());
            assertThat(audit.trailOf(accountId)).hasSize(2);
        }
    }
}
