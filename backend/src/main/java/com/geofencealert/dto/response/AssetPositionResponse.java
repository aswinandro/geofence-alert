package com.geofencealert.dto.response;

import java.time.Instant;

import com.geofencealert.database.entity.AssetPositionEntity;

/** AssetPosition in openapi.yaml: the current position of one asset. */
public record AssetPositionResponse(
        String assetId,
        String kind,
        String reportId,
        Instant observedAt,
        double lat,
        double lon,
        Double speedKn,
        Double headingDeg,
        String source) {

    public static AssetPositionResponse from(AssetPositionEntity e) {
        return new AssetPositionResponse(e.assetId(), e.kind(), e.reportId(), e.observedAt(), e.lat(), e.lon(),
                e.speedKn(), e.headingDeg(), e.source());
    }
}
