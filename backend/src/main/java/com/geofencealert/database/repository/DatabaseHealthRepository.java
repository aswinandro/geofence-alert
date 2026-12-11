package com.geofencealert.database.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** A trivial round trip that proves the database can be reached. */
@Repository
public class DatabaseHealthRepository {

    private final JdbcTemplate jdbc;

    public DatabaseHealthRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean ping() {
        Integer one = jdbc.queryForObject("SELECT 1", Integer.class);
        return one != null && one == 1;
    }
}
