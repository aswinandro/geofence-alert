package com.geofencealert.dto.response;

import java.time.Instant;

/**
 * One stored rejected line (added endpoint GET /api/v1/rejections). {@code raw} is untrusted
 * input returned as data: clients must display it escaped.
 */
public record RejectedLineResponse(long id, Instant receivedAt, String requestId, int line, String code,
        String detail, String raw, int rawLength) {
}
