package com.geofencealert.dto.response;

import java.time.Instant;
import java.util.List;

import com.geofencealert.database.entity.AssetPositionEntity;
import com.geofencealert.domain.SourceType;

/**
 * An asset position on the live stream and in the live snapshot. Beyond AssetPosition it carries
 * the zones covering the position (for the console's non-map "which assets are in which zone"
 * view) and the change version: a client keeps, per asset, the update with the highest version,
 * so snapshot and stream can overlap in any order without going backwards. sourceType (CR-1)
 * is derived from source by the same rule as the stored reports.
 */
public record LiveAssetResponse(
        String assetId,
        String kind,
        String reportId,
        Instant observedAt,
        double lat,
        double lon,
        Double speedKn,
        Double headingDeg,
        String source,
        SourceType sourceType,
        List<String> zoneIds,
        long version) {

    public static LiveAssetResponse from(AssetPositionEntity e) {
        return new LiveAssetResponse(e.assetId(), e.kind(), e.reportId(), e.observedAt(), e.lat(), e.lon(),
                e.speedKn(), e.headingDeg(), e.source(), SourceType.of(e.source()), e.zoneIds(), e.version());
    }
}
