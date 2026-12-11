package com.geofencealert.database.repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.geofencealert.database.entity.ReportEntity;
import com.geofencealert.database.support.SqlArrays;
import com.geofencealert.domain.Report;

/** Table {@code report}: every accepted report (the tracks). */
@Repository
public class ReportRepository {

    private final JdbcTemplate jdbc;

    public ReportRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * R1: stores the reports whose reportId is new and returns those reportIds; any other report
     * is a duplicate and changes nothing. Rows are inserted in reportId order so two transactions
     * sharing reports take their unique-index locks in the same order (no deadlock between them).
     */
    public Set<String> insertNew(List<Report> reports) {
        Set<String> accepted = new HashSet<>();
        if (reports.isEmpty()) {
            return accepted;
        }
        jdbc.query(con -> {
            PreparedStatement ps = con.prepareStatement("""
                    INSERT INTO report (report_id, asset_id, observed_at, lat, lon, kind, speed_kn, heading_deg, source)
                    SELECT u.report_id, u.asset_id, u.observed_at, u.lat, u.lon, u.kind, u.speed_kn, u.heading_deg, u.source
                    FROM unnest(?::text[], ?::text[], ?::timestamptz[], ?::float8[], ?::float8[],
                                ?::text[], ?::float8[], ?::float8[], ?::text[])
                         AS u(report_id, asset_id, observed_at, lat, lon, kind, speed_kn, heading_deg, source)
                    ORDER BY u.report_id COLLATE "C"
                    ON CONFLICT (report_id) DO NOTHING
                    RETURNING report_id
                    """);
            ps.setArray(1, SqlArrays.text(con, reports, Report::reportId));
            ps.setArray(2, SqlArrays.text(con, reports, Report::assetId));
            ps.setArray(3, SqlArrays.instants(con, reports, Report::observedAt));
            ps.setArray(4, SqlArrays.float8(con, reports, Report::lat));
            ps.setArray(5, SqlArrays.float8(con, reports, Report::lon));
            ps.setArray(6, SqlArrays.text(con, reports, Report::kind));
            ps.setArray(7, SqlArrays.float8(con, reports, Report::speedKn));
            ps.setArray(8, SqlArrays.float8(con, reports, Report::headingDeg));
            ps.setArray(9, SqlArrays.text(con, reports, Report::source));
            return ps;
        }, rs -> {
            accepted.add(rs.getString(1));
        });
        return accepted;
    }

    /** Stored reports by reportId (to recognise a duplicate that carries different content). */
    public Map<String, ReportEntity> findByReportIds(List<String> reportIds) {
        Map<String, ReportEntity> stored = new HashMap<>();
        if (reportIds.isEmpty()) {
            return stored;
        }
        jdbc.query(con -> {
            PreparedStatement ps = con.prepareStatement("""
                    SELECT id, report_id, asset_id, observed_at, lat, lon, kind, speed_kn, heading_deg, source, received_at
                    FROM report WHERE report_id = ANY (?::text[])
                    """);
            ps.setArray(1, con.createArrayOf("text", reportIds.toArray(String[]::new)));
            return ps;
        }, rs -> {
            ReportEntity entity = map(rs);
            stored.put(entity.reportId(), entity);
        });
        return stored;
    }

    /**
     * Stored reports of one asset, oldest observedAt first (ties by reportId), optionally within
     * [from, to], at most {@code limit} rows. Served by index report_asset_observed_idx.
     */
    public List<ReportEntity> findTrack(String assetId, Instant from, Instant to, int limit) {
        StringBuilder sql = new StringBuilder("""
                SELECT id, report_id, asset_id, observed_at, lat, lon, kind, speed_kn, heading_deg, source, received_at
                FROM report WHERE asset_id = ?""");
        List<Object> args = new ArrayList<>();
        args.add(assetId);
        if (from != null) {
            sql.append(" AND observed_at >= ?");
            args.add(OffsetDateTime.ofInstant(from, ZoneOffset.UTC));
        }
        if (to != null) {
            sql.append(" AND observed_at <= ?");
            args.add(OffsetDateTime.ofInstant(to, ZoneOffset.UTC));
        }
        sql.append(" ORDER BY observed_at, report_id LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), (rs, n) -> map(rs), args.toArray());
    }

    static ReportEntity map(ResultSet rs) throws SQLException {
        return new ReportEntity(
                rs.getLong("id"),
                rs.getString("report_id"),
                rs.getString("asset_id"),
                rs.getObject("observed_at", OffsetDateTime.class).toInstant(),
                rs.getDouble("lat"),
                rs.getDouble("lon"),
                rs.getString("kind"),
                rs.getObject("speed_kn", Double.class),
                rs.getObject("heading_deg", Double.class),
                rs.getString("source"),
                rs.getObject("received_at", OffsetDateTime.class).toInstant());
    }
}
