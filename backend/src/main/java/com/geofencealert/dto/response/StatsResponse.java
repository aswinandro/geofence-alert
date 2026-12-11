package com.geofencealert.dto.response;

/** Response of GET /api/v1/stats (Stats in openapi.yaml). */
public record StatsResponse(long received, long accepted, long duplicates, long rejected, long assets,
        AlertCounts alerts) {

    public record AlertCounts(long open, long claimed, long resolved) {
    }
}
