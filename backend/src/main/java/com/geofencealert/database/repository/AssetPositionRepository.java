package com.geofencealert.database.repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.geofencealert.database.entity.AssetPositionEntity;
import com.geofencealert.database.support.SqlArrays;
import com.geofencealert.domain.PositionUpdate;

/** Table {@code asset_position}: the current position of each asset (R2). */
@Repository
public class AssetPositionRepository {

    private final JdbcTemplate jdbc;

    public AssetPositionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * R2 serialisation point. Locks the position row of every given asset in assetId order
     * (creating an empty row for a new asset) and returns it as last committed by any instance.
     * The no-op DO UPDATE takes the row lock and returns the existing row in one statement, so a
     * concurrent creator of the same new asset waits here instead of racing.
     * Must run inside a transaction; the locks are held until it ends.
     */
    public Map<String, AssetPositionEntity> lockForUpdate(List<String> assetIds) {
        Map<String, AssetPositionEntity> locked = new HashMap<>();
        List<String> sorted = assetIds.stream().distinct().sorted().toList();
        jdbc.query(con -> {
            PreparedStatement ps = con.prepareStatement("""
                    INSERT INTO asset_position (asset_id)
                    SELECT a FROM unnest(?::text[]) AS a ORDER BY a COLLATE "C"
                    ON CONFLICT (asset_id) DO UPDATE SET asset_id = EXCLUDED.asset_id
                    RETURNING asset_id, report_id, observed_at, lat, lon, kind, speed_kn, heading_deg, source,
                              zone_ids, version
                    """);
            ps.setArray(1, con.createArrayOf("text", sorted.toArray(String[]::new)));
            return ps;
        }, rs -> {
            AssetPositionEntity entity = map(rs);
            locked.put(entity.assetId(), entity);
        });
        return locked;
    }

    /** Moves the current position of each asset. Each change takes a new live version. */
    public void updateCurrentPositions(List<PositionUpdate> updates) {
        if (updates.isEmpty()) {
            return;
        }
        List<PositionUpdate> sorted = updates.stream()
                .sorted(Comparator.comparing(u -> u.report().assetId())).toList();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("""
                    UPDATE asset_position p
                    SET report_id = u.report_id, observed_at = u.observed_at, lat = u.lat, lon = u.lon,
                        kind = u.kind, speed_kn = u.speed_kn, heading_deg = u.heading_deg, source = u.source,
                        geom = ST_SetSRID(ST_MakePoint(u.lon, u.lat), 4326),
                        zone_ids = string_to_array(u.zones, ','),
                        version = nextval('live_version'),
                        changed_xid = pg_current_xact_id(),
                        updated_at = now()
                    FROM unnest(?::text[], ?::text[], ?::timestamptz[], ?::float8[], ?::float8[],
                                ?::text[], ?::float8[], ?::float8[], ?::text[], ?::text[])
                         AS u(asset_id, report_id, observed_at, lat, lon, kind, speed_kn, heading_deg, source, zones)
                    WHERE p.asset_id = u.asset_id
                    """);
            ps.setArray(1, SqlArrays.text(con, sorted, u -> u.report().assetId()));
            ps.setArray(2, SqlArrays.text(con, sorted, u -> u.report().reportId()));
            ps.setArray(3, SqlArrays.instants(con, sorted, u -> u.report().observedAt()));
            ps.setArray(4, SqlArrays.float8(con, sorted, u -> u.report().lat()));
            ps.setArray(5, SqlArrays.float8(con, sorted, u -> u.report().lon()));
            ps.setArray(6, SqlArrays.text(con, sorted, u -> u.report().kind()));
            ps.setArray(7, SqlArrays.float8(con, sorted, u -> u.report().speedKn()));
            ps.setArray(8, SqlArrays.float8(con, sorted, u -> u.report().headingDeg()));
            ps.setArray(9, SqlArrays.text(con, sorted, u -> u.report().source()));
            ps.setArray(10, SqlArrays.text(con, sorted, u -> String.join(",", u.zoneIds())));
            return ps;
        });
    }

    private static final String COLUMNS = """
            asset_id, report_id, observed_at, lat, lon, kind, speed_kn, heading_deg, source, zone_ids, version""";

    /**
     * Current positions inside one or two envelopes (two when the box crosses the 180 degree
     * meridian), ordered by assetId, at most {@code limit} rows. {@code &&} uses the GiST index and
     * includes points on the edge of the box.
     *
     * @param boxes each {minLon, minLat, maxLon, maxLat}
     */
    public List<AssetPositionEntity> findInBoxes(List<double[]> boxes, int limit) {
        StringBuilder sql = new StringBuilder("SELECT " + COLUMNS
                + " FROM asset_position WHERE report_id IS NOT NULL AND (");
        List<Object> args = new ArrayList<>();
        for (int i = 0; i < boxes.size(); i++) {
            sql.append(i == 0 ? "" : " OR ").append("geom && ST_MakeEnvelope(?, ?, ?, ?, 4326)");
            for (double v : boxes.get(i)) {
                args.add(v);
            }
        }
        sql.append(") ORDER BY asset_id COLLATE \"C\" LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), (rs, n) -> map(rs), args.toArray());
    }

    public Optional<AssetPositionEntity> findById(String assetId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM asset_position WHERE asset_id = ? AND report_id IS NOT NULL",
                (rs, n) -> map(rs), assetId).stream().findFirst();
    }

    /** All positioned assets in assetId order, after {@code afterAssetId} (exclusive), for the live snapshot. */
    public List<AssetPositionEntity> findPageAfter(String afterAssetId, int limit) {
        return jdbc.query("SELECT " + COLUMNS + """
                 FROM asset_position
                WHERE report_id IS NOT NULL AND asset_id COLLATE "C" > ?
                ORDER BY asset_id COLLATE "C" LIMIT ?
                """, (rs, n) -> map(rs), afterAssetId, limit);
    }

    /**
     * Positions changed by transactions with ids in [fromXid, toXid). The caller passes the xmin of
     * its own snapshot as {@code toXid}, so every such transaction has finished.
     */
    public List<AssetPositionEntity> findChangedBetween(String fromXid, String toXid) {
        return jdbc.query("SELECT " + COLUMNS + """
                 FROM asset_position
                WHERE changed_xid >= ?::xid8 AND changed_xid < ?::xid8 AND report_id IS NOT NULL
                ORDER BY version
                """, (rs, n) -> map(rs), fromXid, toXid);
    }

    /** Number of assets with at least one stored report. */
    public long countWithPosition() {
        Long count = jdbc.queryForObject("SELECT count(*) FROM asset_position WHERE report_id IS NOT NULL", Long.class);
        return count == null ? 0 : count;
    }

    static AssetPositionEntity map(ResultSet rs) throws SQLException {
        OffsetDateTime observed = rs.getObject("observed_at", OffsetDateTime.class);
        String[] zones = (String[]) rs.getArray("zone_ids").getArray();
        return new AssetPositionEntity(
                rs.getString("asset_id"),
                rs.getString("report_id"),
                observed == null ? null : observed.toInstant(),
                rs.getObject("lat", Double.class),
                rs.getObject("lon", Double.class),
                rs.getString("kind"),
                rs.getObject("speed_kn", Double.class),
                rs.getObject("heading_deg", Double.class),
                rs.getString("source"),
                Arrays.asList(zones),
                rs.getObject("version", Long.class));
    }
}
