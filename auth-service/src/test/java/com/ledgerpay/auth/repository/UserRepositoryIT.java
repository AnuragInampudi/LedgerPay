package com.ledgerpay.auth.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import com.ledgerpay.auth.config.JpaAuditingConfig;
import com.ledgerpay.auth.domain.Role;
import com.ledgerpay.auth.domain.ServiceClient;
import com.ledgerpay.auth.domain.User;
import com.ledgerpay.auth.domain.UserStatus;
import com.ledgerpay.auth.support.IntegrationTestSupport;

import jakarta.persistence.EntityManager;

/**
 * {@code @DataJpaTest} starts only the persistence layer: entities, repositories, Flyway and
 * Hibernate - no controllers, no security. Each test runs in a transaction that is rolled back
 * at the end, so tests cannot see each other's rows.
 *
 * <p>{@code replace = NONE}: by default this annotation swaps the database for an in-memory H2.
 * We want the real Oracle from Testcontainers - an H2 test proves little about Oracle.
 *
 * <p>The context starting at all already proves two things: the Flyway migrations run on Oracle,
 * and {@code ddl-auto=validate} found every entity matching its table.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({JpaAuditingConfig.class, UserRepositoryIT.FixedClock.class})
class UserRepositoryIT extends IntegrationTestSupport {

    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");

    @TestConfiguration
    static class FixedClock {
        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }

    @Autowired
    private UserRepository userRepository;
    @Autowired
    private ServiceClientRepository serviceClientRepository;
    @Autowired
    private EntityManager entityManager;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private static String uniqueEmail() {
        return "user-" + UUID.randomUUID() + "@example.com";
    }

    /** Write pending changes to the database and forget loaded entities, so the next read is a real SELECT. */
    private void flushAndClear() {
        entityManager.flush();
        entityManager.clear();
    }

    @Test
    void savedUser_canBeFoundByEmailAndByPublicId_withRolesAndAuditColumns() {
        String email = uniqueEmail();
        User saved = userRepository.save(User.register(email, "hash", "Sai Example", Set.of(Role.CUSTOMER, Role.ADMIN)));
        flushAndClear();

        User byEmail = userRepository.findByEmail(email).orElseThrow();
        User byPublicId = userRepository.findByPublicId(saved.getPublicId()).orElseThrow();

        assertThat(byEmail).isEqualTo(byPublicId);
        assertThat(byEmail.getId()).isNotNull();
        assertThat(byEmail.getRoles()).containsExactlyInAnyOrder(Role.CUSTOMER, Role.ADMIN);
        assertThat(byEmail.getStatus()).isEqualTo(UserStatus.ACTIVE);
        // filled by JPA auditing from the Clock bean and the (absent) security context
        assertThat(byEmail.getCreatedAt()).isEqualTo(NOW);
        assertThat(byEmail.getUpdatedAt()).isEqualTo(NOW);
        assertThat(byEmail.getCreatedBy()).isEqualTo("system");
        assertThat(byEmail.getVersion()).isZero();
    }

    @Test
    void existsByEmail_reflectsWhatIsStored() {
        String email = uniqueEmail();
        assertThat(userRepository.existsByEmail(email)).isFalse();

        userRepository.saveAndFlush(User.register(email, "hash", "Sai Example", Set.of(Role.CUSTOMER)));

        assertThat(userRepository.existsByEmail(email)).isTrue();
    }

    @Test
    @DisplayName("the database itself refuses a second user with the same e-mail")
    void duplicateEmail_violatesTheUniqueConstraint() {
        String email = uniqueEmail();
        userRepository.saveAndFlush(User.register(email, "hash", "First", Set.of(Role.CUSTOMER)));

        assertThatThrownBy(() -> userRepository.saveAndFlush(User.register(email, "hash", "Second", Set.of(Role.CUSTOMER))))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("UK_USERS_EMAIL");
    }

    @Test
    @DisplayName("an update increments the @Version column")
    void update_incrementsTheVersion() {
        User user = userRepository.saveAndFlush(User.register(uniqueEmail(), "hash", "Sai", Set.of(Role.CUSTOMER)));
        int versionAfterInsert = user.getVersion();

        user.disable();
        userRepository.saveAndFlush(user);

        assertThat(user.getVersion()).isEqualTo(versionAfterInsert + 1);
    }

    @Test
    @DisplayName("a CHECK constraint rejects a status the application does not know")
    void invalidStatus_isRejectedByTheDatabase() {
        User user = userRepository.saveAndFlush(User.register(uniqueEmail(), "hash", "Sai", Set.of(Role.CUSTOMER)));

        // plain SQL, going around the entity - as a careless manual fix might
        assertThatThrownBy(() -> jdbcTemplate.update("UPDATE USERS SET STATUS = 'BANNED' WHERE ID = ?", user.getId()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("CK_USERS_STATUS");
    }

    @Test
    void instantIsStoredInUtc() {
        User user = userRepository.saveAndFlush(User.register(uniqueEmail(), "hash", "Sai", Set.of(Role.CUSTOMER)));

        String stored = jdbcTemplate.queryForObject(
                "SELECT TO_CHAR(CREATED_AT, 'YYYY-MM-DD\"T\"HH24:MI:SS') FROM USERS WHERE ID = ?", String.class, user.getId());

        assertThat(stored).isEqualTo("2026-12-01T10:00:00");
    }

    @Test
    void serviceClient_roundTripAndUniqueClientId() {
        String clientId = "client-" + UUID.randomUUID();
        serviceClientRepository.saveAndFlush(ServiceClient.create(clientId, "hash", "internal", NOW));
        entityManager.clear();

        ServiceClient found = serviceClientRepository.findByClientId(clientId).orElseThrow();
        assertThat(found.isEnabled()).isTrue();
        assertThat(found.scopeList()).containsExactly("internal");

        assertThatThrownBy(() -> serviceClientRepository.saveAndFlush(ServiceClient.create(clientId, "hash", "internal", NOW)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
