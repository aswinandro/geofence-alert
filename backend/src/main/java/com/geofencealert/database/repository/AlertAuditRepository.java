package com.geofencealert.database.repository;

import java.time.OffsetDateTime;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.geofencealert.database.entity.AlertAuditEntity;
import com.geofencealert.domain.AlertStatus;
import com.geofencealert.domain.AuditAction;

/**
 * Table {@code alert_audit}: append-only (a database trigger refuses UPDATE, DELETE and TRUNCATE).
 * Entries are written in the caller's transaction, together with the change they record (R5).
 */
@Repository
public class AlertAuditRepository {

    private final JdbcTemplate jdbc;

    public AlertAuditRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The time is the clock after the caller locked the alert, so the entries of one alert are in
     * time order as well as id order.
     */
    public void append(long alertId, String actor, AuditAction action, AlertStatus from, AlertStatus to) {
        jdbc.update("""
                INSERT INTO alert_audit (alert_id, at, actor, action, from_status, to_status)
                VALUES (?, clock_timestamp(), ?, ?, ?, ?)
                """,
                alertId, actor, action.name(), from == null ? null : from.name(), to.name());
    }

    /** The audit trail of one alert, oldest first, at most {@code limit} entries. */
    public List<AlertAuditEntity> findByAlertId(long alertId, int limit) {
        return jdbc.query("""
                SELECT id, alert_id, at, actor, action, from_status, to_status
                FROM alert_audit WHERE alert_id = ? ORDER BY id LIMIT ?
                """, (rs, n) -> new AlertAuditEntity(
                rs.getLong("id"),
                rs.getLong("alert_id"),
                rs.getObject("at", OffsetDateTime.class).toInstant(),
                rs.getString("actor"),
                AuditAction.valueOf(rs.getString("action")),
                rs.getString("from_status") == null ? null : AlertStatus.valueOf(rs.getString("from_status")),
                AlertStatus.valueOf(rs.getString("to_status"))), alertId, limit);
    }
}
