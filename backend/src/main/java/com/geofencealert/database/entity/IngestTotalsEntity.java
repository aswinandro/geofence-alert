package com.geofencealert.database.entity;

/** The sum of all rows of table {@code ingest_counter}. */
public record IngestTotalsEntity(long received, long accepted, long duplicates, long rejected) {
}
