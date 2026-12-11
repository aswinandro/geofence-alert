package com.geofencealert.domain;

/** One audit entry per change of an alert's state (R5). */
public enum AuditAction {
    OPENED,
    CLAIMED,
    RELEASED,
    RESOLVED
}
