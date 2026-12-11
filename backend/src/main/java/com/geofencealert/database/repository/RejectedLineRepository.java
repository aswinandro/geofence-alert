package com.geofencealert.database.repository;

import java.sql.PreparedStatement;
import java.time.OffsetDateTime;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.geofencealert.database.entity.RejectedLineEntity;
import com.geofencealert.database.support.SqlArrays;
import com.geofencealert.domain.ParsedLine;

/** Table {@code rejected_line}: every rejected line, kept for inspection (R6). */
@Repository
public class RejectedLineRepository {

    /** Raw lines are stored up to this many characters; raw_length keeps the original length. */
    public static final int MAX_RAW = 4096;

    private final JdbcTemplate jdbc;

    public RejectedLineRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insertAll(List<ParsedLine.Rejected> rejected, String requestId) {
        if (rejected.isEmpty()) {
            return;
        }
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("""
                    INSERT INTO rejected_line (request_id, line_no, code, detail, raw, raw_length)
                    SELECT ?, u.line_no, u.code, u.detail, u.raw, u.raw_length
                    FROM unnest(?::int4[], ?::text[], ?::text[], ?::text[], ?::int4[])
                         AS u(line_no, code, detail, raw, raw_length)
                    """);
            ps.setString(1, requestId);
            ps.setArray(2, SqlArrays.int4(con, rejected, ParsedLine.Rejected::line));
            ps.setArray(3, SqlArrays.text(con, rejected, r -> r.code().name()));
            ps.setArray(4, SqlArrays.text(con, rejected, ParsedLine.Rejected::detail));
            ps.setArray(5, SqlArrays.text(con, rejected, r -> storableRaw(r.raw())));
            ps.setArray(6, SqlArrays.int4(con, rejected, r -> r.raw().length()));
            return ps;
        });
    }

    /** Up to {@code limit} rows with an id greater than {@code afterId}, oldest first. */
    public List<RejectedLineEntity> findPage(long afterId, int limit) {
        return jdbc.query("""
                SELECT id, received_at, request_id, line_no, code, detail, raw, raw_length
                FROM rejected_line WHERE id > ? ORDER BY id LIMIT ?
                """, (rs, n) -> new RejectedLineEntity(
                rs.getLong("id"),
                rs.getObject("received_at", OffsetDateTime.class).toInstant(),
                rs.getString("request_id"),
                rs.getInt("line_no"),
                rs.getString("code"),
                rs.getString("detail"),
                rs.getString("raw"),
                rs.getInt("raw_length")), afterId, limit);
    }

    /** Cuts the raw line for storage and replaces NUL, which PostgreSQL text cannot hold. */
    static String storableRaw(String raw) {
        String cut = raw.length() > MAX_RAW ? raw.substring(0, MAX_RAW) : raw;
        return cut.replace('\u0000', '�');
    }
}
