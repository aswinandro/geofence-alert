package com.geofencealert.database.entity;

import com.geofencealert.domain.ZoneClass;

/** A row of table {@code zone} (identity and class; the geometry stays in PostGIS). */
public record ZoneEntity(String zoneId, String name, ZoneClass zoneClass) {

    public boolean isRestricted() {
        return zoneClass == ZoneClass.RESTRICTED;
    }
}
