package com.ledgerpay.account.repository;

import java.math.BigDecimal;
import java.time.Instant;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.ledgerpay.account.domain.LedgerEntry;

public interface LedgerEntryRepository extends JpaRepository<LedgerEntry, Long> {

    /**
     * One page of an account's entries in a time range.
     *
     * <p>Each line of a statement shows data of the entry AND of its journal (reference,
     * description). The journal is a lazy association: without the entity graph, reading it for
     * 20 entries would run 20 more queries - the "N+1 select problem". With
     * {@code @EntityGraph(attributePaths = "journal")} the journals come in the same query by a join.
     * A test counts the SQL statements to prove it.
     *
     * <p>The separate count query is for the page metadata ("page 1 of 12").
     */
    @EntityGraph(attributePaths = "journal")
    @Query(value = "select e from LedgerEntry e where e.account.id = :accountId and e.createdAt >= :from and e.createdAt < :to",
            countQuery = "select count(e) from LedgerEntry e where e.account.id = :accountId and e.createdAt >= :from and e.createdAt < :to")
    Page<LedgerEntry> findStatement(@Param("accountId") Long accountId, @Param("from") Instant from,
                                    @Param("to") Instant to, Pageable pageable);

    /** The same page WITHOUT the entity graph. Exists only so a test can show the N+1 problem. */
    @Query(value = "select e from LedgerEntry e where e.account.id = :accountId",
            countQuery = "select count(e) from LedgerEntry e where e.account.id = :accountId")
    Page<LedgerEntry> findStatementWithoutFetch(@Param("accountId") Long accountId, Pageable pageable);

    /** What the balance SHOULD be according to the ledger: credits minus debits. */
    @Query("""
            select coalesce(sum(case when e.direction = com.ledgerpay.account.domain.LedgerEntry.Direction.CREDIT
                                     then e.amount else -e.amount end), 0)
            from LedgerEntry e where e.account.id = :accountId
            """)
    BigDecimal ledgerBalance(@Param("accountId") Long accountId);
}
