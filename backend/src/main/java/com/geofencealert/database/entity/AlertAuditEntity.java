package com.geofencealert.database.entity;

import java.time.Instant;

import com.geofencealert.domain.AlertStatus;
import com.geofencealert.domain.AuditAction;

/** A row of table {@code alert_audit} (append-only). */
public record AlertAuditEntity(
        long id,
        long alertId,
        Instant at,
        String actor,
        AuditAction action,
        AlertStatus fromStatus,
        AlertStatus toStatus) {
}
