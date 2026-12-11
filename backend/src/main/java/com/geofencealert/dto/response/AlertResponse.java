package com.geofencealert.dto.response;

import java.time.Instant;

import com.geofencealert.database.entity.AlertEntity;
import com.geofencealert.domain.AlertStatus;

/** Alert in openapi.yaml. alertId is the database id as a string. */
public record AlertResponse(
        String alertId,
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
        String resolutionNote) {

    public static AlertResponse from(AlertEntity e) {
        return new AlertResponse(Long.toString(e.id()), e.assetId(), e.zoneId(), e.status(), e.openedAt(),
                e.triggerReportId(), e.triggerObservedAt(), e.claimedBy(), e.claimedAt(), e.resolvedBy(),
                e.resolvedAt(), e.resolutionNote());
    }
}
