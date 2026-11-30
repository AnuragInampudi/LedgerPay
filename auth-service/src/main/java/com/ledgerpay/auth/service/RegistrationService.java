package com.ledgerpay.auth.service;

import java.util.Set;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import com.ledgerpay.auth.domain.Role;
import com.ledgerpay.auth.domain.User;

/**
 * Registers a customer: hash the password, then store the user.
 *
 * <p>The password is hashed with BCrypt, never stored. BCrypt
 * <ul>
 *   <li>is one-way - the password cannot be computed back from the hash;</li>
 *   <li>adds a random <em>salt</em> to every hash, so two users with the same password have
 *       different hashes and a precomputed table of hashes is useless;</li>
 *   <li>is deliberately slow (the "strength" or work factor), which makes guessing billions of
 *       passwords against a stolen database impractical.</li>
 * </ul>
 * Because it is slow, hashing happens here, BEFORE the database transaction in
 * {@link UserService#createUser} begins.
 */
@Service
public class RegistrationService {

    private final PasswordEncoder passwordEncoder;
    private final UserService userService;

    public RegistrationService(PasswordEncoder passwordEncoder, UserService userService) {
        this.passwordEncoder = passwordEncoder;
        this.userService = userService;
    }

    /** Public sign-up always creates a CUSTOMER. Nobody can make themselves an administrator. */
    public User registerCustomer(String email, String rawPassword, String fullName) {
        String passwordHash = passwordEncoder.encode(rawPassword);
        return userService.createUser(email, passwordHash, fullName, Set.of(Role.CUSTOMER));
    }
}
