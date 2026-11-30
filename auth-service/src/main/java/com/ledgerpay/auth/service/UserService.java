package com.ledgerpay.auth.service;

import java.time.Clock;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ledgerpay.auth.domain.AuthErrors.EmailAlreadyRegisteredException;
import com.ledgerpay.auth.domain.AuthErrors.UserNotFoundException;
import com.ledgerpay.auth.domain.Role;
import com.ledgerpay.auth.domain.User;
import com.ledgerpay.auth.messaging.OutboxService;
import com.ledgerpay.auth.repository.UserRepository;
import com.ledgerpay.common.logging.Masking;
import com.ledgerpay.events.Destinations;
import com.ledgerpay.events.UserRegistered;

/** The database side of user management. Every public method is one transaction. */
@Service
public class UserService {

    private static final Logger log = LoggerFactory.getLogger(UserService.class);

    private final UserRepository userRepository;
    private final OutboxService outboxService;
    private final Clock clock;

    public UserService(UserRepository userRepository, OutboxService outboxService, Clock clock) {
        this.userRepository = userRepository;
        this.outboxService = outboxService;
        this.clock = clock;
    }

    /**
     * Saves a new user and, in the same transaction, the {@code UserRegistered} event.
     * If anything fails, neither row exists.
     *
     * @param passwordHash already hashed by the caller - hashing is slow and stays outside the transaction
     */
    @Transactional
    public User createUser(String email, String passwordHash, String fullName, Set<Role> roles) {
        String normalisedEmail = User.normaliseEmail(email);
        if (userRepository.existsByEmail(normalisedEmail)) {
            throw new EmailAlreadyRegisteredException();
        }

        User user;
        try {
            // saveAndFlush sends the INSERT now instead of at commit, so that a violation of the
            // unique constraint surfaces here, where we can translate it.
            user = userRepository.saveAndFlush(User.register(normalisedEmail, passwordHash, fullName, roles));
        } catch (DataIntegrityViolationException e) {
            // Two registrations with the same e-mail at the same moment: both passed the check
            // above, the database let only one in. The check is for the friendly message; the
            // unique constraint is what actually guarantees uniqueness.
            throw new EmailAlreadyRegisteredException();
        }

        outboxService.enqueue(
                new UserRegistered(UUID.randomUUID(), user.getPublicId(), user.getEmail(), user.getFullName(), clock.instant()),
                Destinations.USER_EVENTS, "User", user.getPublicId().toString());

        log.info("Registered user {} ({})", user.getPublicId(), Masking.email(user.getEmail()));
        return user;
    }

    /** readOnly lets Hibernate skip dirty checking and lets the database optimise. */
    @Transactional(readOnly = true)
    public User getByPublicId(UUID userId) {
        return userRepository.findByPublicId(userId).orElseThrow(() -> new UserNotFoundException(userId));
    }

    @Transactional
    public void unlock(UUID userId) {
        User user = userRepository.findByPublicId(userId).orElseThrow(() -> new UserNotFoundException(userId));
        user.unlock();
        log.info("User {} unlocked by an administrator", userId);
    }
}
