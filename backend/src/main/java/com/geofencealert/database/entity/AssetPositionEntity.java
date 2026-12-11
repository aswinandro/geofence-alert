package com.geofencealert.database.entity;

import java.time.Instant;
import java.util.List;

/**
 * A row of table {@code asset_position}: the current position of one asset.
 * Position fields are null only for a row just created inside the ingest transaction
 * (never visible to other transactions).
 */
public record AssetPositionEntity(
        String assetId,
        String reportId,
        Instant observedAt,
        Double lat,
        Double lon,
        String kind,
        Double speedKn,
        Double headingDeg,
        String source,
        List<String> zoneIds,
        Long version) {

    public boolean hasPosition() {
        return reportId != null;
    }
}
