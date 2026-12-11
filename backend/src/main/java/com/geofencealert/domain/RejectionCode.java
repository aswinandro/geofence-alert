package com.geofencealert.domain;

/**
 * Why a line was rejected (catalogue in openapi.yaml). When a line breaks several rules,
 * the first in this order is reported, so the answer for a given line is always the same.
 */
public enum RejectionCode {
    MALFORMED_JSON,
    MISSING_FIELD,
    INVALID_COORDINATE,
    INVALID_TIMESTAMP,
    INVALID_FIELD
}
