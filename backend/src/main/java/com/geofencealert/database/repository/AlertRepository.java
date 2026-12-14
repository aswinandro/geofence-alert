package com.geofencealert.database.repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.geofencealert.database.entity.AlertEntity;
import com.geofencealert.database.support.SqlArrays;
import com.geofencealert.domain.AlertPosition;
import com.geofencealert.domain.AlertStatus;
import com.geofencealert.domain.ZoneEntry;

/** Table {@code alert}. Every state change takes a new live version. Callers own the transaction. */
@Repository
public class AlertRepository {

    private static final String COLUMNS = """
            id, asset_id, zone_id, status, opened_at, trigger_report_id, trigger_observed_at,
            claimed_by, claimed_at, resolved_by, resolved_at, resolution_note, version""";

    private final JdbcTemplate jdbc;

    public AlertRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Opens one alert per entry unless that asset already has an OPEN or CLAIMED alert for that
     * zone (R3, enforced by the partial unique index), and writes the OPENED audit entry of each
     * new alert in the same statement (R5). Returns the number of alerts opened.
     * {@code opened_at} is the clock when the row is written, not the start of the transaction: a
     * batch transaction can run for a while, and the alert list is ordered by this time.
     */
    public int openForEntries(List<ZoneEntry> entries) {
        if (entries.isEmpty()) {
            return 0;
        }
        return jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("""
                    WITH opened AS (
                        INSERT INTO alert (asset_id, zone_id, status, opened_at, trigger_report_id,
                                           trigger_observed_at, version)
                        SELECT u.asset_id, u.zone_id, 'OPEN', clock_timestamp(), u.report_id, u.observed_at,
                               nextval('live_version')
                        FROM unnest(?::text[], ?::text[], ?::text[], ?::timestamptz[])
                             AS u(asset_id, zone_id, report_id, observed_at)
                        ORDER BY u.asset_id COLLATE "C", u.zone_id COLLATE "C"
                        ON CONFLICT (asset_id, zone_id) WHERE status IN ('OPEN', 'CLAIMED') DO NOTHING
                        RETURNING id, opened_at
                    )
                    INSERT INTO alert_audit (alert_id, at, actor, action, from_status, to_status)
                    SELECT id, opened_at, 'system', 'OPENED', NULL, 'OPEN' FROM opened
                    """);
            ps.setArray(1, SqlArrays.text(con, entries, ZoneEntry::assetId));
            ps.setArray(2, SqlArrays.text(con, entries, ZoneEntry::zoneId));
            ps.setArray(3, SqlArrays.text(con, entries, e -> e.trigger().reportId()));
            ps.setArray(4, SqlArrays.instants(con, entries, e -> e.trigger().observedAt()));
            return ps;
        });
    }

    /**
     * R4: OPEN -> CLAIMED only if the alert is still OPEN when the row lock is obtained. When several
     * operators claim at once, PostgreSQL makes the later ones wait for the first, re-checks
     * {@code status = 'OPEN'} on the updated row, and they update nothing. Exactly one succeeds.
     */
    public Optional<AlertEntity> claimIfOpen(long id, String username) {
        return jdbc.query("""
                UPDATE alert SET status = 'CLAIMED', claimed_by = ?, claimed_at = clock_timestamp(), version = nextval('live_version'),
                                 changed_xid = pg_current_xact_id()
                WHERE id = ? AND status = 'OPEN'
                RETURNING %s
                """.formatted(COLUMNS), AlertRepository::map, username, id).stream().findFirst();
    }

    public Optional<AlertEntity> findById(long id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM alert WHERE id = ?", AlertRepository::map, id)
                .stream().findFirst();
    }

    /** Reads and locks the alert until the transaction ends, so the checks that follow cannot race. */
    public Optional<AlertEntity> findByIdForUpdate(long id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM alert WHERE id = ? FOR UPDATE", AlertRepository::map, id)
                .stream().findFirst();
    }

    /** CLAIMED -> OPEN. The caller holds the row lock and has checked the state. */
    public AlertEntity markReleased(long id) {
        return jdbc.queryForObject("""
                UPDATE alert SET status = 'OPEN', claimed_by = NULL, claimed_at = NULL, version = nextval('live_version'),
                                 changed_xid = pg_current_xact_id()
                WHERE id = ? AND status = 'CLAIMED'
                RETURNING %s
                """.formatted(COLUMNS), AlertRepository::map, id);
    }

    /** CLAIMED -> RESOLVED. The caller holds the row lock and has checked the state. */
    public AlertEntity markResolved(long id, String username, String note) {
        return jdbc.queryForObject("""
                UPDATE alert SET status = 'RESOLVED', resolved_by = ?, resolved_at = clock_timestamp(), resolution_note = ?,
                                 version = nextval('live_version'), changed_xid = pg_current_xact_id()
                WHERE id = ? AND status = 'CLAIMED'
                RETURNING %s
                """.formatted(COLUMNS), AlertRepository::map, username, note, id);
    }

    /**
     * Up to {@code limit} alerts after {@code after}, oldest first (by opened_at, then id), optionally
     * filtered. Ids alone are not in opened_at order: two batches can open alerts at the same time.
     */
    public List<AlertEntity> findPage(AlertPosition after, AlertStatus status, String assetId, String zoneId,
            int limit) {
        StringBuilder sql = new StringBuilder("SELECT " + COLUMNS + " FROM alert WHERE true");
        List<Object> args = new ArrayList<>();
        if (after != null) {
            sql.append(" AND (opened_at, id) > (timestamptz 'epoch' + ? * interval '1 microsecond', ?)");
            args.add(after.openedAtMicros());
            args.add(after.id());
        }
        if (status != null) {
            sql.append(" AND status = ?");
            args.add(status.name());
        }
        if (assetId != null) {
            sql.append(" AND asset_id = ?");
            args.add(assetId);
        }
        if (zoneId != null) {
            sql.append(" AND zone_id = ?");
            args.add(zoneId);
        }
        sql.append(" ORDER BY opened_at, id LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), AlertRepository::map, args.toArray());
    }

    /** OPEN and CLAIMED alerts with an id greater than {@code afterId}, oldest first (live snapshot). */
    public List<AlertEntity> findActivePage(long afterId, int limit) {
        return jdbc.query("SELECT " + COLUMNS + """
                 FROM alert WHERE status IN ('OPEN', 'CLAIMED') AND id > ? ORDER BY id LIMIT ?
                """, AlertRepository::map, afterId, limit);
    }

    /** Alerts changed by transactions with ids in [fromXid, toXid); see AssetPositionRepository. */
    public List<AlertEntity> findChangedBetween(String fromXid, String toXid) {
        return jdbc.query("SELECT " + COLUMNS + """
                 FROM alert WHERE changed_xid >= ?::xid8 AND changed_xid < ?::xid8 ORDER BY version
                """, AlertRepository::map, fromXid, toXid);
    }

    public Map<AlertStatus, Long> countByStatus() {
        Map<AlertStatus, Long> counts = new EnumMap<>(AlertStatus.class);
        for (AlertStatus s : AlertStatus.values()) {
            counts.put(s, 0L);
        }
        jdbc.query("SELECT status, count(*) FROM alert GROUP BY status",
                rs -> {
                    counts.put(AlertStatus.valueOf(rs.getString(1)), rs.getLong(2));
                });
        return counts;
    }

    static AlertEntity map(ResultSet rs, int rowNum) throws SQLException {
        return new AlertEntity(
                rs.getLong("id"),
                rs.getString("asset_id"),
                rs.getString("zone_id"),
                AlertStatus.valueOf(rs.getString("status")),
                instant(rs, "opened_at"),
                rs.getString("trigger_report_id"),
                instant(rs, "trigger_observed_at"),
                rs.getString("claimed_by"),
                instant(rs, "claimed_at"),
                rs.getString("resolved_by"),
                instant(rs, "resolved_at"),
                rs.getString("resolution_note"),
                rs.getLong("version"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
