package com.geofencealert.domain;

import java.time.Instant;

/** A valid position report. */
public record Report(
        String reportId,
        String assetId,
        Instant observedAt,
        double lat,
        double lon,
        String kind,
        Double speedKn,
        Double headingDeg,
        String source) {

    /**
     * Event-time order with a deterministic tie-break: the later observedAt is newer; at an equal
     * observedAt the greater reportId is newer. Every instance applies the same rule, so the
     * current position does not depend on which report arrived first.
     */
    public boolean isNewerThan(Instant otherObservedAt, String otherReportId) {
        if (otherObservedAt == null) {
            return true;
        }
        int byTime = observedAt.compareTo(otherObservedAt);
        return byTime > 0 || (byTime == 0 && reportId.compareTo(otherReportId) > 0);
    }

    public boolean isNewerThan(Report other) {
        return isNewerThan(other.observedAt, other.reportId);
    }
}
