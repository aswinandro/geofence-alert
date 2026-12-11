package com.geofencealert.domain;

import java.util.List;

/** The new current position of an asset: the report that becomes current and the zones covering it. */
public record PositionUpdate(Report report, List<String> zoneIds) {
}
