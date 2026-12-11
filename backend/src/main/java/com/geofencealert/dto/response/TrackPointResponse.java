package com.geofencealert.dto.response;

import java.time.Instant;

import com.geofencealert.database.entity.ReportEntity;

/** TrackPoint in openapi.yaml: one stored report of an asset. */
public record TrackPointResponse(String reportId, Instant observedAt, double lat, double lon, String source) {

    public static TrackPointResponse from(ReportEntity e) {
        return new TrackPointResponse(e.reportId(), e.observedAt(), e.lat(), e.lon(), e.source());
    }
}
