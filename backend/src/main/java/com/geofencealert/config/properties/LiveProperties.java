package com.geofencealert.config.properties;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param pollIntervalMs  how often each instance reads committed changes (latency vs. load)
 * @param heartbeatSeconds interval of keep-alive comments, so proxies keep the stream open and
 *                        clients can tell a quiet stream from a dead one
 * @param streamTimeout   a stream is closed after this long; the client reconnects and resyncs
 * @param clientQueue     events buffered per client; a client that falls further behind is
 *                        disconnected (it reconnects and reloads the snapshot)
 * @param instanceName    name of this instance, sent to clients (helps diagnose two instances)
 */
@ConfigurationProperties(prefix = "geofence.live")
public record LiveProperties(long pollIntervalMs, long heartbeatSeconds, Duration streamTimeout, int clientQueue,
        String instanceName) {
}
