package com.ledgerpay.account.service;

import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import com.ledgerpay.account.domain.AuditLogEntry.Action;
import com.ledgerpay.account.domain.TransferResult;
import com.ledgerpay.account.domain.TransferResult.Posted;
import com.ledgerpay.account.service.LedgerPostingService.DepositCommand;
import com.ledgerpay.account.service.LedgerPostingService.TransferCommand;

/**
 * Entry point for moving money. It is deliberately NOT transactional: it wraps the transaction
 * in {@link LedgerPostingService} and does the two things that must happen OUTSIDE of it.
 *
 * <ol>
 *   <li><b>Recover from the duplicate-reference race.</b> If two identical requests slip past
 *       every check, the database's unique constraint on the reference rejects the second
 *       INSERT. That transaction is then dead (rollback-only) and cannot be used to look
 *       anything up - so we catch the exception here, after it ended, and read the journal the
 *       winner created. The caller gets "posted", as idempotency promises.</li>
 *   <li><b>Audit rejections after the locks are released.</b> The audit row is written in a
 *       transaction of its own ({@code REQUIRES_NEW}), which needs a second database connection.
 *       Asking for it while still holding row locks could exhaust the connection pool under
 *       load: many threads each hold one connection waiting for the lock, and the lock holder
 *       waits for a connection. Doing it here, after commit, avoids that.</li>
 * </ol>
 */
@Service
public class TransferService {

    private static final Logger log = LoggerFactory.getLogger(TransferService.class);

    private final LedgerPostingService posting;
    private final AuditService auditService;

    public TransferService(LedgerPostingService posting, AuditService auditService) {
        this.posting = posting;
        this.auditService = auditService;
    }

    public TransferResult transfer(TransferCommand command) {
        TransferResult result;
        try {
            result = posting.transfer(command);
        } catch (DataIntegrityViolationException duplicateReference) {
            result = winnerOf(command.reference(), duplicateReference);
        }
        auditIfRejected(result, Action.TRANSFER, command.initiatedByUserId(), command.sourceAccountPublicId(),
                command.reference());
        return result;
    }

    public TransferResult deposit(DepositCommand command) {
        TransferResult result;
        try {
            result = posting.deposit(command);
        } catch (DataIntegrityViolationException duplicateReference) {
            result = winnerOf(command.reference(), duplicateReference);
        }
        auditIfRejected(result, Action.DEPOSIT, command.ownerUserId(), command.accountPublicId(), command.reference());
        return result;
    }

    public Optional<Posted> findPosted(String reference) {
        return posting.findPosted(reference);
    }

    private Posted winnerOf(String reference, DataIntegrityViolationException cause) {
        log.info("Reference {} was posted concurrently by another request; returning that result", reference);
        // If there is no such journal, the violation was something else: do not hide it.
        return posting.findPosted(reference).orElseThrow(() -> cause);
    }

    private void auditIfRejected(TransferResult result, Action action, UUID actor, UUID accountId, String reference) {
        if (result.isPosted()) {
            return;
        }
        // getSimpleName() of the record is the reason: InsufficientFunds, NotOwner, ...
        String reason = result.getClass().getSimpleName();
        log.warn("{} {} rejected: {}", action, reference, reason);
        auditService.recordRejection(actor.toString(), action, accountId, reference + " rejected: " + reason);
    }
}
