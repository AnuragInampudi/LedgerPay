package com.ledgerpay.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import com.ledgerpay.account.domain.Account;
import com.ledgerpay.account.domain.AccountStatus;
import com.ledgerpay.account.domain.AccountType;
import com.ledgerpay.account.domain.TransferResult;
import com.ledgerpay.account.domain.TransferResult.InsufficientFunds;
import com.ledgerpay.account.domain.TransferResult.Posted;
import com.ledgerpay.account.repository.LedgerEntryRepository;
import com.ledgerpay.account.service.AccountService;
import com.ledgerpay.account.service.AccountService.TransactionLine;
import com.ledgerpay.account.service.AuditService;
import com.ledgerpay.account.service.LedgerPostingService.DepositCommand;
import com.ledgerpay.account.service.LedgerPostingService.TransferCommand;
import com.ledgerpay.account.service.TransferService;
import com.ledgerpay.account.support.IntegrationTestSupport;
import com.ledgerpay.common.api.PageResponse;
import com.ledgerpay.common.error.ConflictException;
import com.ledgerpay.common.money.Money;

import jakarta.persistence.EntityManagerFactory;

/**
 * The ledger against a real Oracle database, including the tests that matter most in this
 * project: many transfers AT THE SAME TIME must never lose money, create money, overdraw an
 * account or deadlock.
 *
 * <p>Concurrency bugs do not show up in single-threaded tests. Here each transfer runs on its own
 * virtual thread, and a {@link CountDownLatch} holds them all back until every one is ready, so
 * they hit the database together.
 */
@SpringBootTest(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
class LedgerIT extends IntegrationTestSupport {

    @Autowired
    private AccountService accountService;
    @Autowired
    private TransferService transferService;
    @Autowired
    private AuditService auditService;
    @Autowired
    private LedgerEntryRepository ledgerEntries;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @Autowired
    private EntityManagerFactory entityManagerFactory;

    private static Money usd(String amount) {
        return Money.of(amount, "USD");
    }

    /** A new customer with one USD account holding {@code balance}. */
    private Account fundedAccount(UUID owner, String balance) {
        Account account = accountService.open(owner, AccountType.CHECKING, "USD", "test");
        if (new BigDecimal(balance).signum() > 0) {
            TransferResult deposit = transferService.deposit(
                    new DepositCommand("DEP-" + UUID.randomUUID(), account.getPublicId(), owner, usd(balance)));
            assertThat(deposit).isInstanceOf(Posted.class);
        }
        return account;
    }

    private TransferCommand transfer(Account from, Account to, String amount) {
        return new TransferCommand("PAY-" + UUID.randomUUID(), from.getPublicId(), to.getAccountNumber(),
                usd(amount), from.getOwnerUserId(), "test transfer");
    }

    private BigDecimal balanceOf(Account account) {
        return jdbcTemplate.queryForObject("SELECT BALANCE FROM ACCOUNTS WHERE ID = ?", BigDecimal.class, account.getId());
    }

    /** Runs all tasks at the same moment, each on its own virtual thread, and returns their results. */
    private <T> List<T> runConcurrently(List<Callable<T>> tasks) throws Exception {
        CountDownLatch startSignal = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> task : tasks) {
                futures.add(executor.submit(() -> {
                    startSignal.await(); // wait here until every task has been submitted
                    return task.call();
                }));
            }
            startSignal.countDown(); // go!
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                // a deadlock would show up as a timeout here instead of hanging the build
                results.add(future.get(120, TimeUnit.SECONDS));
            }
            return results;
        }
    }

    @Test
    void deposit_thenTransfer_movesMoneyAndWritesBalancedEntries() {
        Account alice = fundedAccount(UUID.randomUUID(), "1000.00");
        Account bob = fundedAccount(UUID.randomUUID(), "0");

        TransferResult result = transferService.transfer(transfer(alice, bob, "250.00"));

        assertThat(result).isInstanceOfSatisfying(Posted.class, posted -> {
            assertThat(posted.replayed()).isFalse();
            assertThat(posted.sourceBalanceAfter()).isEqualTo(usd("750.00"));
        });
        assertThat(balanceOf(alice)).isEqualByComparingTo("750.00");
        assertThat(balanceOf(bob)).isEqualByComparingTo("250.00");
        // the stored balance equals what the ledger entries add up to
        assertThat(ledgerEntries.ledgerBalance(alice.getId())).isEqualByComparingTo("750.00");
        assertThat(ledgerEntries.ledgerBalance(bob.getId())).isEqualByComparingTo("250.00");
    }

    @Test
    @DisplayName("100 parallel transfers of 10.00 from an account holding 1000.00: all succeed, balance is exactly 0")
    void hundredParallelTransfers_drainTheAccountExactly() throws Exception {
        Account source = fundedAccount(UUID.randomUUID(), "1000.00");
        Account destination = fundedAccount(UUID.randomUUID(), "0");

        List<Callable<TransferResult>> tasks = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            tasks.add(() -> transferService.transfer(transfer(source, destination, "10.00")));
        }
        List<TransferResult> results = runConcurrently(tasks);

        assertThat(results).hasSize(100).allMatch(TransferResult::isPosted);
        assertThat(balanceOf(source)).isEqualByComparingTo("0");
        assertThat(balanceOf(destination)).isEqualByComparingTo("1000.00");
        assertThat(ledgerEntries.ledgerBalance(source.getId())).isEqualByComparingTo("0");
        assertThat(ledgerEntries.ledgerBalance(destination.getId())).isEqualByComparingTo("1000.00");
    }

    @Test
    @DisplayName("150 parallel transfers of 10.00 from 1000.00: exactly 100 succeed, 50 are refused, never negative")
    void moreTransfersThanMoney_neverOverdraw() throws Exception {
        Account source = fundedAccount(UUID.randomUUID(), "1000.00");
        Account destination = fundedAccount(UUID.randomUUID(), "0");

        List<Callable<TransferResult>> tasks = new ArrayList<>();
        for (int i = 0; i < 150; i++) {
            tasks.add(() -> transferService.transfer(transfer(source, destination, "10.00")));
        }
        List<TransferResult> results = runConcurrently(tasks);

        assertThat(results.stream().filter(TransferResult::isPosted)).hasSize(100);
        assertThat(results.stream().filter(InsufficientFunds.class::isInstance)).hasSize(50);
        assertThat(balanceOf(source)).isEqualByComparingTo("0");
        assertThat(balanceOf(destination)).isEqualByComparingTo("1000.00");
    }

    @Test
    @DisplayName("50 transfers A->B and 50 transfers B->A at the same time: no deadlock (lock ordering)")
    void transfersInBothDirections_doNotDeadlock() throws Exception {
        Account a = fundedAccount(UUID.randomUUID(), "1000.00");
        Account b = fundedAccount(UUID.randomUUID(), "1000.00");

        List<Callable<TransferResult>> tasks = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            tasks.add(() -> transferService.transfer(transfer(a, b, "7.00")));
            tasks.add(() -> transferService.transfer(transfer(b, a, "3.00")));
        }
        List<TransferResult> results = runConcurrently(tasks);

        assertThat(results).hasSize(100).allMatch(TransferResult::isPosted);
        // A sent 50 x 7 and received 50 x 3
        assertThat(balanceOf(a)).isEqualByComparingTo("800.00");
        assertThat(balanceOf(b)).isEqualByComparingTo("1200.00");
        // money was only moved: the total is unchanged
        assertThat(balanceOf(a).add(balanceOf(b))).isEqualByComparingTo("2000.00");
    }

    @Test
    @DisplayName("the same reference sent 20 times at once creates exactly one journal")
    void sameReferenceConcurrently_isPostedOnce() throws Exception {
        Account source = fundedAccount(UUID.randomUUID(), "1000.00");
        Account destination = fundedAccount(UUID.randomUUID(), "0");
        TransferCommand command = transfer(source, destination, "25.00");

        List<Callable<TransferResult>> tasks = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            tasks.add(() -> transferService.transfer(command));
        }
        List<TransferResult> results = runConcurrently(tasks);

        assertThat(results).hasSize(20).allMatch(TransferResult::isPosted);
        assertThat(results.stream().map(Posted.class::cast).map(Posted::journalId).distinct()).hasSize(1);
        assertThat(results.stream().map(Posted.class::cast).filter(posted -> !posted.replayed())).hasSize(1);
        Integer journals = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM JOURNAL_ENTRIES WHERE REFERENCE = ?", Integer.class, command.reference());
        assertThat(journals).isEqualTo(1);
        assertThat(balanceOf(source)).isEqualByComparingTo("975.00");
        assertThat(balanceOf(destination)).isEqualByComparingTo("25.00");
    }

    @Test
    void replay_returnsTheOriginalResult_evenAfterTheBalanceChanged() {
        Account source = fundedAccount(UUID.randomUUID(), "100.00");
        Account destination = fundedAccount(UUID.randomUUID(), "0");
        TransferCommand first = transfer(source, destination, "40.00");
        transferService.transfer(first);
        transferService.transfer(transfer(source, destination, "10.00"));

        TransferResult replay = transferService.transfer(first);

        assertThat(replay).isInstanceOfSatisfying(Posted.class, posted -> {
            assertThat(posted.replayed()).isTrue();
            // the balance right after the ORIGINAL posting, not the current 50.00
            assertThat(posted.sourceBalanceAfter()).isEqualTo(usd("60.00"));
        });
        assertThat(balanceOf(source)).isEqualByComparingTo("50.00");
        assertThat(transferService.findPosted(first.reference())).isPresent();
        assertThat(transferService.findPosted("PAY-unknown")).isEmpty();
    }

    @Test
    void sameReferenceWithAnotherAmount_isAConflict_notAReplay() {
        Account source = fundedAccount(UUID.randomUUID(), "100.00");
        Account destination = fundedAccount(UUID.randomUUID(), "0");
        TransferCommand first = transfer(source, destination, "40.00");
        transferService.transfer(first);
        TransferCommand tampered = new TransferCommand(first.reference(), first.sourceAccountPublicId(),
                first.destinationAccountNumber(), usd("99.00"), first.initiatedByUserId(), "changed");

        assertThatThrownBy(() -> transferService.transfer(tampered)).isInstanceOf(ConflictException.class);
        assertThat(balanceOf(source)).isEqualByComparingTo("60.00");
    }

    @Test
    void depositWithTheSameKey_addsTheMoneyOnce() {
        UUID owner = UUID.randomUUID();
        Account account = fundedAccount(owner, "0");
        DepositCommand deposit = new DepositCommand("DEP-" + UUID.randomUUID(), account.getPublicId(), owner, usd("500.00"));

        TransferResult first = transferService.deposit(deposit);
        TransferResult second = transferService.deposit(deposit);

        assertThat(((Posted) first).replayed()).isFalse();
        assertThat(((Posted) second).replayed()).isTrue();
        assertThat(balanceOf(account)).isEqualByComparingTo("500.00");
        // the funding account went negative by the same amount: money is moved, not created
        BigDecimal systemTotal = jdbcTemplate.queryForObject("SELECT SUM(BALANCE) FROM ACCOUNTS", BigDecimal.class);
        assertThat(systemTotal).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("every journal in the database is balanced, and all balances together are zero")
    void ledgerInvariants_holdForTheWholeDatabase() {
        fundedAccount(UUID.randomUUID(), "123.45");

        Integer unbalancedJournals = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM (
                    SELECT JOURNAL_ID FROM LEDGER_ENTRIES GROUP BY JOURNAL_ID
                    HAVING SUM(CASE DIRECTION WHEN 'CREDIT' THEN AMOUNT ELSE -AMOUNT END) <> 0)
                """, Integer.class);
        Integer mismatchedAccounts = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM ACCOUNTS a
                WHERE a.BALANCE <> (SELECT COALESCE(SUM(CASE e.DIRECTION WHEN 'CREDIT' THEN e.AMOUNT ELSE -e.AMOUNT END), 0)
                                    FROM LEDGER_ENTRIES e WHERE e.ACCOUNT_ID = a.ID)
                """, Integer.class);

        assertThat(unbalancedJournals).isZero();
        assertThat(mismatchedAccounts).isZero();
    }

    @Test
    void rejectedTransfer_changesNothing_butIsAudited() {
        UUID owner = UUID.randomUUID();
        Account source = fundedAccount(owner, "10.00");
        Account destination = fundedAccount(UUID.randomUUID(), "0");

        TransferResult result = transferService.transfer(transfer(source, destination, "10.01"));

        assertThat(result).isInstanceOf(InsufficientFunds.class);
        assertThat(balanceOf(source)).isEqualByComparingTo("10.00");
        assertThat(auditService.trailOf(source.getPublicId()))
                .anySatisfy(entry -> {
                    assertThat(entry.getOutcome().name()).isEqualTo("REJECTED");
                    assertThat(entry.getDetails()).contains("InsufficientFunds");
                });
    }

    @Test
    @DisplayName("REQUIRES_NEW: the rejection audit row survives although the caller's transaction rolls back")
    void rejectionAudit_survivesARollbackOfTheSurroundingTransaction() {
        UUID accountId = UUID.randomUUID();

        assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(status -> {
            auditService.recordRejection("tester", com.ledgerpay.account.domain.AuditLogEntry.Action.TRANSFER,
                    accountId, "attempt that must stay on record");
            throw new IllegalStateException("the business transaction fails");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(auditService.trailOf(accountId)).hasSize(1);
    }

    @Test
    @DisplayName("MANDATORY: a success audit cannot be written outside a transaction")
    void successAudit_requiresAnExistingTransaction() {
        assertThatThrownBy(() -> auditService.recordSuccess("tester",
                com.ledgerpay.account.domain.AuditLogEntry.Action.TRANSFER, UUID.randomUUID(), "x"))
                .isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);
    }

    @Test
    void wrongOwner_frozenAccount_otherCurrency_sameAccount_unknownDestination_areRejected() {
        UUID owner = UUID.randomUUID();
        Account source = fundedAccount(owner, "100.00");
        Account destination = fundedAccount(UUID.randomUUID(), "0");
        Account euro = accountService.open(UUID.randomUUID(), AccountType.SAVINGS, "EUR", "euro");

        TransferCommand byStranger = new TransferCommand("PAY-" + UUID.randomUUID(), source.getPublicId(),
                destination.getAccountNumber(), usd("1.00"), UUID.randomUUID(), null);
        assertThat(transferService.transfer(byStranger)).isInstanceOf(TransferResult.NotOwner.class);

        TransferCommand toEuro = new TransferCommand("PAY-" + UUID.randomUUID(), source.getPublicId(),
                euro.getAccountNumber(), usd("1.00"), owner, null);
        assertThat(transferService.transfer(toEuro)).isInstanceOf(TransferResult.CurrencyMismatch.class);

        TransferCommand toSelf = new TransferCommand("PAY-" + UUID.randomUUID(), source.getPublicId(),
                source.getAccountNumber(), usd("1.00"), owner, null);
        assertThat(transferService.transfer(toSelf)).isInstanceOf(TransferResult.SameAccount.class);

        TransferCommand toNowhere = new TransferCommand("PAY-" + UUID.randomUUID(), source.getPublicId(),
                "111111111111", usd("1.00"), owner, null);
        assertThat(transferService.transfer(toNowhere)).isInstanceOf(TransferResult.DestinationAccountNotFound.class);

        Account current = accountService.get(destination.getPublicId());
        accountService.changeStatus(destination.getPublicId(), AccountStatus.FROZEN, "test", current.getVersion(), "admin");
        assertThat(transferService.transfer(transfer(source, destination, "1.00")))
                .isInstanceOf(TransferResult.AccountNotActive.class);

        assertThat(balanceOf(source)).isEqualByComparingTo("100.00");
    }

    @Test
    @DisplayName("the database itself refuses a negative customer balance (CHECK constraint)")
    void negativeBalance_isRejectedByTheDatabase() {
        Account account = fundedAccount(UUID.randomUUID(), "10.00");

        assertThatThrownBy(() -> jdbcTemplate.update("UPDATE ACCOUNTS SET BALANCE = -0.01 WHERE ID = ?", account.getId()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("CK_ACCOUNTS_BALANCE");
    }

    @Test
    @DisplayName("the database itself refuses a second journal with the same reference (UNIQUE constraint)")
    void duplicateReference_isRejectedByTheDatabase() {
        Account source = fundedAccount(UUID.randomUUID(), "10.00");
        Account destination = fundedAccount(UUID.randomUUID(), "0");
        TransferCommand command = transfer(source, destination, "1.00");
        transferService.transfer(command);

        assertThatThrownBy(() -> jdbcTemplate.update("""
                INSERT INTO JOURNAL_ENTRIES (ID, PUBLIC_ID, REFERENCE, TYPE, CURRENCY, AMOUNT, CREATED_AT, CREATED_BY)
                VALUES (JOURNAL_ENTRIES_SEQ.NEXTVAL, ?, ?, 'TRANSFER', 'USD', 1, SYSTIMESTAMP, 'test')
                """, UUID.randomUUID().toString(), command.reference()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("UK_JOURNAL_REFERENCE");
    }

    @Test
    void maxFiveAccountsPerCustomer() {
        UUID owner = UUID.randomUUID();
        for (int i = 0; i < 5; i++) {
            accountService.open(owner, AccountType.CHECKING, "USD", "account " + i);
        }

        assertThatThrownBy(() -> accountService.open(owner, AccountType.CHECKING, "USD", "one too many"))
                .hasMessageContaining("at most 5");
        assertThat(accountService.listOwnedBy(owner)).hasSize(5);
    }

    @Test
    @DisplayName("status change with a stale version is refused (optimistic locking)")
    void statusChange_withStaleVersion_isRefused() {
        Account account = fundedAccount(UUID.randomUUID(), "0");
        int version = accountService.get(account.getPublicId()).getVersion();

        Account frozen = accountService.changeStatus(account.getPublicId(), AccountStatus.FROZEN, "check", version, "admin-1");
        assertThat(frozen.getVersion()).isEqualTo(version + 1);

        // a second administrator still holds the old version
        assertThatThrownBy(() -> accountService.changeStatus(account.getPublicId(), AccountStatus.ACTIVE, "undo", version, "admin-2"))
                .isInstanceOf(OptimisticLockingFailureException.class);
        assertThat(accountService.get(account.getPublicId()).getStatus()).isEqualTo(AccountStatus.FROZEN);
    }

    @Test
    @DisplayName("transactions page: 3 SQL statements with the entity graph, 2 + N without (the N+1 problem)")
    void transactionsEndpoint_doesNotHaveTheNPlusOneProblem() {
        UUID owner = UUID.randomUUID();
        Account account = fundedAccount(owner, "1000.00");
        Account other = fundedAccount(UUID.randomUUID(), "0");
        for (int i = 0; i < 24; i++) {
            transferService.transfer(transfer(account, other, "1.00"));
        }
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();

        // --- with @EntityGraph: the journals arrive in the same query as the entries
        statistics.clear();
        PageResponse<TransactionLine> page = accountService.transactions(account.getPublicId(), owner, null, null, 0, 20);
        long withFetch = statistics.getPrepareStatementCount();

        assertThat(page.content()).hasSize(20);
        assertThat(page.totalElements()).isEqualTo(25); // 1 deposit + 24 transfers
        assertThat(page.totalPages()).isEqualTo(2);
        assertThat(page.content().get(0).direction()).isEqualTo("DEBIT");
        assertThat(page.content().get(0).createdAt()).isAfterOrEqualTo(page.content().get(19).createdAt());
        // 1: load the account (ownership)   2: the page of entries JOIN journals   3: the count
        assertThat(withFetch).isEqualTo(3);

        // --- without it: one extra query per entry to load its journal
        statistics.clear();
        transactionTemplate.executeWithoutResult(status -> ledgerEntries
                .findStatementWithoutFetch(account.getId(), PageRequest.of(0, 20))
                .forEach(entry -> entry.getJournal().getReference()));
        long withoutFetch = statistics.getPrepareStatementCount();

        assertThat(withoutFetch).isEqualTo(2 + 20);
    }

    @Test
    void transactions_filterByTimeRange() {
        UUID owner = UUID.randomUUID();
        Account account = fundedAccount(owner, "50.00");

        PageResponse<TransactionLine> future = accountService.transactions(account.getPublicId(), owner,
                java.time.Instant.now().plus(Duration.ofDays(1)), null, 0, 20);
        PageResponse<TransactionLine> all = accountService.transactions(account.getPublicId(), owner, null, null, 0, 20);

        assertThat(future.content()).isEmpty();
        assertThat(all.content()).hasSize(1);
        assertThat(all.content().get(0).type()).isEqualTo("DEPOSIT");
        assertThat(all.content().get(0).balanceAfter()).isEqualByComparingTo("50.00");
    }

    @Test
    void anotherCustomersAccount_isNotFound() {
        Account account = fundedAccount(UUID.randomUUID(), "0");

        assertThatThrownBy(() -> accountService.getOwned(account.getPublicId(), UUID.randomUUID()))
                .hasMessage("Account not found");
        assertThatThrownBy(() -> accountService.getOwned(UUID.randomUUID(), UUID.randomUUID()))
                .hasMessage("Account not found");
    }
}
