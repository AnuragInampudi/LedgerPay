package com.ledgerpay.auth.service;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ledgerpay.auth.config.AuthProperties.LockoutProperties;
import com.ledgerpay.auth.domain.AuthErrors.UserNotFoundException;
import com.ledgerpay.auth.domain.User;
import com.ledgerpay.auth.repository.UserRepository;

/**
 * Stores the outcome of each login attempt on the user row.
 *
 * <p>Why this is a separate bean from {@link LoginService}: a failed login ends with an exception
 * (HTTP 401). If counting the failure happened in the same transaction as that exception, the
 * rollback would undo the count and the account could never be locked. Here each method is its
 * own short transaction that COMMITS before the caller throws.
 *
 * <p>(It also has to be another bean for a technical reason: {@code @Transactional} works through
 * a proxy around the bean, so a call from one method to another inside the same class bypasses it.)
 */
@Service
public class LoginAttemptService {

    private static final Logger log = LoggerFactory.getLogger(LoginAttemptService.class);

    private final UserRepository userRepository;
    private final LockoutProperties lockout;
    private final Clock clock;

    public LoginAttemptService(UserRepository userRepository, LockoutProperties lockout, Clock clock) {
        this.userRepository = userRepository;
        this.lockout = lockout;
        this.clock = clock;
    }

    @Transactional
    public void recordFailure(UUID userId) {
        User user = load(userId);
        Instant now = clock.instant();
        user.unlockIfLockExpired(now);
        user.recordFailedLogin(now, lockout.maxFailedAttempts(), lockout.lockDuration());
        if (user.isLockedAt(now)) {
            // WARN, not ERROR: the system is doing what it was built to do
            log.warn("User {} locked until {} after {} failed logins",
                    user.getPublicId(), user.getLockedUntil(), user.getFailedLoginCount());
        }
        // No save() call: the entity was loaded in this transaction, so Hibernate tracks it and
        // writes the changed columns itself at commit ("dirty checking").
    }

    @Transactional
    public void recordSuccess(UUID userId) {
        User user = load(userId);
        user.unlockIfLockExpired(clock.instant());
        user.recordSuccessfulLogin();
    }

    private User load(UUID userId) {
        return userRepository.findByPublicId(userId).orElseThrow(() -> new UserNotFoundException(userId));
    }
}
