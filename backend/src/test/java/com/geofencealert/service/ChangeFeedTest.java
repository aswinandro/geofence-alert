package com.geofencealert.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.geofencealert.dto.response.LiveAssetResponse;
import com.geofencealert.support.PostgisTestBase;

/**
 * The live change feed delivers every committed change exactly once, even when transactions
 * commit in a different order than they took their version numbers.
 *
 * Breaks if: the feed polls by "version greater than the last one seen" (the held change below
 * would be skipped forever), or reads the horizon and the rows in different snapshots.
 */
class ChangeFeedTest extends PostgisTestBase {

    @Autowired
    LiveChangeReader reader;

    @Autowired
    DataSource dataSource;

    private final Instant t0 = Instant.now().minusSeconds(3600);

    private static List<String> assetIds(LiveChangeReader.LiveChanges changes) {
        return changes.assets().stream().map(LiveAssetResponse::assetId).toList();
    }

    @Test
    void aChangeCommittedLateIsDeliveredAndNothingIsDeliveredTwice() throws Exception {
        String early = newAssetId();
        String later = newAssetId();
        report(early, t0, OUTSIDE);
        report(later, t0, OUTSIDE);

        ChangeFeed feed = new ChangeFeed(reader);
        feed.poll();                                   // establishes the horizon
        drain(feed);                                   // anything still in flight from other tests

        try (Connection held = dataSource.getConnection()) {
            held.setAutoCommit(false);
            try (Statement st = held.createStatement()) {
                // Transaction A changes asset `early` and takes its version first, then stays open.
                st.executeUpdate("UPDATE asset_position SET lat = 11, version = nextval('live_version'), "
                        + "changed_xid = pg_current_xact_id() WHERE asset_id = '" + early + "'");
            }
            // Transaction B changes asset `later`, takes a higher version, and commits first.
            report(later, t0.plusSeconds(1), OUTSIDE);

            LiveChangeReader.LiveChanges whileHeld = feed.poll();
            assertThat(assetIds(whileHeld))
                    .as("B is held back while the older transaction A is still running")
                    .doesNotContain(later, early);
            held.commit();
        }

        LiveChangeReader.LiveChanges afterCommit = feed.poll();
        assertThat(assetIds(afterCommit)).as("both changes arrive once A has finished").contains(early, later);
        assertThat(afterCommit.assets()).filteredOn(a -> a.assetId().equals(early))
                .singleElement().satisfies(a -> assertThat(a.lat()).isEqualTo(11.0));

        assertThat(assetIds(feed.poll())).as("nothing is delivered twice").doesNotContain(early, later);
    }

    @Test
    void alertChangesAreDeliveredWithTheirStatus() {
        ChangeFeed feed = new ChangeFeed(reader);
        feed.poll();
        String alertId = newOpenAlert();
        post("/api/v1/alerts/" + alertId + "/claim", OP1, null);
        LiveChangeReader.LiveChanges changes = drain(feed);
        assertThat(changes.alerts()).filteredOn(a -> a.alertId().equals(alertId))
                .singleElement().satisfies(a -> {
                    assertThat(a.status().name()).isEqualTo("CLAIMED");
                    assertThat(a.claimedBy()).isEqualTo(OP1);
                });
    }

    /** Polls until the horizon passes every transaction committed so far (other sessions may lag briefly). */
    private static LiveChangeReader.LiveChanges drain(ChangeFeed feed) {
        List<LiveAssetResponse> assets = new java.util.ArrayList<>();
        List<com.geofencealert.dto.response.LiveAlertResponse> alerts = new java.util.ArrayList<>();
        String horizon = null;
        for (int i = 0; i < 20; i++) {
            LiveChangeReader.LiveChanges c = feed.poll();
            assets.addAll(c.assets());
            alerts.addAll(c.alerts());
            if (c.horizon().equals(horizon) && c.isEmpty()) {
                break;
            }
            horizon = c.horizon();
            sleep(50);
        }
        return new LiveChangeReader.LiveChanges(horizon, assets, alerts);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
