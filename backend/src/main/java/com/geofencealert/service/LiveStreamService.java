package com.geofencealert.service;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.geofencealert.config.properties.LiveProperties;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;

/**
 * Server-Sent Events to the consoles connected to this instance.
 *
 * One {@link ChangeFeed} per instance reads committed changes from the database (written by
 * either instance) and sends each poll's changes to every client as at most two events:
 * {@code assets} and {@code alerts}. Each client has a bounded queue drained by its own virtual
 * thread, so a slow client never holds up the poller or other clients; a client whose queue is
 * full is disconnected and reloads the snapshot when it reconnects.
 */
@Service
public class LiveStreamService {

    private static final Logger log = LoggerFactory.getLogger(LiveStreamService.class);

    /** One event to send: name (null for a comment) and its data. */
    private record Event(String name, String data) {
    }

    private final class Client {
        private final SseEmitter emitter = new SseEmitter(properties.streamTimeout().toMillis());
        private final BlockingQueue<Event> queue = new ArrayBlockingQueue<>(properties.clientQueue());
        private volatile boolean closed;

        void drain() {
            try {
                while (!closed) {
                    Event event = queue.take();
                    SseEmitter.SseEventBuilder builder = event.name() == null
                            ? SseEmitter.event().comment(event.data())
                            : SseEmitter.event().name(event.name()).data(event.data());
                    emitter.send(builder);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException | IllegalStateException e) {
                // The client went away; nothing to report.
            } finally {
                close();
            }
        }

        void offer(Event event) {
            if (!closed && !queue.offer(event)) {
                log.info("Live client too slow ({} events queued), disconnecting it", properties.clientQueue());
                slowClients.increment();
                emitter.complete();
                close();
            }
        }

        void close() {
            if (!closed) {
                closed = true;
                clients.remove(this);
                queue.clear();
            }
        }
    }

    private final LiveProperties properties;
    private final ObjectMapper objectMapper;
    private final ChangeFeed feed;
    private final Set<Client> clients = ConcurrentHashMap.newKeySet();
    private final ExecutorService senders = Executors.newVirtualThreadPerTaskExecutor();
    private final Counter slowClients;
    private final Counter pollErrors;

    public LiveStreamService(LiveProperties properties, ObjectMapper objectMapper, LiveChangeReader reader,
            MeterRegistry metrics) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.feed = new ChangeFeed(reader);
        this.slowClients = Counter.builder("live.clients.disconnected.slow").register(metrics);
        this.pollErrors = Counter.builder("live.poll.errors").register(metrics);
        metrics.gauge("live.clients", clients, Set::size);
    }

    /** Opens a stream. The first event, {@code hello}, tells the client it is live and on which instance. */
    public SseEmitter subscribe() {
        Client client = new Client();
        client.emitter.onCompletion(client::close);
        client.emitter.onTimeout(client::close);
        client.emitter.onError(e -> client.close());
        clients.add(client);
        client.offer(new Event("hello", json(Map.of("instance", properties.instanceName(),
                "serverTime", Instant.now(), "heartbeatSec", properties.heartbeatSeconds()))));
        senders.submit(client::drain);
        return client.emitter;
    }

    /** Reads committed changes and sends them to every client of this instance. */
    @Scheduled(fixedDelayString = "${geofence.live.poll-interval-ms}")
    public void poll() {
        try {
            LiveChangeReader.LiveChanges changes = feed.poll();
            if (changes.isEmpty() || clients.isEmpty()) {
                return;
            }
            if (!changes.assets().isEmpty()) {
                broadcast(new Event("assets", json(changes.assets())));
            }
            if (!changes.alerts().isEmpty()) {
                broadcast(new Event("alerts", json(changes.alerts())));
            }
        } catch (RuntimeException e) {
            // The next poll retries from the same horizon, so nothing is lost.
            pollErrors.increment();
            log.warn("Live poll failed: {}", e.getMessage());
        }
    }

    @Scheduled(fixedRateString = "#{${geofence.live.heartbeat-seconds} * 1000}")
    public void heartbeat() {
        broadcast(new Event(null, "keep-alive"));
    }

    public int clientCount() {
        return clients.size();
    }

    private void broadcast(Event event) {
        for (Client client : clients) {
            client.offer(event);
        }
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialise live event", e);
        }
    }

    /**
     * Closes every stream as soon as shutdown begins. ContextClosedEvent comes before the web
     * server's graceful shutdown, which would otherwise wait its full timeout for these
     * long-lived requests. Consoles reconnect at once and the load balancer sends them to the
     * other instance.
     */
    @EventListener(ContextClosedEvent.class)
    void closeStreamsOnShutdown() {
        log.info("Shutting down: closing {} live streams", clients.size());
        clients.forEach(c -> {
            c.emitter.complete();
            c.close();
        });
    }

    @PreDestroy
    void shutdown() {
        clients.forEach(c -> {
            c.emitter.complete();
            c.close();
        });
        senders.shutdownNow();
    }
}
