package com.geofencealert.rules;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;

import com.geofencealert.support.PostgisTestBase;

/**
 * R3 One active alert: for one asset and one zone there is never more than one alert that is
 * OPEN or CLAIMED. After it is RESOLVED, the next entry raises a new alert.
 *
 * Breaks if: the partial unique index alert_one_active_per_asset_zone is removed (re-entry while
 * open, or a direct insert, then creates a second active alert).
 */
@SuppressWarnings("rawtypes")
class R3OneActiveAlertTest extends PostgisTestBase {

    private final Instant t0 = Instant.now().minusSeconds(3600);

    @Test
    void reEnteringWhileTheAlertIsOpenOrClaimedRaisesNothing() {
        String asset = newAssetId();
        report(asset, t0, IN_Z01);
        report(asset, t0.plusSeconds(1), OUTSIDE);
        report(asset, t0.plusSeconds(2), IN_Z01);          // re-entry while OPEN
        assertThat(alertIds(asset)).hasSize(1);

        String alertId = alertIds(asset).get(0).toString();
        post("/api/v1/alerts/" + alertId + "/claim", OP1, null);
        report(asset, t0.plusSeconds(3), OUTSIDE);
        report(asset, t0.plusSeconds(4), IN_Z01);          // re-entry while CLAIMED
        assertThat(alertIds(asset)).hasSize(1);
    }

    @Test
    void afterResolveTheNextEntryRaisesANewAlert() {
        String asset = newAssetId();
        report(asset, t0, IN_Z01);
        String first = alertIds(asset).get(0).toString();
        post("/api/v1/alerts/" + first + "/claim", OP1, null);
        post("/api/v1/alerts/" + first + "/resolve", OP1, Map.of("note", "checked, false alarm"));

        report(asset, t0.plusSeconds(1), IN_Z01_OTHER);    // still inside: no entry, no alert
        assertThat(alertIds(asset)).hasSize(1);

        report(asset, t0.plusSeconds(2), OUTSIDE);
        report(asset, t0.plusSeconds(3), IN_Z01);          // a new entry
        assertThat(alertIds(asset)).hasSize(2);
        assertThat(activeAlerts(asset, "Z-01")).isEqualTo(1);
    }

    @Test
    void theDatabaseRefusesASecondActiveAlertWhateverCodeTriesIt() {
        String alertId = newOpenAlert();
        Map<String, Object> alert = jdbc.queryForMap("SELECT asset_id, zone_id FROM alert WHERE id = ?",
                Long.parseLong(alertId));
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO alert (asset_id, zone_id, status, trigger_report_id, trigger_observed_at, version)
                VALUES (?, ?, 'OPEN', 'direct', now(), nextval('live_version'))
                """, alert.get("asset_id"), alert.get("zone_id")))
                .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void parallelBatchesOfInAndOutReportsNeverHoldTwoActiveAlerts() throws Exception {
        String asset = newAssetId();
        // 40 reports alternating inside and outside Z-01, delivered as 8 batches on 8 connections.
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            double[] p = i % 2 == 0 ? IN_Z01 : OUTSIDE;
            lines.add(line(newReportId(), asset, t0.plusSeconds(i), p[0], p[1]));
        }
        List<Callable<ResponseEntity<Map>>> deliveries = new ArrayList<>();
        for (int b = 0; b < 8; b++) {
            List<String> batch = lines.subList(b * 5, b * 5 + 5);
            deliveries.add(() -> postBatch(ndjson(batch)));
        }
        runTogether(deliveries);
        assertThat(activeAlerts(asset, "Z-01")).isEqualTo(1);
        assertThat(alertIds(asset)).hasSize(1);
    }
}
