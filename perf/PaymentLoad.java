import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A small load test for POST /api/v1/payments, through the API gateway.
 *
 * <p>One file, no libraries: run it with the JDK's source launcher
 * <pre>   java perf/PaymentLoad.java [gatewayUrl] [users] [seconds]</pre>
 * Defaults: http://localhost:8080, 50 users, 30 seconds.
 *
 * <p>What it does:
 * <ol>
 *   <li>SET-UP (not measured): registers the users; each opens two accounts and deposits 1000.00.</li>
 *   <li>WARM-UP (not measured): 5 seconds of payments, so the JVMs have compiled the hot code.</li>
 *   <li>MEASURE: every user pays 1.00 from account A to account B, again and again, one request
 *       after the other ("closed loop": a user waits for the answer before sending the next).
 *       So "50 users" means 50 requests in flight at any moment.</li>
 *   <li>CHECK: for every user A + B must still be 1000.00, and B must hold exactly as much as the
 *       payments that were answered COMPLETED. Any difference would be lost or invented money.</li>
 * </ol>
 *
 * <p>The numbers describe ONE laptop running everything (database, broker, 8 services and this
 * load generator). They are for comparing changes, not a promise about production.
 */
public class PaymentLoad {

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    /** One simulated customer. */
    private static final class User {
        final String email = "load-" + UUID.randomUUID() + "@example.com";
        final String password = "Load-" + UUID.randomUUID() + "-Aa1!"; // generated, used for this run only
        String token;
        String accountA;        // id of the paying account
        String accountB;        // id of the receiving account
        String accountBNumber;
        final AtomicInteger completed = new AtomicInteger();
    }

    public static void main(String[] args) throws Exception {
        String gateway = args.length > 0 ? args[0] : "http://localhost:8080";
        int userCount = args.length > 1 ? Integer.parseInt(args[1]) : 50;
        int seconds = args.length > 2 ? Integer.parseInt(args[2]) : 30;

        System.out.printf("Target %s, %d concurrent users, %d s measured (after 5 s warm-up)%n", gateway, userCount, seconds);

        // One virtual thread per task: thousands of them are fine, each just waits for HTTP answers.
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {

            // ---- 1. set-up -------------------------------------------------------------
            List<User> users = new ArrayList<>();
            List<Future<?>> setUps = new ArrayList<>();
            for (int i = 0; i < userCount; i++) {
                User user = new User();
                users.add(user);
                setUps.add(threads.submit(() -> {
                    setUp(gateway, user);
                    return null;
                }));
            }
            for (Future<?> setUp : setUps) {
                setUp.get(); // rethrows if a user could not be prepared
            }
            System.out.printf("Set-up done: %d users, each with 1000.00 on account A%n", userCount);

            // ---- 2. warm-up, 3. measure ------------------------------------------------
            runFor(Duration.ofSeconds(5), users, gateway, threads, null, null);
            for (User user : users) {
                user.completed.set(0);
            }
            int afterWarmUp = balanceCents(gateway, users.getFirst(), users.getFirst().accountB);

            ConcurrentLinkedQueue<Long> latenciesNanos = new ConcurrentLinkedQueue<>();
            AtomicInteger failures = new AtomicInteger();
            long started = System.nanoTime();
            runFor(Duration.ofSeconds(seconds), users, gateway, threads, latenciesNanos, failures);
            double elapsedSeconds = (System.nanoTime() - started) / 1_000_000_000.0;

            // ---- report ----------------------------------------------------------------
            long[] sorted = latenciesNanos.stream().mapToLong(Long::longValue).sorted().toArray();
            int total = sorted.length;
            System.out.println();
            System.out.printf("Requests            %d (%d not COMPLETED)%n", total, failures.get());
            System.out.printf("Throughput          %.1f payments/s%n", total / elapsedSeconds);
            System.out.printf("Latency p50         %.0f ms%n", percentileMillis(sorted, 50));
            System.out.printf("Latency p95         %.0f ms%n", percentileMillis(sorted, 95));
            System.out.printf("Latency p99         %.0f ms%n", percentileMillis(sorted, 99));
            System.out.printf("Latency max         %.0f ms%n", total == 0 ? 0 : sorted[total - 1] / 1_000_000.0);

            // ---- 4. check --------------------------------------------------------------
            int anomalies = 0;
            int completedPayments = 0;
            for (User user : users) {
                int a = balanceCents(gateway, user, user.accountA);
                int b = balanceCents(gateway, user, user.accountB);
                int warmUpPayments = user == users.getFirst() ? afterWarmUp / 100 : -1;
                completedPayments += user.completed.get();
                boolean moneyKept = a + b == 100_000;                 // nothing lost, nothing invented
                boolean neverNegative = a >= 0;
                // B holds 1.00 per completed payment (warm-up payments included; known exactly for the first user)
                boolean countMatches = warmUpPayments < 0 || b == (warmUpPayments + user.completed.get()) * 100;
                if (!moneyKept || !neverNegative || !countMatches) {
                    anomalies++;
                    System.out.printf("ANOMALY %s: A=%d B=%d completed=%d%n", user.email, a, b, user.completed.get());
                }
            }
            System.out.printf("Consistency         %d completed payments by %d concurrent users, %d balance anomalies%n",
                    completedPayments, userCount, anomalies);
            if (anomalies > 0 || total == 0) {
                System.exit(1);
            }
        }
    }

    /** Lets every user send payments one after the other until the time is up. */
    private static void runFor(Duration duration, List<User> users, String gateway, ExecutorService threads,
                               ConcurrentLinkedQueue<Long> latenciesNanos, AtomicInteger failures) throws Exception {
        long deadline = System.nanoTime() + duration.toNanos();
        List<Future<?>> running = new ArrayList<>();
        for (User user : users) {
            running.add(threads.submit(() -> {
                while (System.nanoTime() < deadline) {
                    long before = System.nanoTime();
                    boolean completed = pay(gateway, user);
                    long took = System.nanoTime() - before;
                    if (completed) {
                        user.completed.incrementAndGet();
                    } else if (failures != null) {
                        failures.incrementAndGet();
                    }
                    if (latenciesNanos != null) {
                        latenciesNanos.add(took);
                    }
                }
                return null;
            }));
        }
        for (Future<?> task : running) {
            task.get();
        }
    }

    private static void setUp(String gateway, User user) throws Exception {
        post(gateway + "/api/v1/auth/register", null, null,
                "{\"email\":\"%s\",\"password\":\"%s\",\"fullName\":\"Load User\"}".formatted(user.email, user.password), 201);
        user.token = field(post(gateway + "/api/v1/auth/login", null, null,
                "{\"email\":\"%s\",\"password\":\"%s\"}".formatted(user.email, user.password), 200), "accessToken");

        String first = post(gateway + "/api/v1/accounts", user.token, null,
                "{\"type\":\"CHECKING\",\"currency\":\"USD\",\"nickname\":\"load A\"}", 201);
        String second = post(gateway + "/api/v1/accounts", user.token, null,
                "{\"type\":\"SAVINGS\",\"currency\":\"USD\",\"nickname\":\"load B\"}", 201);
        user.accountA = field(first, "id");
        user.accountB = field(second, "id");
        user.accountBNumber = field(second, "accountNumber");

        post(gateway + "/api/v1/accounts/" + user.accountA + "/deposits", user.token, UUID.randomUUID().toString(),
                "{\"amount\":\"1000.00\",\"currency\":\"USD\"}", 201);
    }

    /** One payment of 1.00. Returns true if the service answered 201 with status COMPLETED. */
    private static boolean pay(String gateway, User user) {
        String body = "{\"sourceAccountId\":\"%s\",\"destinationAccountNumber\":\"%s\",\"amount\":\"1.00\",\"currency\":\"USD\",\"description\":\"load\"}"
                .formatted(user.accountA, user.accountBNumber);
        try {
            HttpResponse<String> response = send(gateway + "/api/v1/payments", "POST", user.token,
                    UUID.randomUUID().toString(), body);
            return response.statusCode() == 201 && response.body().contains("\"status\":\"COMPLETED\"");
        } catch (Exception e) {
            return false;
        }
    }

    private static int balanceCents(String gateway, User user, String accountId) throws Exception {
        HttpResponse<String> response = send(gateway + "/api/v1/accounts/" + accountId, "GET", user.token, null, null);
        // "balance":{"amount":"975.00","currency":"USD"}
        Matcher matcher = Pattern.compile("\"balance\":\\{\"amount\":\"(-?\\d+)\\.(\\d{2})\"").matcher(response.body());
        if (!matcher.find()) {
            throw new IllegalStateException("No balance in: " + response.body());
        }
        return Integer.parseInt(matcher.group(1)) * 100 + Integer.parseInt(matcher.group(2));
    }

    private static String post(String url, String token, String idempotencyKey, String body, int expectedStatus) throws Exception {
        HttpResponse<String> response = send(url, "POST", token, idempotencyKey, body);
        if (response.statusCode() != expectedStatus) {
            throw new IllegalStateException("POST " + url + " -> HTTP " + response.statusCode() + " " + response.body());
        }
        return response.body();
    }

    private static HttpResponse<String> send(String url, String method, String token, String idempotencyKey, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (idempotencyKey != null) {
            request.header("Idempotency-Key", idempotencyKey);
        }
        if (body != null) {
            request.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(body));
        } else {
            request.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** Pulls a text field out of a small JSON document: field("{\"id\":\"abc\"}", "id") -> abc */
    private static String field(String json, String name) {
        Matcher matcher = Pattern.compile("\"" + name + "\":\"([^\"]*)\"").matcher(json);
        if (!matcher.find()) {
            throw new IllegalStateException("No field " + name + " in: " + json);
        }
        return matcher.group(1);
    }

    /** The value below which the given percentage of all measurements lies ("nearest rank"). */
    private static double percentileMillis(long[] sortedNanos, int percent) {
        if (sortedNanos.length == 0) {
            return 0;
        }
        int rank = (int) Math.ceil(percent / 100.0 * sortedNanos.length);
        return sortedNanos[Math.max(0, rank - 1)] / 1_000_000.0;
    }

}
