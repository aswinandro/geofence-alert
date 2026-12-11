package com.geofencealert.database.support;

import java.sql.Array;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.function.Function;

/**
 * Builds PostgreSQL arrays for set-based statements: a whole batch goes to the database as one
 * array per column and is expanded with unnest(), one round trip instead of one per line.
 */
public final class SqlArrays {

    private SqlArrays() {
    }

    public static <T> Array text(Connection con, List<T> rows, Function<T, String> column) throws SQLException {
        return con.createArrayOf("text", rows.stream().map(column).toArray(String[]::new));
    }

    public static <T> Array float8(Connection con, List<T> rows, Function<T, Double> column) throws SQLException {
        return con.createArrayOf("float8", rows.stream().map(column).toArray(Double[]::new));
    }

    public static <T> Array int4(Connection con, List<T> rows, Function<T, Integer> column) throws SQLException {
        return con.createArrayOf("int4", rows.stream().map(column).toArray(Integer[]::new));
    }

    /** Instants travel as ISO-8601 text and are cast with ::timestamptz[] in SQL (no zone ambiguity). */
    public static <T> Array instants(Connection con, List<T> rows, Function<T, Instant> column) throws SQLException {
        return con.createArrayOf("text", rows.stream().map(column).map(Instant::toString).toArray(String[]::new));
    }
}
