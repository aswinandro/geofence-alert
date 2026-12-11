package com.geofencealert.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.geofencealert.support.PostgisTestBase;

/**
 * The alert rule: an alert is raised when an asset's current position changes from outside a
 * RESTRICTED zone (or from no position) to inside it. Covers the zone file's edge cases
 * (overlap, hole, multi-part, 180 degree meridian, advisory) and the interplay with R1 and R2.
 */
class AlertRuleTest extends PostgisTestBase {

    private final Instant t0 = Instant.now().minusSeconds(3600);

    private List<Map<String, Object>> alertsOf(String asset) {
        return jdbc.queryForList(
                "SELECT zone_id, status, trigger_report_id FROM alert WHERE asset_id = ? ORDER BY zone_id", asset);
    }

    @Test
    void firstReportInsideARestrictedZoneRaisesOneOpenAlert() {
        String asset = newAssetId();
        String reportId = newReportId();
        postBatch(ndjson(List.of(line(reportId, asset, t0, IN_Z01[0], IN_Z01[1]))));
        assertThat(alertsOf(asset)).singleElement().satisfies(a -> {
            assertThat(a).containsEntry("zone_id", "Z-01").containsEntry("status", "OPEN")
                    .containsEntry("trigger_report_id", reportId);
        });
    }

    @Test
    void enteringFromOutsideRaisesAnAlertAndStayingInsideRaisesNoMore() {
        String asset = newAssetId();
        report(asset, t0, OUTSIDE);
        assertThat(alertIds(asset)).isEmpty();
        report(asset, t0.plusSeconds(1), IN_Z01);
        report(asset, t0.plusSeconds(2), IN_Z01_OTHER);   // still inside Z-01
        assertThat(alertIds(asset)).hasSize(1);
    }

    @Test
    void advisoryZoneNeverRaisesAnAlert() {
        String asset = newAssetId();
        report(asset, t0, IN_Z09);
        assertThat(alertIds(asset)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT array_to_string(zone_ids, ',') FROM asset_position WHERE asset_id = ?",
                String.class, asset)).isEqualTo("Z-09");
    }

    @Test
    void overlappingZonesEachRaiseTheirOwnAlert() {
        String asset = newAssetId();
        report(asset, t0, new double[] { 32.6, 174.8 });
        assertThat(alertsOf(asset)).extracting(a -> a.get("zone_id")).containsExactly("Z-04", "Z-05");
    }

    @Test
    void pointInAHoleIsOutside() {
        String asset = newAssetId();
        report(asset, t0, new double[] { 39.6, 173.2 });   // hole of Z-03
        assertThat(alertIds(asset)).isEmpty();
        report(asset, t0.plusSeconds(1), new double[] { 39.2, 172.7 });   // ring of Z-03
        assertThat(alertsOf(asset)).extracting(a -> a.get("zone_id")).containsExactly("Z-03");
    }

    @Test
    void movingBetweenPartsOfAMultiPolygonIsStayingInside() {
        String asset = newAssetId();
        report(asset, t0, new double[] { 33.2, 167.2 });              // Z-06 part one
        report(asset, t0.plusSeconds(1), new double[] { 33.5, 168.1 }); // Z-06 part two, no report in between
        assertThat(alertIds(asset)).hasSize(1);
    }

    @Test
    void zoneAcrossThe180MeridianAlertsOnBothSidesButNotOnTheWrongSideOfTheWorld() {
        String east = newAssetId();
        String west = newAssetId();
        String far = newAssetId();
        report(east, t0, new double[] { 34.5, 179.5 });
        report(west, t0, new double[] { 34.5, -179.5 });
        report(far, t0, new double[] { 34.5, 0.0 });
        assertThat(alertsOf(east)).extracting(a -> a.get("zone_id")).containsExactly("Z-08");
        assertThat(alertsOf(west)).extracting(a -> a.get("zone_id")).containsExactly("Z-08");
        assertThat(alertIds(far)).isEmpty();
    }

    @Test
    void lateReportInsideAZoneRaisesNothing() {
        String asset = newAssetId();
        report(asset, t0.plusSeconds(60), OUTSIDE);
        report(asset, t0, IN_Z01);   // older than the current position: track only (R2)
        assertThat(alertIds(asset)).isEmpty();
    }

    @Test
    void redeliveringTheEnteringReportRaisesNoSecondAlert() {
        String asset = newAssetId();
        String enter = line(newReportId(), asset, t0, IN_Z01[0], IN_Z01[1]);
        postBatch(ndjson(List.of(enter)));
        postBatch(ndjson(List.of(enter)));   // R1
        assertThat(alertIds(asset)).hasSize(1);
    }

    @Test
    void anEntryAndExitInsideOneBatchStillRaisesTheAlert() {
        // Reports are applied in event-time order, so a short visit is not hidden by batching.
        String asset = newAssetId();
        String inside = newReportId();
        postBatch(ndjson(List.of(
                line(newReportId(), asset, t0.plusSeconds(2), OUTSIDE[0], OUTSIDE[1]),
                line(inside, asset, t0.plusSeconds(1), IN_Z01[0], IN_Z01[1]),
                line(newReportId(), asset, t0, OUTSIDE[0], OUTSIDE[1]))));
        assertThat(alertsOf(asset)).singleElement().satisfies(a -> assertThat(a).containsEntry("trigger_report_id", inside));
    }
}
