package com.geofencealert.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import com.geofencealert.support.PostgisTestBase;

/**
 * R6 Bad input is isolated: a bad line never blocks, delays or corrupts good lines, including
 * those in the same request. Every rejected line is counted and can be inspected later:
 * what it was, why it was rejected and when.
 *
 * Breaks if: validation fails the whole request, a rejected line is not stored or counted, or
 * line numbers do not match the non-empty lines of the request.
 */
@SuppressWarnings({ "rawtypes", "unchecked" })
class R6BadInputIsolatedTest extends PostgisTestBase {

    private final Instant t0 = Instant.now().minusSeconds(3600);

    @Test
    void goodLinesAroundBadLinesAreAllAcceptedAndEachBadLineIsNamed() {
        String asset = newAssetId();
        String requestId = "r6-" + UUID.randomUUID();
        List<String> lines = List.of(
                line(newReportId(), asset, t0),                                        // 1 good
                "{\"reportId\":\"x\",\"assetId\":",                                    // 2 truncated
                line(newReportId(), asset, t0.plusSeconds(1)),                         // 3 good
                "{\"assetId\":\"" + asset + "\",\"observedAt\":\"" + t0 + "\",\"lat\":1,\"lon\":1}",  // 4 no reportId
                line(newReportId(), asset, t0, 210, 10),                               // 5 lat out of range
                line(newReportId(), asset, t0).replace(t0.toString(), "yesterday"),   // 6 bad time
                line(newReportId(), "<script>alert(1)</script>", t0),                  // 7 bad assetId
                line(newReportId(), asset, t0.plusSeconds(2)));                        // 8 good
        // Empty lines do not count as lines.
        String body = String.join("\n\n", lines) + "\n";

        ResponseEntity<Map> response = postBatch(body, requestId);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(intOf(response, "received")).isEqualTo(8);
        assertThat(intOf(response, "accepted")).isEqualTo(3);
        assertThat(intOf(response, "rejected")).isEqualTo(5);
        List<Map> rejections = (List<Map>) response.getBody().get("rejections");
        assertThat(rejections).extracting(r -> r.get("line")).containsExactly(2, 4, 5, 6, 7);
        assertThat(rejections).extracting(r -> r.get("code")).containsExactly(
                "MALFORMED_JSON", "MISSING_FIELD", "INVALID_COORDINATE", "INVALID_TIMESTAMP", "INVALID_FIELD");
        assertThat(trackSize(asset)).isEqualTo(3);

        // Inspectable later: what it was, why, and when.
        List<Map<String, Object>> stored = jdbc.queryForList(
                "SELECT line_no, code, raw, received_at FROM rejected_line WHERE request_id = ? ORDER BY line_no",
                requestId);
        assertThat(stored).hasSize(5);
        assertThat(stored.get(0)).containsEntry("code", "MALFORMED_JSON").containsEntry("raw", lines.get(1));
        assertThat(stored).allSatisfy(row -> assertThat(row.get("received_at")).isNotNull());
    }

    @Test
    void aRequestOfOnlyBadLinesIsStill200AndCounted() {
        Map statsBefore = get("/api/v1/stats", OP1, Map.class).getBody();
        ResponseEntity<Map> response = postBatch("\"heartbeat\"\nnot json\n{}\n");
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(intOf(response, "rejected")).isEqualTo(3);
        Map statsAfter = get("/api/v1/stats", OP1, Map.class).getBody();
        assertThat(((Number) statsAfter.get("rejected")).longValue() - ((Number) statsBefore.get("rejected")).longValue())
                .isEqualTo(3);
    }

    @Test
    void badBatchesInParallelDoNotStopGoodBatches() throws Exception {
        List<String> assets = new ArrayList<>();
        List<Callable<ResponseEntity<Map>>> deliveries = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            String asset = newAssetId();
            assets.add(asset);
            List<String> good = new ArrayList<>();
            for (int j = 0; j < 25; j++) {
                good.add(line(newReportId(), asset, t0.plusSeconds(j)));
            }
            deliveries.add(() -> postBatch(ndjson(good)));
            deliveries.add(() -> postBatch("{broken\n\"x\"\n" + line(newReportId(), "bad id", t0) + "\n"));
        }
        List<ResponseEntity<Map>> results = runTogether(deliveries);
        assertThat(results).allSatisfy(r -> assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK));
        for (String asset : assets) {
            assertThat(trackSize(asset)).isEqualTo(25);
        }
    }

    @Test
    void rejectedLinesCanBeListedThroughTheApi() {
        String requestId = "r6-list-" + UUID.randomUUID();
        postBatch("not json\n", requestId);
        // Walk the pages until our line appears.
        String cursor = null;
        boolean found = false;
        do {
            String path = "/api/v1/rejections?limit=500" + (cursor == null ? "" : "&cursor=" + cursor);
            Map page = get(path, SUPERVISOR, Map.class).getBody();
            for (Map item : (List<Map>) page.get("items")) {
                if (requestId.equals(item.get("requestId"))) {
                    found = true;
                    assertThat(item).containsEntry("code", "MALFORMED_JSON").containsEntry("raw", "not json")
                            .containsKey("receivedAt");
                }
            }
            cursor = (String) page.get("nextCursor");
        } while (cursor != null && !found);
        assertThat(found).isTrue();
    }
}
