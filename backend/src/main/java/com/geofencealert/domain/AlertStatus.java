package com.geofencealert.domain;

/** OPEN -> CLAIMED (claim) -> OPEN (release) or RESOLVED (resolve). RESOLVED is final. */
public enum AlertStatus {
    OPEN,
    CLAIMED,
    RESOLVED
}
