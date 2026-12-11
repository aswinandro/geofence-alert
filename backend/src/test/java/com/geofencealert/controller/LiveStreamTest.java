package com.geofencealert.controller;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;

import com.geofencealert.support.PostgisTestBase;

/** The live stream end to end over HTTP: hello, asset and alert events, auth, and the snapshot. */
@SuppressWarnings({ "rawtypes", "unchecked" })
class LiveStreamTest extends PostgisTestBase {

    @LocalServerPort
    int port;

    /** One parsed SSE event. */
    record SseEvent(String name, String data) {
    }

    /** Opens the stream as the user and returns a queue that receives its events. */
    private BlockingQueue<SseEvent> openStream(String user) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/live/stream"))
                .header("Authorization", "Bearer " + tokenFor(user))
                .header("Accept", "text/event-stream")
                .GET().build();
        HttpResponse<Stream<String>> response = HttpClient.newHttpClient()
                .send(request, HttpResponse.BodyHandlers.ofLines());
        assertThat(response.statusCode()).isEqualTo(200);
        BlockingQueue<SseEvent> events = new LinkedBlockingQueue<>();
        Thread reader = new Thread(() -> {
            String[] name = { null };
            response.body().forEach(line -> {
                if (line.startsWith("event:")) {
                    name[0] = line.substring("event:".length()).trim();
                } else if (line.startsWith("data:") && name[0] != null) {
                    events.add(new SseEvent(name[0], line.substring("data:".length())));
                    name[0] = null;
                }
            });
        });
        reader.setDaemon(true);
        reader.start();
        return events;
    }

    /** Waits for an event of that name whose data contains the text. */
    private static SseEvent await(BlockingQueue<SseEvent> events, String name, String contains) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            SseEvent event = events.poll(200, TimeUnit.MILLISECONDS);
            if (event != null && event.name().equals(name) && event.data().contains(contains)) {
                return event;
            }
        }
        throw new AssertionError("no '" + name + "' event containing " + contains + " within 10 s");
    }

    @Test
    void streamSaysHelloThenCarriesPositionsAndAlerts() throws Exception {
        BlockingQueue<SseEvent> events = openStream(OP1);
        SseEvent hello = await(events, "hello", "instance");
        assertThat(hello.data()).contains("heartbeatSec");

        String asset = newAssetId();
        report(asset, Instant.now().minusSeconds(60), IN_Z01);

        SseEvent assets = await(events, "assets", asset);
        assertThat(assets.data()).contains("\"zoneIds\":[\"Z-01\"]").contains("\"version\":");
        SseEvent alerts = await(events, "alerts", asset);
        assertThat(alerts.data()).contains("\"status\":\"OPEN\"").contains("\"zoneId\":\"Z-01\"");
    }

    @Test
    void streamRequiresAnOperatorOrSupervisor() throws Exception {
        HttpResponse<String> anonymous = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/live/stream")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(anonymous.statusCode()).isEqualTo(401);
        HttpResponse<String> feed = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/live/stream"))
                        .header("Authorization", "Bearer " + tokenFor(FEED)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(feed.statusCode()).isEqualTo(403);
    }

    @Test
    void snapshotListsPositionsWithZonesAndActiveAlertsOnly() {
        String alertId = newOpenAlert();
        String asset = (String) get("/api/v1/alerts/" + alertId, OP1, Map.class).getBody().get("assetId");
        String resolved = newOpenAlert();
        post("/api/v1/alerts/" + resolved + "/claim", OP1, null);
        post("/api/v1/alerts/" + resolved + "/resolve", OP1, Map.of("note", "done"));

        boolean found = false;
        String cursor = null;
        do {
            Map page = get("/api/v1/live/assets?limit=5000" + (cursor == null ? "" : "&cursor=" + cursor), OP1,
                    Map.class).getBody();
            for (Map item : (List<Map>) page.get("items")) {
                if (asset.equals(item.get("assetId"))) {
                    found = true;
                    assertThat(item).containsEntry("zoneIds", List.of("Z-01")).containsKey("version");
                }
            }
            cursor = (String) page.get("nextCursor");
        } while (cursor != null);
        assertThat(found).isTrue();

        List<String> active = new java.util.ArrayList<>();
        cursor = null;
        do {
            Map page = get("/api/v1/live/alerts?limit=5000" + (cursor == null ? "" : "&cursor=" + cursor), OP1,
                    Map.class).getBody();
            ((List<Map>) page.get("items")).forEach(i -> active.add((String) i.get("alertId")));
            cursor = (String) page.get("nextCursor");
        } while (cursor != null);
        assertThat(active).contains(alertId).doesNotContain(resolved);
        assertThat(get("/api/v1/live/assets?cursor=garbage", OP1, Map.class).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }
}
