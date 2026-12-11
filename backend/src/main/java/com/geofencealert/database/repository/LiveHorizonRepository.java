package com.geofencealert.database.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Reads the transaction horizon of the current snapshot (see V5__live_change_tracking.sql). */
@Repository
public class LiveHorizonRepository {

    private final JdbcTemplate jdbc;

    public LiveHorizonRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The xmin of the current snapshot, as text: every transaction with a lower id has finished.
     * Inside a REPEATABLE READ transaction this is the transaction's own snapshot, so the rows
     * read afterwards are consistent with it.
     */
    public String snapshotXmin() {
        return jdbc.queryForObject("SELECT pg_snapshot_xmin(pg_current_snapshot())::text", String.class);
    }
}
