package com.geofencealert.service;

import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.geofencealert.database.repository.AlertRepository;
import com.geofencealert.database.repository.AssetPositionRepository;
import com.geofencealert.database.repository.LiveHorizonRepository;
import com.geofencealert.dto.response.LiveAlertResponse;
import com.geofencealert.dto.response.LiveAssetResponse;

/**
 * Reads the changes committed between two transaction horizons, in one snapshot.
 * See V5__live_change_tracking.sql for why this cannot miss a change.
 */
@Service
public class LiveChangeReader {

    /** Changes by transactions with ids in [previous horizon, horizon). */
    public record LiveChanges(String horizon, List<LiveAssetResponse> assets, List<LiveAlertResponse> alerts) {
        public boolean isEmpty() {
            return assets.isEmpty() && alerts.isEmpty();
        }
    }

    private final LiveHorizonRepository horizons;
    private final AssetPositionRepository positions;
    private final AlertRepository alerts;

    public LiveChangeReader(LiveHorizonRepository horizons, AssetPositionRepository positions,
            AlertRepository alerts) {
        this.horizons = horizons;
        this.positions = positions;
        this.alerts = alerts;
    }

    /**
     * REPEATABLE READ: the horizon and the rows come from the same snapshot, so every transaction
     * below the horizon has finished and its committed rows are visible to this read.
     *
     * @param from the horizon returned by the previous call; null on the first call (nothing is
     *             delivered then: a new client loads the snapshot instead)
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public LiveChanges read(String from) {
        String to = horizons.snapshotXmin();
        if (from == null || Long.compareUnsigned(Long.parseUnsignedLong(to), Long.parseUnsignedLong(from)) <= 0) {
            return new LiveChanges(from == null ? to : from, List.of(), List.of());
        }
        return new LiveChanges(to,
                positions.findChangedBetween(from, to).stream().map(LiveAssetResponse::from).toList(),
                alerts.findChangedBetween(from, to).stream().map(LiveAlertResponse::from).toList());
    }
}
