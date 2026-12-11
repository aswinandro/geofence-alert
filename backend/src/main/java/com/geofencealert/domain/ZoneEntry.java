package com.geofencealert.domain;

/** An asset's current position moved from outside a restricted zone (or from nowhere) to inside it. */
public record ZoneEntry(String assetId, String zoneId, Report trigger) {
}
