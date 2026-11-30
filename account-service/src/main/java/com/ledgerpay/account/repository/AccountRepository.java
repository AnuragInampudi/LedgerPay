package com.ledgerpay.account.repository;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.ledgerpay.account.domain.Account;
import com.ledgerpay.account.domain.AccountStatus;
import com.ledgerpay.account.domain.AccountType;

import jakarta.persistence.LockModeType;

public interface AccountRepository extends JpaRepository<Account, Long> {

    /**
     * A projection: only the columns the account list needs, as a record, in ONE query.
     * Nothing is loaded as a managed entity, so there is no lazy loading and no N+1 problem.
     */
    record AccountSummary(UUID publicId, String accountNumber, AccountType type, String currency,
                          BigDecimal balance, AccountStatus status, String nickname) {
    }

    Optional<Account> findByPublicId(UUID publicId);

    @Query("""
            select new com.ledgerpay.account.repository.AccountRepository$AccountSummary(
                a.publicId, a.accountNumber, a.type, a.currency, a.balance, a.status, a.nickname)
            from Account a where a.ownerUserId = :owner order by a.id
            """)
    List<AccountSummary> findSummariesByOwner(@Param("owner") UUID owner);

    long countByOwnerUserId(UUID ownerUserId);

    boolean existsByAccountNumber(String accountNumber);

    // The three "find the ID" queries below return only the primary key. The transfer needs to
    // know WHICH rows to lock before it loads them; loading the entity first and locking it
    // afterwards would leave a stale copy in Hibernate's first-level cache.

    @Query("select a.id from Account a where a.publicId = :publicId")
    Optional<Long> findIdByPublicId(@Param("publicId") UUID publicId);

    @Query("select a.id from Account a where a.accountNumber = :accountNumber")
    Optional<Long> findIdByAccountNumber(@Param("accountNumber") String accountNumber);

    @Query("select a.id from Account a where a.type = :type and a.currency = :currency")
    Optional<Long> findIdByTypeAndCurrency(@Param("type") AccountType type, @Param("currency") String currency);

    /**
     * {@code SELECT ... FOR UPDATE}: reads the row and locks it until this transaction ends.
     * Another transaction asking for the same lock WAITS. This is pessimistic locking: we expect
     * a conflict (two payments from one account) and make the second one queue behind the first,
     * so both see the right balance.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from Account a where a.id = :id")
    Optional<Account> lockById(@Param("id") Long id);
}
