package com.ledgerpay.auth.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;

/**
 * A person who can log in.
 *
 * <p>This is a JPA entity, so it cannot be a record: Hibernate needs a no-argument constructor
 * and creates proxies by subclassing. But it is not a bag of setters either - there are none.
 * State changes only through methods named after what happens in the business
 * ({@link #recordFailedLogin}, {@link #unlock}), so the lockout rules sit in one place and can be
 * unit-tested without a database.
 */
@Entity
@Table(name = "USERS")
public class User extends AuditedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "users_seq")
    // allocationSize 50 must equal the sequence's INCREMENT BY: one database round trip gives 50 IDs
    @SequenceGenerator(name = "users_seq", sequenceName = "USERS_SEQ", allocationSize = 50)
    @Column(name = "ID")
    private Long id;

    /** The ID shown to the outside world (JWT "sub"). The numeric ID never leaves this service. */
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "PUBLIC_ID", nullable = false, updatable = false, length = 36)
    private UUID publicId;

    @Column(name = "EMAIL", nullable = false, length = 320)
    private String email;

    @Column(name = "PASSWORD_HASH", nullable = false, length = 100)
    private String passwordHash;

    @Column(name = "FULL_NAME", nullable = false, length = 200)
    private String fullName;

    // STRING stores the name ("ACTIVE"). ORDINAL would store 0/1/2 and break if the enum is reordered.
    @Enumerated(EnumType.STRING)
    @Column(name = "STATUS", nullable = false, length = 20)
    private UserStatus status;

    @Column(name = "FAILED_LOGIN_COUNT", nullable = false)
    private int failedLoginCount;

    @Column(name = "LOCKED_UNTIL")
    private Instant lockedUntil;

    /**
     * A collection of simple values (not entities) kept in its own table USER_ROLES.
     * EAGER because a user has one or two roles and they are needed at every login.
     */
    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "USER_ROLES", joinColumns = @JoinColumn(name = "USER_ID"))
    @Enumerated(EnumType.STRING)
    @Column(name = "ROLE", nullable = false, length = 20)
    private Set<Role> roles = EnumSet.noneOf(Role.class);

    /** Required by JPA. Protected so application code must use {@link #register}. */
    protected User() {
    }

    /** Factory method: the only way to create a new user, so a user can never start in a half-set state. */
    public static User register(String email, String passwordHash, String fullName, Set<Role> roles) {
        User user = new User();
        user.publicId = UUID.randomUUID();
        user.email = normaliseEmail(email);
        user.passwordHash = passwordHash;
        user.fullName = fullName.trim();
        user.status = UserStatus.ACTIVE;
        user.roles = EnumSet.copyOf(roles);
        return user;
    }

    /** Sai@X.com and sai@x.com must be the same account, so e-mails are stored trimmed and lower-case. */
    public static String normaliseEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * Counts a wrong password and locks the account when the limit is reached.
     * The current time is a parameter (it comes from the injected Clock), never {@code Instant.now()}.
     */
    public void recordFailedLogin(Instant now, int maxAttempts, Duration lockDuration) {
        failedLoginCount++;
        if (failedLoginCount >= maxAttempts) {
            status = UserStatus.LOCKED;
            lockedUntil = now.plus(lockDuration);
        }
    }

    public void recordSuccessfulLogin() {
        failedLoginCount = 0;
    }

    /** True while a lock is in force. A lock whose time has passed no longer counts. */
    public boolean isLockedAt(Instant now) {
        return status == UserStatus.LOCKED && lockedUntil != null && now.isBefore(lockedUntil);
    }

    /** Turns an expired lock back into a normal account with a fresh set of attempts. */
    public void unlockIfLockExpired(Instant now) {
        if (status == UserStatus.LOCKED && !isLockedAt(now)) {
            unlock();
        }
    }

    /** Used by an administrator. Does nothing for a DISABLED account: that is a different decision. */
    public void unlock() {
        if (status == UserStatus.LOCKED) {
            status = UserStatus.ACTIVE;
            failedLoginCount = 0;
            lockedUntil = null;
        }
    }

    public void disable() {
        status = UserStatus.DISABLED;
    }

    public boolean isDisabled() {
        return status == UserStatus.DISABLED;
    }

    public Long getId() {
        return id;
    }

    public UUID getPublicId() {
        return publicId;
    }

    public String getEmail() {
        return email;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public String getFullName() {
        return fullName;
    }

    public UserStatus getStatus() {
        return status;
    }

    public int getFailedLoginCount() {
        return failedLoginCount;
    }

    public Instant getLockedUntil() {
        return lockedUntil;
    }

    /** Read-only view: callers cannot add a role behind the entity's back. */
    public Set<Role> getRoles() {
        return Collections.unmodifiableSet(roles);
    }

    /**
     * Entity equality rules:
     * <ul>
     *   <li>based on an identifier, never on changeable data such as the e-mail;</li>
     *   <li>based on {@code publicId}, not the database {@code id}: the database ID is null until
     *       the row is inserted, so an entity put into a HashSet before saving would be "lost"
     *       afterwards. The UUID exists from the moment the object is created;</li>
     *   <li>{@code instanceof} rather than {@code getClass()}, because Hibernate may hand us a
     *       proxy subclass; and getters rather than fields on the other object for the same reason.</li>
     * </ul>
     */
    @Override
    public boolean equals(Object other) {
        return other instanceof User that && publicId != null && publicId.equals(that.getPublicId());
    }

    @Override
    public int hashCode() {
        return publicId == null ? 0 : publicId.hashCode();
    }

    /** No e-mail, name or hash here: toString ends up in logs. */
    @Override
    public String toString() {
        return "User[publicId=" + publicId + ", status=" + status + "]";
    }
}
