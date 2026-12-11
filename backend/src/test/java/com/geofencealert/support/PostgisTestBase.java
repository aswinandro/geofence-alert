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

    /** The shared database container (for tests that need their own database in it). */
    protected static PostgreSQLContainer<?> postgis() {
        return POSTGIS;
    }

    public static final String FEED = "feed";
    public static final String SUPERVISOR = "sup01";
    public static final String OP1 = "op01";
    public static final String OP2 = "op02";

    public static final MediaType NDJSON = MediaType.parseMediaType("application/x-ndjson");

    /** The ten test operators op01..op10 (all OPERATOR). */
    public static final List<String> OPERATORS = List.of(
            "op01", "op02", "op03", "op04", "op05", "op06", "op07", "op08", "op09", "op10");

    // Points used by the alert tests (lat, lon).
    protected static final double[] OUTSIDE = { 10.0, 10.0 };
    protected static final double[] IN_Z01 = { 38.3, 168.4 };          // RESTRICTED Z-01
    protected static final double[] IN_Z01_OTHER = { 38.1, 168.1 };    // also Z-01
    protected static final double[] IN_Z09 = { 40.8, 169.9 };          // ADVISORY Z-09

    @Autowired
    protected TestRestTemplate http;

    @Autowired
    protected JdbcTemplate jdbc;

    private final Map<String, String> tokens = new java.util.concurrent.ConcurrentHashMap<>();

    private static String passwordOf(String username) {
        return switch (username) {
            case FEED -> "test-only-feed-pw";
            case SUPERVISOR -> "test-only-sup-pw";
            default -> "test-only-" + username + "-pw";
        };
    }

    /** Signs in through the real login endpoint (once per user and test instance). */
    protected String tokenFor(String username) {
        return tokens.computeIfAbsent(username, this::login);
    }

    private String login(String username) {
        ResponseEntity<Map> response = http.postForEntity("/api/v1/auth/login",
                Map.of("username", username, "password", passwordOf(username)), Map.class);
        if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
            throw new IllegalStateException("login failed for " + username + ": " + response.getStatusCode());
        }
        return (String) response.getBody().get("accessToken");
    }

    /** POST with a JSON body (or none) as the given user. */
    protected ResponseEntity<Map> post(String path, String username, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(tokenFor(username));
        headers.setContentType(MediaType.APPLICATION_JSON);
        return http.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), Map.class);
    }

    // ---- alert helpers -----------------------------------------------------------------------

    /** Ids of all alerts of an asset, oldest first. */
    protected List<Long> alertIds(String assetId) {
        return jdbc.queryForList("SELECT id FROM alert WHERE asset_id = ? ORDER BY id", Long.class, assetId);
    }

    protected int activeAlerts(String assetId, String zoneId) {
        Integer n = jdbc.queryForObject(
                "SELECT count(*) FROM alert WHERE asset_id = ? AND zone_id = ? AND status IN ('OPEN','CLAIMED')",
                Integer.class, assetId, zoneId);
        return n == null ? 0 : n;
    }

    /** Sends one report for the asset at the point, observed at the given time. */
    protected ResponseEntity<Map> report(String assetId, Instant at, double[] point) {
        return postBatch(ndjson(List.of(line(newReportId(), assetId, at, point[0], point[1]))));
    }

    /** A fresh asset that has entered Z-01; returns the id of its OPEN alert. */
    protected String newOpenAlert() {
        String asset = newAssetId();
        report(asset, Instant.now().minusSeconds(600), IN_Z01);
        List<Long> ids = alertIds(asset);
        if (ids.size() != 1) {
            throw new IllegalStateException("expected one alert for " + asset + " but found " + ids.size());
        }
        return Long.toString(ids.get(0));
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
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(tokenFor(FEED));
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
