package com.geofencealert.domain;

/**
 * CR-1: the kind of sensor behind a report, derived from its source: prefix SAT, GND or MOB
 * (case-sensitive); anything else, or no source, is UNKNOWN. The database applies the same rule
 * (function source_type_of, migration V6) to rows written by 1.0.0 and to old rows.
 */
public enum SourceType {
    SATELLITE, GROUND, MOBILE, UNKNOWN;

    public static SourceType of(String source) {
        if (source == null) {
            return UNKNOWN;
        }
        if (source.startsWith("SAT")) {
            return SATELLITE;
        }
        if (source.startsWith("GND")) {
            return GROUND;
        }
        if (source.startsWith("MOB")) {
            return MOBILE;
        }
        return UNKNOWN;
    }

    /** The value of a ?sourceType= filter, or null if it names no source type. */
    public static SourceType parse(String value) {
        for (SourceType type : values()) {
            if (type.name().equals(value)) {
                return type;
            }
        }
        return null;
    }
}
