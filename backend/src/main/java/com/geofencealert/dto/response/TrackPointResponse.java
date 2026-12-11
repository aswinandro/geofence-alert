package com.geofencealert.dto.response;

import java.time.Instant;

import com.geofencealert.database.entity.ReportEntity;
import com.geofencealert.domain.SourceType;

/** TrackPoint in openapi.yaml: one stored report of an asset. sourceType since 1.1.0 (CR-1). */
public record TrackPointResponse(String reportId, Instant observedAt, double lat, double lon, String source,
        SourceType sourceType) {

    public static TrackPointResponse from(ReportEntity e) {
        return new TrackPointResponse(e.reportId(), e.observedAt(), e.lat(), e.lon(), e.source(), e.sourceType());
    }
}
