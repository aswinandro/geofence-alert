package com.geofencealert.database.entity;

import java.time.Instant;

import com.geofencealert.domain.SourceType;

/** A row of table {@code report}: one stored (accepted) report, part of an asset's track. */
public record ReportEntity(
        long id,
        String reportId,
        String assetId,
        Instant observedAt,
        double lat,
        double lon,
        String kind,
        Double speedKn,
        Double headingDeg,
        String source,
        SourceType sourceType,
        Instant receivedAt) {
}
