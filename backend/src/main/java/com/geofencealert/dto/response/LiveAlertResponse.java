package com.geofencealert.dto.response;

import java.time.Instant;

import com.geofencealert.database.entity.AlertEntity;
import com.geofencealert.domain.AlertStatus;

/** An alert on the live stream and in the live snapshot: Alert from openapi.yaml plus its change version. */
public record LiveAlertResponse(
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
        String resolutionNote,
        long version) {

    public static LiveAlertResponse from(AlertEntity e) {
        return new LiveAlertResponse(Long.toString(e.id()), e.assetId(), e.zoneId(), e.status(), e.openedAt(),
                e.triggerReportId(), e.triggerObservedAt(), e.claimedBy(), e.claimedAt(), e.resolvedBy(),
                e.resolvedAt(), e.resolutionNote(), e.version());
    }
}
