package com.geofencealert.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.Callable;

import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import com.geofencealert.support.PostgisTestBase;

/**
 * R2 Event-time order: the current position of an asset is always its accepted report with the
 * newest observedAt. A late report is stored in the track but never moves the current position.
 *
 * Breaks if: the position is updated by arrival order, the newer-than check or the tie-break is
 * removed, or the row lock on asset_position is dropped (lost updates under parallel batches).
 */
@SuppressWarnings("rawtypes")
class R2EventTimeOrderTest extends PostgisTestBase {

    private final Instant t0 = Instant.now().minusSeconds(3600);

    @Test
    void lateReportIsStoredButDoesNotMoveThePosition() {
        String asset = newAssetId();
        String newer = newReportId();
        String older = newReportId();
        postBatch(ndjson(List.of(line(newer, asset, t0.plusSeconds(60)))));

        ResponseEntity<Map> late = postBatch(ndjson(List.of(line(older, asset, t0))));
        assertThat(intOf(late, "accepted")).as("a late report is accepted").isEqualTo(1);
        assertThat(trackSize(asset)).isEqualTo(2);
        assertThat(currentReportId(asset)).isEqualTo(newer);
    }

    @Test
    void newerReportMovesThePosition() {
        String asset = newAssetId();
        String older = newReportId();
        String newer = newReportId();
        postBatch(ndjson(List.of(line(older, asset, t0))));
        postBatch(ndjson(List.of(line(newer, asset, t0.plusSeconds(1)))));
        assertThat(currentReportId(asset)).isEqualTo(newer);
    }

    @Test
    void inOneBatchTheNewestReportWinsWhateverTheLineOrder() {
        String asset = newAssetId();
        String newest = newReportId();
        postBatch(ndjson(List.of(
                line(newReportId(), asset, t0.plusSeconds(5)),
                line(newest, asset, t0.plusSeconds(9)),
                line(newReportId(), asset, t0.plusSeconds(1)))));
        assertThat(currentReportId(asset)).isEqualTo(newest);
        assertThat(trackSize(asset)).isEqualTo(3);
    }

    @Test
    void equalObservedAtIsDecidedByTheGreaterReportIdInEitherArrivalOrder() {
        String assetA = newAssetId();
        String assetB = newAssetId();
        String low = "TIE-" + assetA + "-A";
        String high = "TIE-" + assetA + "-B";
        // Asset A receives the greater id first, asset B receives it last.
        postBatch(ndjson(List.of(line(high, assetA, t0))));
        postBatch(ndjson(List.of(line(low, assetA, t0))));
        postBatch(ndjson(List.of(line(low + "-2", assetB, t0))));
        postBatch(ndjson(List.of(line(high + "-2", assetB, t0))));
        assertThat(currentReportId(assetA)).isEqualTo(high);
        assertThat(currentReportId(assetB)).isEqualTo(high + "-2");
    }

    @Test
    void shuffledParallelDeliveryEndsAtTheNewestReportOfEveryAsset() throws Exception {
        Random random = new Random(42);
        List<String> assets = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            assets.add(newAssetId());
        }
        List<String> lines = new ArrayList<>();
        Map<String, String> newestByAsset = new HashMap<>();
        Map<String, Instant> newestTime = new HashMap<>();
        for (String asset : assets) {
            for (int i = 0; i < 60; i++) {
                String reportId = newReportId();
                Instant at = t0.plusMillis(random.nextInt(600_000));
                lines.add(line(reportId, asset, at, 10 + random.nextDouble(), 10 + random.nextDouble()));
                Instant best = newestTime.get(asset);
                if (best == null || at.isAfter(best) || (at.equals(best) && reportId.compareTo(newestByAsset.get(asset)) > 0)) {
                    newestTime.put(asset, at);
                    newestByAsset.put(asset, reportId);
                }
            }
        }
        Collections.shuffle(lines, random);

        // 600 lines in 24 batches of 25, delivered by 8 connections at once, every batch mixing assets.
        List<Callable<Integer>> connections = new ArrayList<>();
        for (int c = 0; c < 8; c++) {
            int connection = c;
            connections.add(() -> {
                int accepted = 0;
                for (int b = connection; b < 24; b += 8) {
                    accepted += intOf(postBatch(ndjson(lines.subList(b * 25, b * 25 + 25))), "accepted");
                }
                return accepted;
            });
        }
        int accepted = runTogether(connections).stream().mapToInt(Integer::intValue).sum();

        assertThat(accepted).isEqualTo(600);
        for (String asset : assets) {
            assertThat(currentReportId(asset)).as("current position of %s", asset).isEqualTo(newestByAsset.get(asset));
            assertThat(trackSize(asset)).isEqualTo(60);
        }
    }
}
