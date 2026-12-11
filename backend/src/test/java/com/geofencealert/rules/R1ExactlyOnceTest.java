package com.geofencealert.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import com.geofencealert.support.PostgisTestBase;

/**
 * R1 Exactly-once effect: delivering a report again, once or many times, at any time and on any
 * connection, changes nothing: no second track point and no change to the current position.
 * (No new alert: covered with the alert rule tests.)
 *
 * Breaks if: the unique constraint on report.report_id or ON CONFLICT DO NOTHING is removed,
 * or duplicates are allowed to reach the position update.
 */
@SuppressWarnings("rawtypes")
class R1ExactlyOnceTest extends PostgisTestBase {

    private final Instant t0 = Instant.now().minusSeconds(3600);

    @Test
    void sameBatchDeliveredTwiceChangesNothing() {
        String asset = newAssetId();
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            lines.add(line(newReportId(), asset, t0.plusSeconds(i)));
        }
        String body = ndjson(lines);

        ResponseEntity<Map> first = postBatch(body);
        assertThat(intOf(first, "accepted")).isEqualTo(20);
        Long versionAfterFirst = positionVersion(asset);

        ResponseEntity<Map> second = postBatch(body);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(intOf(second, "accepted")).isZero();
        assertThat(intOf(second, "duplicates")).isEqualTo(20);
        assertThat(trackSize(asset)).isEqualTo(20);
        assertThat(positionVersion(asset)).as("position untouched").isEqualTo(versionAfterFirst);
    }

    @Test
    void sameBatchDeliveredOnEightConnectionsAtOnceIsStoredOnce() throws Exception {
        List<String> assets = List.of(newAssetId(), newAssetId(), newAssetId(), newAssetId(), newAssetId());
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            lines.add(line(newReportId(), assets.get(i % assets.size()), t0.plusSeconds(i)));
        }
        String body = ndjson(lines);

        List<Callable<ResponseEntity<Map>>> deliveries = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            deliveries.add(() -> postBatch(body));
        }
        List<ResponseEntity<Map>> results = runTogether(deliveries);

        int accepted = results.stream().mapToInt(r -> intOf(r, "accepted")).sum();
        int duplicates = results.stream().mapToInt(r -> intOf(r, "duplicates")).sum();
        assertThat(accepted).as("each report accepted exactly once across all connections").isEqualTo(50);
        assertThat(duplicates).isEqualTo(8 * 50 - 50);
        for (String asset : assets) {
            assertThat(trackSize(asset)).isEqualTo(10);
        }
    }

    @Test
    void duplicateWithDifferentContentDoesNotMoveThePosition() {
        String asset = newAssetId();
        String reportId = newReportId();
        postBatch(ndjson(List.of(line(reportId, asset, t0, 10.0, 10.0))));

        // Same reportId, newer time and another place: still the same report, so nothing changes.
        ResponseEntity<Map> again = postBatch(ndjson(List.of(line(reportId, asset, t0.plusSeconds(60), 10.5, 10.5))));
        assertThat(intOf(again, "duplicates")).isEqualTo(1);
        assertThat(trackSize(asset)).isEqualTo(1);
        Double lat = jdbc.queryForObject("SELECT lat FROM asset_position WHERE asset_id = ?", Double.class, asset);
        assertThat(lat).isEqualTo(10.0);
    }

    @Test
    void sameReportTwiceInOneRequestIsOneAcceptedAndOneDuplicate() {
        String asset = newAssetId();
        String reportLine = line(newReportId(), asset, t0);
        ResponseEntity<Map> response = postBatch(ndjson(List.of(reportLine, reportLine)));
        assertThat(intOf(response, "accepted")).isEqualTo(1);
        assertThat(intOf(response, "duplicates")).isEqualTo(1);
        assertThat(trackSize(asset)).isEqualTo(1);
    }

    private Long positionVersion(String asset) {
        return jdbc.queryForObject("SELECT version FROM asset_position WHERE asset_id = ?", Long.class, asset);
    }
}
