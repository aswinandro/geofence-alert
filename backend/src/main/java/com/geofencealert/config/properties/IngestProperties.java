package com.geofencealert.config.properties;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param maxLines      most non-empty lines in one request (contract: 1,000)
 * @param maxBytes      largest request body (contract: 5 MB)
 * @param futureSkew    how far observedAt may be ahead of server time (clock skew between
 *                      devices and server); later timestamps are rejected
 * @param retryAttempts attempts for a batch whose transaction lost a deadlock
 */
@ConfigurationProperties(prefix = "geofence.ingest")
public record IngestProperties(int maxLines, long maxBytes, Duration futureSkew, int retryAttempts) {
}
