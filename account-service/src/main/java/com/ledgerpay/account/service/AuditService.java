package com.ledgerpay.account.service;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.ledgerpay.account.domain.AuditLogEntry;
import com.ledgerpay.account.domain.AuditLogEntry.Action;
import com.ledgerpay.account.domain.AuditLogEntry.Outcome;
import com.ledgerpay.account.repository.AuditLogRepository;
import com.ledgerpay.common.logging.MdcKeys;

/**
 * Writes the audit trail. The two write methods differ only in their transaction propagation -
 * and that difference is the point.
 */
@Service
public class AuditService {

    public static final String ACCOUNT = "Account";

    private final AuditLogRepository repository;
    private final Clock clock;

    public AuditService(AuditLogRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    /**
     * A success is audited INSIDE the business transaction ({@code MANDATORY} = "there must be
     * one; join it"). The audit row and the money movement commit together or not at all: an
     * audit row saying "transfer succeeded" for a transfer that was rolled back would be a lie.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordSuccess(String actor, Action action, UUID accountId, String details) {
        save(actor, action, accountId, details, Outcome.SUCCESS);
    }

    /**
     * A rejection is audited in a transaction OF ITS OWN ({@code REQUIRES_NEW} = "suspend the
     * caller's transaction, if any, and run in a fresh one that commits by itself").
     *
     * <p>A rejected attempt must stay on record even if the surrounding transaction is rolled
     * back - attempts to move money that were refused are exactly what an auditor wants to see.
     * With the default propagation the audit row would vanish in the same rollback.
     *
     * <p>Cost: a second database connection for a moment. That is why the transfer code calls
     * this only AFTER it has released its row locks (see {@code TransferService}).
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordRejection(String actor, Action action, UUID accountId, String details) {
        save(actor, action, accountId, details, Outcome.REJECTED);
    }

    @Transactional(readOnly = true)
    public List<AuditLogEntry> trailOf(UUID accountId) {
        return repository.findByEntityTypeAndEntityIdOrderByCreatedAtDescIdDesc(ACCOUNT, accountId.toString());
    }

    private void save(String actor, Action action, UUID accountId, String details, Outcome outcome) {
        repository.save(new AuditLogEntry(actor, action, ACCOUNT, String.valueOf(accountId), details, outcome,
                MDC.get(MdcKeys.CORRELATION_ID), clock.instant()));
    }
}
