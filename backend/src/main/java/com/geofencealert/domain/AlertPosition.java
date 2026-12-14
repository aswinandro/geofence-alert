package com.geofencealert.domain;

/** Where a page of alerts ended: the last alert's openedAt (microseconds since 1970) and id. */
public record AlertPosition(long openedAtMicros, long id) {
}
