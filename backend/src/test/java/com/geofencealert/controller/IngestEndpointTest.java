package com.geofencealert.controller;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import com.geofencealert.support.PostgisTestBase;

/** Contract of POST /api/v1/reports/batch and GET /api/v1/stats: limits, media type, counts. */
@SuppressWarnings("rawtypes")
class IngestEndpointTest extends PostgisTestBase {

    private final Instant t0 = Instant.now().minusSeconds(3600);

    @Test
    void wrongContentTypeIs415Problem() {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(tokenFor(FEED));
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<Map> response = http.exchange("/api/v1/reports/batch", HttpMethod.POST,
                new HttpEntity<>("{}", headers), Map.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        assertThat(response.getBody()).containsEntry("code", "UNSUPPORTED_MEDIA_TYPE");
    }

    @Test
    void moreThan1000NonEmptyLinesIs413AndNothingIsStored() {
        String asset = newAssetId();
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < 1001; i++) {
            lines.add(line(newReportId(), asset, t0.plusSeconds(i)));
        }
        ResponseEntity<Map> response = postBatch(ndjson(lines));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
        assertThat(response.getBody()).containsEntry("code", "PAYLOAD_TOO_LARGE");
        assertThat(trackSize(asset)).isZero();
    }

    @Test
    void exactly1000LinesIsAccepted() {
        String asset = newAssetId();
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            lines.add(line(newReportId(), asset, t0.plusSeconds(i)));
        }
        ResponseEntity<Map> response = postBatch(ndjson(lines));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(intOf(response, "accepted")).isEqualTo(1000);
    }

    @Test
    void bodyOverFiveMegabytesIs413() {
        // Few lines, but each very long: the byte limit applies, not the line limit.
        String longLine = "x".repeat(10_000);
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < 530; i++) {
            lines.add(longLine);
        }
        ResponseEntity<Map> response = postBatch(ndjson(lines));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
    }

    @Test
    void statsCountEveryOutcomeAndNewAssets() {
        Map before = get("/api/v1/stats", FEED, Map.class).getBody();
        String asset = newAssetId();
        String reportLine = line(newReportId(), asset, t0);
        postBatch(ndjson(List.of(reportLine, reportLine, "garbage")));
        Map after = get("/api/v1/stats", FEED, Map.class).getBody();

        assertThat(delta(before, after, "received")).isEqualTo(3);
        assertThat(delta(before, after, "accepted")).isEqualTo(1);
        assertThat(delta(before, after, "duplicates")).isEqualTo(1);
        assertThat(delta(before, after, "rejected")).isEqualTo(1);
        assertThat(delta(before, after, "assets")).isEqualTo(1);
        assertThat(after).containsKey("alerts");
    }

    @Test
    void positionInsideAZoneRecordsTheZone() {
        String asset = newAssetId();
        // Inside both overlapping zones Z-04 and Z-05.
        postBatch(ndjson(List.of(line(newReportId(), asset, t0, 32.6, 174.8))));
        String zones = jdbc.queryForObject("SELECT array_to_string(zone_ids, ',') FROM asset_position WHERE asset_id = ?",
                String.class, asset);
        assertThat(zones).isEqualTo("Z-04,Z-05");
    }

    @Test
    void rejectionsLimitOutsideRangeIs400() {
        ResponseEntity<Map> response = get("/api/v1/rejections?limit=501", OP1, Map.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).containsEntry("code", "VALIDATION_FAILED");
    }

    private static long delta(Map before, Map after, String field) {
        return ((Number) after.get(field)).longValue() - ((Number) before.get(field)).longValue();
    }
}
