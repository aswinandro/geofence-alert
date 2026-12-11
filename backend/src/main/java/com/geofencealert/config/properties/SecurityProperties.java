package com.geofencealert.config.properties;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Deploy-time security settings. All of them come from the environment or mounted files.
 *
 * @param usersFile     path of the users file (JSON array of username, role, password);
 *                      "classpath:" is accepted for tests
 * @param jwtSecretFile path of a file holding the HMAC signing key, shared by every instance
 * @param jwtSecret     the signing key itself; only used when no file is given (tests, local dev)
 * @param tokenTtl      token lifetime; must comfortably exceed a full feed replay
 * @param issuer        issuer claim written into and required from every token
 */
@ConfigurationProperties(prefix = "geofence.security")
public record SecurityProperties(
        String usersFile,
        String jwtSecretFile,
        String jwtSecret,
        Duration tokenTtl,
        String issuer) {
}
