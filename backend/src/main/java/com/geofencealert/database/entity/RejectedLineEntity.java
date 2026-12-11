package com.geofencealert.database.entity;

import java.time.Instant;

/** A row of table {@code rejected_line}: one rejected line, kept for inspection (R6). */
public record RejectedLineEntity(
        long id,
        Instant receivedAt,
        String requestId,
        int lineNo,
        String code,
        String detail,
        String raw,
        int rawLength) {
}
