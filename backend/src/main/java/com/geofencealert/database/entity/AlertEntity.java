package com.geofencealert.database.entity;

import java.time.Instant;

import com.geofencealert.domain.AlertStatus;

/** A row of table {@code alert}. */
public record AlertEntity(
        long id,
        String assetId,
        String zoneId,
        AlertStatus status,
        Instant openedAt,
        String triggerReportId,
        Instant triggerObservedAt,
        String claimedBy,
        Instant claimedAt,
        String resolvedBy,
        Instant resolvedAt,
        String resolutionNote,
        long version) {
}
