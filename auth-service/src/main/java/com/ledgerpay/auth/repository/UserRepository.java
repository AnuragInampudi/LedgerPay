package com.ledgerpay.auth.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.ledgerpay.auth.domain.User;

/**
 * Spring Data JPA writes the implementation of this interface at start-up. Method names are
 * parsed into queries: {@code findByEmail} becomes {@code select u from User u where u.email = ?1}.
 *
 * <p>{@code Optional} as the return type makes "no such user" a case the caller must handle,
 * instead of a null that is forgotten.
 */
public interface UserRepository extends JpaRepository<User, Long> {

    /** The e-mail must already be normalised (see {@link User#normaliseEmail}). */
    Optional<User> findByEmail(String email);

    Optional<User> findByPublicId(UUID publicId);

    boolean existsByEmail(String email);
}
