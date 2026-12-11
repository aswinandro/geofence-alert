package com.geofencealert.support;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Base for integration tests: a real PostgreSQL + PostGIS (same image as production),
 * started once and shared by every test class. Flyway applies the real migrations to it.
 * Users and signing key are test-only values, never the deploy-time ones.
 * Tests isolate their data by using fresh asset and report ids, so no cleanup is needed.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "geofence.security.users-file=classpath:test-users.json",
        "geofence.security.jwt-secret=test-only-signing-key-0123456789abcdef",
        "management.server.port=0"
})
@SuppressWarnings("rawtypes") // response bodies are read as plain JSON maps
public abstract class PostgisTestBase {

    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGIS = new PostgreSQLContainer<>(
            DockerImageName.parse("postgis/postgis:16-3.4").asCompatibleSubstituteFor("postgres"));

    static {
        POSTGIS.start();
    }

    public static final String FEED = "feed";
    public static final String SUPERVISOR = "sup01";
    public static final String OP1 = "op01";
    public static final String OP2 = "op02";

    public static final MediaType NDJSON = MediaType.parseMediaType("application/x-ndjson");

    private static final Map<String, String> PASSWORDS = Map.of(
            FEED, "test-only-feed-pw",
            SUPERVISOR, "test-only-sup-pw",
            OP1, "test-only-op01-pw",
            OP2, "test-only-op02-pw");

    @Autowired
    protected TestRestTemplate http;

    @Autowired
    protected JdbcTemplate jdbc;

    private String feedToken;

    /** Signs in through the real login endpoint and returns the bearer token. */
    protected String tokenFor(String username) {
        ResponseEntity<Map> response = http.postForEntity("/api/v1/auth/login",
                Map.of("username", username, "password", PASSWORDS.get(username)), Map.class);
        if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
            throw new IllegalStateException("login failed for " + username + ": " + response.getStatusCode());
        }
        return (String) response.getBody().get("accessToken");
    }

    protected HttpEntity<Void> withToken(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return new HttpEntity<>(headers);
    }

    protected <T> ResponseEntity<T> get(String path, String username, Class<T> type) {
        return http.exchange(path, HttpMethod.GET, withToken(tokenFor(username)), type);
    }

    // ---- ingest helpers ----------------------------------------------------------------------

    /** A fresh, valid assetId no other test uses. */
    protected static String newAssetId() {
        return "T-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase(Locale.ROOT);
    }

    protected static String newReportId() {
        return UUID.randomUUID().toString();
    }

    /** One feed line. Default position (10, 10) is far from every zone. */
    protected static String line(String reportId, String assetId, Instant observedAt, double lat, double lon) {
        return String.format(Locale.ROOT,
                "{\"reportId\":\"%s\",\"assetId\":\"%s\",\"observedAt\":\"%s\",\"lat\":%s,\"lon\":%s,\"source\":\"SAT-1\"}",
                reportId, assetId, observedAt, lat, lon);
    }

    protected static String line(String reportId, String assetId, Instant observedAt) {
        return line(reportId, assetId, observedAt, 10.0, 10.0);
    }

    protected static String ndjson(List<String> lines) {
        return String.join("\n", lines) + "\n";
    }

    protected ResponseEntity<Map> postBatch(String body) {
        return postBatch(body, null);
    }

    protected ResponseEntity<Map> postBatch(String body, String requestId) {
        if (feedToken == null) {
            feedToken = tokenFor(FEED);
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(feedToken);
        headers.setContentType(NDJSON);
        if (requestId != null) {
            headers.set("X-Request-Id", requestId);
        }
        return http.exchange("/api/v1/reports/batch", HttpMethod.POST, new HttpEntity<>(body, headers), Map.class);
    }

    protected static int intOf(ResponseEntity<Map> response, String field) {
        return ((Number) response.getBody().get(field)).intValue();
    }

    /** Stored reports (track points) of an asset. */
    protected int trackSize(String assetId) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM report WHERE asset_id = ?", Integer.class, assetId);
        return n == null ? 0 : n;
    }

    /** The reportId that is the current position of an asset, or null. */
    protected String currentReportId(String assetId) {
        List<String> ids = jdbc.queryForList("SELECT report_id FROM asset_position WHERE asset_id = ?", String.class,
                assetId);
        return ids.isEmpty() ? null : ids.get(0);
    }

    // ---- concurrency helper ------------------------------------------------------------------

    /**
     * Runs the tasks on separate threads, released at the same instant by a start gate, and
     * returns their results in task order. Used by every parallel test.
     */
    protected static <T> List<T> runTogether(List<Callable<T>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        CountDownLatch ready = new CountDownLatch(tasks.size());
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> task : tasks) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return task.call();
                }));
            }
            ready.await(10, TimeUnit.SECONDS);
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> f : futures) {
                results.add(f.get(60, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}
