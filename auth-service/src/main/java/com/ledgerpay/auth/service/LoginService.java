package com.ledgerpay.auth.service;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import com.ledgerpay.auth.domain.AuthErrors.AccountDisabledException;
import com.ledgerpay.auth.domain.AuthErrors.AccountLockedException;
import com.ledgerpay.auth.domain.AuthErrors.InvalidCredentialsException;
import com.ledgerpay.auth.domain.User;
import com.ledgerpay.auth.repository.UserRepository;
import com.ledgerpay.auth.service.JwtTokenService.IssuedToken;

/**
 * Checks an e-mail and password and, if they are right, hands out an access token.
 *
 * <p>This class is deliberately NOT transactional. Checking a BCrypt hash takes about a quarter
 * of a second by design; doing that inside a transaction would hold a database connection for
 * that long on every login. The two things that do need the database - reading the user, and
 * recording the outcome - are short transactions of their own.
 */
@Service
public class LoginService {

    private static final Logger log = LoggerFactory.getLogger(LoginService.class);

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final LoginAttemptService loginAttemptService;
    private final JwtTokenService jwtTokenService;
    private final Clock clock;

    /** A real hash of a random value, computed once, used only to spend time (see below). */
    private final String dummyHash;

    public LoginService(UserRepository userRepository, PasswordEncoder passwordEncoder,
                        LoginAttemptService loginAttemptService, JwtTokenService jwtTokenService, Clock clock) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.loginAttemptService = loginAttemptService;
        this.jwtTokenService = jwtTokenService;
        this.clock = clock;
        this.dummyHash = passwordEncoder.encode(java.util.UUID.randomUUID().toString());
    }

    public IssuedToken login(String email, String password) {
        Optional<User> found = userRepository.findByEmail(User.normaliseEmail(email));
        if (found.isEmpty()) {
            // Timing attack defence: without this, "unknown e-mail" would answer much faster than
            // "wrong password", and the response time alone would reveal which e-mails exist.
            passwordEncoder.matches(password, dummyHash);
            throw new InvalidCredentialsException();
        }

        User user = found.get();
        Instant now = clock.instant();

        // While locked, the password is not even looked at - otherwise guessing could continue.
        if (user.isLockedAt(now)) {
            throw new AccountLockedException(user.getLockedUntil());
        }
        if (!passwordEncoder.matches(password, user.getPasswordHash())) {
            loginAttemptService.recordFailure(user.getPublicId());   // commits before we throw
            log.warn("Failed login for user {}", user.getPublicId());
            throw new InvalidCredentialsException();
        }
        // Checked only after the password, so a stranger cannot learn that an account is disabled.
        if (user.isDisabled()) {
            throw new AccountDisabledException();
        }

        loginAttemptService.recordSuccess(user.getPublicId());
        log.info("User {} logged in", user.getPublicId());
        return jwtTokenService.issueUserToken(user);
    }
}
