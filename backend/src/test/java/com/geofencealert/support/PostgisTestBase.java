package com.geofencealert.support;

import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Base for integration tests: a real PostgreSQL + PostGIS (same image as production),
 * started once and shared by every test class. Flyway applies the real migrations to it.
 * Users and signing key are test-only values, never the deploy-time ones.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "geofence.security.users-file=classpath:test-users.json",
        "geofence.security.jwt-secret=test-only-signing-key-0123456789abcdef",
        "management.server.port=0"
})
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

    private static final Map<String, String> PASSWORDS = Map.of(
            FEED, "test-only-feed-pw",
            SUPERVISOR, "test-only-sup-pw",
            OP1, "test-only-op01-pw",
            OP2, "test-only-op02-pw");

    @Autowired
    protected TestRestTemplate http;

    /** Signs in through the real login endpoint and returns the bearer token. */
    @SuppressWarnings("rawtypes") // reading one field of the JSON body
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
}
