package com.geofencealert.controller;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;

import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import com.nimbusds.jose.jwk.source.ImmutableSecret;

import com.geofencealert.support.PostgisTestBase;

/** Login, role checks and the house conventions for errors and request ids. */
@SuppressWarnings("rawtypes") // response bodies are read as plain JSON maps
class AuthAndConventionsTest extends PostgisTestBase {

    @Test
    void loginReturnsBearerTokenAndRole() {
        ResponseEntity<Map> response = http.postForEntity("/api/v1/auth/login",
                Map.of("username", OP1, "password", "test-only-op01-pw"), Map.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).containsEntry("tokenType", "Bearer")
                .containsEntry("user", Map.of("username", OP1, "role", "OPERATOR"));
        assertThat((String) response.getBody().get("accessToken")).isNotBlank();
        assertThat((Integer) response.getBody().get("expiresInSec")).isGreaterThan(3600);
    }

    @Test
    void wrongPasswordAndUnknownUserGetTheSame401Problem() {
        for (Map<String, String> body : new Map[] {
                Map.of("username", OP1, "password", "wrong"),
                Map.of("username", "nobody", "password", "wrong") }) {
            ResponseEntity<Map> response = http.postForEntity("/api/v1/auth/login", body, Map.class);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
            assertThat(response.getBody()).containsEntry("code", "UNAUTHENTICATED")
                    .containsEntry("detail", "Invalid username or password");
        }
    }

    @Test
    void loginWithoutUsernameIsValidationFailed() {
        ResponseEntity<Map> response = http.postForEntity("/api/v1/auth/login", Map.of("password", "x"), Map.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).containsEntry("code", "VALIDATION_FAILED");
    }

    @Test
    void requestWithoutTokenIsUnauthenticated() {
        ResponseEntity<Map> response = http.getForEntity("/api/v1/alerts", Map.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(response.getBody()).containsEntry("code", "UNAUTHENTICATED");
    }

    @Test
    void tamperedOrExpiredTokenIsUnauthenticated() {
        String valid = tokenFor(OP1);
        String tampered = valid.substring(0, valid.length() - 2) + (valid.endsWith("A") ? "BB" : "AA");
        assertThat(http.exchange("/api/v1/alerts", HttpMethod.GET, withToken(tampered), Map.class).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);

        // Correctly signed with the right key, but expired an hour ago.
        var key = new SecretKeySpec("test-only-signing-key-0123456789abcdef".getBytes(StandardCharsets.UTF_8),
                "HmacSHA256");
        String expired = new NimbusJwtEncoder(new ImmutableSecret<>(key)).encode(JwtEncoderParameters.from(
                JwsHeader.with(MacAlgorithm.HS256).build(),
                JwtClaimsSet.builder().issuer("geofence-alert").subject(OP1).claim("role", "OPERATOR")
                        .issuedAt(Instant.now().minusSeconds(7200)).expiresAt(Instant.now().minusSeconds(3600))
                        .build())).getTokenValue();
        assertThat(http.exchange("/api/v1/alerts", HttpMethod.GET, withToken(expired), Map.class).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void ingestRoleMayNotReadAlerts() {
        ResponseEntity<Map> response = http.exchange("/api/v1/alerts", HttpMethod.GET, withToken(tokenFor(FEED)),
                Map.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getBody()).containsEntry("code", "FORBIDDEN");
    }

    @Test
    void operatorMayNotIngest() {
        ResponseEntity<Map> response = http.exchange("/api/v1/reports/batch", HttpMethod.POST,
                withToken(tokenFor(OP1)), Map.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void unknownPathIsNotFoundProblem() {
        ResponseEntity<Map> response = http.exchange("/api/v1/no-such-thing", HttpMethod.GET,
                withToken(tokenFor(OP1)), Map.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(response.getBody()).containsEntry("code", "NOT_FOUND");
        assertThat(response.getBody().toString()).doesNotContain("Exception", "org.springframework");
    }

    @Test
    void requestIdIsEchoedOrCreated() {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Request-Id", "abc-123");
        ResponseEntity<Map> echoed = http.exchange("/health", HttpMethod.GET, new HttpEntity<>(headers), Map.class);
        assertThat(echoed.getHeaders().getFirst("X-Request-Id")).isEqualTo("abc-123");

        ResponseEntity<Map> created = http.getForEntity("/health", Map.class);
        assertThat(created.getHeaders().getFirst("X-Request-Id")).isNotBlank();

        // Values that are not short and plain are replaced, not echoed into logs or responses.
        for (String unsafe : new String[] { "bad id <script>INJECTED</script>", "INJECTED-" + "x".repeat(80) }) {
            headers.set("X-Request-Id", unsafe);
            ResponseEntity<Map> replaced = http.exchange("/health", HttpMethod.GET, new HttpEntity<>(headers),
                    Map.class);
            assertThat(replaced.getHeaders().getFirst("X-Request-Id")).isNotBlank().doesNotContain("INJECTED");
        }
    }

    @Test
    void problemCarriesTheRequestId() {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Request-Id", "trace-me-42");
        ResponseEntity<Map> response = http.exchange("/api/v1/alerts", HttpMethod.GET, new HttpEntity<>(headers),
                Map.class);
        assertThat(response.getBody()).containsEntry("requestId", "trace-me-42");
    }
}
