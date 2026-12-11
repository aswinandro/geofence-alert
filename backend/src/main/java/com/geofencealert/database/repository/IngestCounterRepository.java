package com.geofencealert.database.repository;

import java.util.concurrent.ThreadLocalRandom;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.geofencealert.database.entity.IngestTotalsEntity;

/**
 * Table {@code ingest_counter}: running totals in 16 slots. Each batch adds to one random slot,
 * so parallel batches on both instances rarely wait for the same row; readers sum the slots.
 */
@Repository
public class IngestCounterRepository {

    static final int SLOTS = 16;

    private final JdbcTemplate jdbc;

    public IngestCounterRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void add(int received, int accepted, int duplicates, int rejected) {
        jdbc.update("""
                UPDATE ingest_counter
                SET received = received + ?, accepted = accepted + ?, duplicates = duplicates + ?, rejected = rejected + ?
                WHERE slot = ?
                """, received, accepted, duplicates, rejected, ThreadLocalRandom.current().nextInt(SLOTS));
    }

    public IngestTotalsEntity totals() {
        return jdbc.queryForObject("""
                SELECT coalesce(sum(received), 0), coalesce(sum(accepted), 0),
                       coalesce(sum(duplicates), 0), coalesce(sum(rejected), 0)
                FROM ingest_counter
                """, (rs, n) -> new IngestTotalsEntity(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4)));
    }
}
