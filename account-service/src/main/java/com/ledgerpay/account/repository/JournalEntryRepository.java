package com.ledgerpay.account.repository;

import java.util.Optional;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import com.ledgerpay.account.domain.JournalEntry;

public interface JournalEntryRepository extends JpaRepository<JournalEntry, Long> {

    /**
     * {@code @EntityGraph} tells Hibernate to load the journal together with its entries and
     * their accounts in one joined query, instead of one extra query per lazy association.
     */
    @EntityGraph(attributePaths = {"entries", "entries.account"})
    Optional<JournalEntry> findByReference(String reference);

    boolean existsByReference(String reference);
}
