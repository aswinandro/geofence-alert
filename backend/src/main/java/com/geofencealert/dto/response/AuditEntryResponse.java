package com.geofencealert.dto.response;

import java.time.Instant;

import com.geofencealert.database.entity.AlertAuditEntity;
import com.geofencealert.domain.AlertStatus;
import com.geofencealert.domain.AuditAction;

/** AuditEntry in openapi.yaml. actor is a username, or "system" for OPENED. */
public record AuditEntryResponse(Instant at, String actor, AuditAction action, AlertStatus fromStatus,
        AlertStatus toStatus) {

    public static AuditEntryResponse from(AlertAuditEntity e) {
        return new AuditEntryResponse(e.at(), e.actor(), e.action(), e.fromStatus(), e.toStatus());
    }
}
