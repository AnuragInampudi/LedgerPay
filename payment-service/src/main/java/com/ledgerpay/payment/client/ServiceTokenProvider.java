package com.ledgerpay.payment.client;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.locks.ReentrantLock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.ledgerpay.payment.client.AuthClient.ServiceTokenResponse;

/**
 * Hands out the service token for calls to account-service, fetching a new one from auth-service
 * only when needed.
 *
 * <p>A service token lives 5 minutes. Asking for one before every call would double the traffic
 * and put a BCrypt check (deliberately slow) in front of every payment. So the token is cached
 * and replaced 30 seconds before it expires - early, so that a token is never sent that expires
 * while the request is still on its way.
 *
 * <h2>Thread safety</h2>
 * Many requests call {@link #token()} at once.
 * <ul>
 *   <li>The cached token is an immutable record held in a {@code volatile} field: a reader sees
 *       either the old or the new token, never half of each, and takes no lock. This is the
 *       path used almost every time.</li>
 *   <li>Refreshing is guarded by a {@link ReentrantLock}, with a second check inside the lock
 *       ("double-checked locking"): when the token expires and 50 requests notice at the same
 *       moment, one fetches a new token and the other 49 wait briefly and reuse it, instead of
 *       making 50 calls to auth-service.</li>
 * </ul>
 * Why {@code ReentrantLock} and not {@code synchronized}: this service runs requests on virtual
 * threads, and the lock is held during a network call. On Java 21 a virtual thread blocked
 * inside {@code synchronized} pins its carrier thread; a {@code ReentrantLock} does not.
 * An {@code AtomicReference} with compare-and-set would also be thread-safe, but would not stop
 * the 50 simultaneous fetches.
 */
@Component
public class ServiceTokenProvider {

    /** Replace the token this long before it actually expires. */
    static final Duration REFRESH_MARGIN = Duration.ofSeconds(30);

    private record CachedToken(String value, Instant refreshAt) {

        boolean isFreshAt(Instant now) {
            return now.isBefore(refreshAt);
        }
    }

    private static final Logger log = LoggerFactory.getLogger(ServiceTokenProvider.class);

    private final AuthClient authClient;
    private final Clock clock;
    private final ReentrantLock refreshLock = new ReentrantLock();

    private volatile CachedToken cached;

    public ServiceTokenProvider(AuthClient authClient, Clock clock) {
        this.authClient = authClient;
        this.clock = clock;
    }

    public String token() {
        CachedToken current = cached;
        if (current != null && current.isFreshAt(clock.instant())) {
            return current.value();
        }
        refreshLock.lock();
        try {
            // second check: another thread may have refreshed while we waited for the lock
            current = cached;
            if (current != null && current.isFreshAt(clock.instant())) {
                return current.value();
            }
            ServiceTokenResponse response = authClient.serviceToken();
            Instant refreshAt = clock.instant().plusSeconds(response.expiresIn()).minus(REFRESH_MARGIN);
            cached = new CachedToken(response.accessToken(), refreshAt);
            log.info("Fetched a new service token, valid for {} s", response.expiresIn());
            return response.accessToken();
        } finally {
            refreshLock.unlock(); // always, also when the call to auth-service throws
        }
    }
}
