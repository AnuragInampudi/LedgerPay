package com.ledgerpay.auth.config;

import java.time.Clock;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;

import com.ledgerpay.auth.domain.Role;
import com.ledgerpay.auth.domain.ServiceClient;
import com.ledgerpay.auth.domain.User;
import com.ledgerpay.auth.repository.ServiceClientRepository;
import com.ledgerpay.auth.repository.UserRepository;
import com.ledgerpay.auth.service.UserService;


/**
 * Creates the demo data at start-up: an administrator, two customers and the service client of
 * payment-service (spec 7.4).
 *
 * <p>It is an {@link ApplicationRunner} and not a Flyway SQL script because the passwords come
 * from environment variables and must be BCrypt-hashed, which SQL cannot do.
 *
 * <p>It only exists when {@code ledgerpay.seed.enabled=true} (the local, docker and k8s
 * profiles), so tests start with an empty database. It is safe to run on every start: each item
 * is created only if it is missing.
 */
@Component
@ConditionalOnProperty(name = "ledgerpay.seed.enabled", havingValue = "true")
public class DataSeeder implements ApplicationRunner {

    /**
     * The passwords of the demo data. Not annotated with {@code @NotBlank}: this record is bound
     * in every environment (the configuration-properties scan finds it), including tests where
     * seeding is off and the values are absent. The check is in {@link SeedProperties#requireComplete},
     * called only when the seeder actually exists.
     */
    @ConfigurationProperties("ledgerpay.seed")
    public record SeedProperties(String adminPassword, String demoCustomerPassword, String paymentServiceClientSecret) {

        /** Passwords have no defaults: the service refuses to start if seeding is on and one is missing. */
        void requireComplete() {
            Assert.hasText(adminPassword, "ledgerpay.seed.admin-password must be set when seeding is enabled");
            Assert.hasText(demoCustomerPassword, "ledgerpay.seed.demo-customer-password must be set when seeding is enabled");
            Assert.hasText(paymentServiceClientSecret,
                    "ledgerpay.seed.payment-service-client-secret must be set when seeding is enabled");
        }
    }

    static final String ADMIN_EMAIL = "admin@ledgerpay.dev";
    static final String PAYMENT_SERVICE_CLIENT_ID = "payment-service";

    private static final Logger log = LoggerFactory.getLogger(DataSeeder.class);

    private final SeedProperties seed;
    private final UserRepository userRepository;
    private final ServiceClientRepository serviceClientRepository;
    private final UserService userService;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;

    public DataSeeder(SeedProperties seed, UserRepository userRepository,
                      ServiceClientRepository serviceClientRepository, UserService userService,
                      PasswordEncoder passwordEncoder, Clock clock) {
        seed.requireComplete();
        this.seed = seed;
        this.userRepository = userRepository;
        this.serviceClientRepository = serviceClientRepository;
        this.userService = userService;
        this.passwordEncoder = passwordEncoder;
        this.clock = clock;
    }

    @Override
    public void run(ApplicationArguments args) {
        seedUser(ADMIN_EMAIL, seed.adminPassword(), "LedgerPay Administrator", Set.of(Role.ADMIN));
        seedUser("alice@ledgerpay.dev", seed.demoCustomerPassword(), "Alice Demo", Set.of(Role.CUSTOMER));
        seedUser("bob@ledgerpay.dev", seed.demoCustomerPassword(), "Bob Demo", Set.of(Role.CUSTOMER));
        seedPaymentServiceClient();
    }

    private void seedUser(String email, String rawPassword, String fullName, Set<Role> roles) {
        if (userRepository.existsByEmail(User.normaliseEmail(email))) {
            return;
        }
        // Through UserService, so a seeded user also produces a UserRegistered event like any other.
        userService.createUser(email, passwordEncoder.encode(rawPassword), fullName, roles);
        log.info("Seeded user with roles {}", roles);
    }

    private void seedPaymentServiceClient() {
        serviceClientRepository.findByClientId(PAYMENT_SERVICE_CLIENT_ID).ifPresentOrElse(
                existing -> {
                    // The secret in the environment may have been rotated since the last start.
                    if (!passwordEncoder.matches(seed.paymentServiceClientSecret(), existing.getSecretHash())) {
                        existing.changeSecretHash(passwordEncoder.encode(seed.paymentServiceClientSecret()));
                        serviceClientRepository.save(existing);
                        log.info("Updated the secret of service client {}", PAYMENT_SERVICE_CLIENT_ID);
                    }
                },
                () -> {
                    serviceClientRepository.save(ServiceClient.create(PAYMENT_SERVICE_CLIENT_ID,
                            passwordEncoder.encode(seed.paymentServiceClientSecret()), "internal", clock.instant()));
                    log.info("Seeded service client {}", PAYMENT_SERVICE_CLIENT_ID);
                });
    }
}
