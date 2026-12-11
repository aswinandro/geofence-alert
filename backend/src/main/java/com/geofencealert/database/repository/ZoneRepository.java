package com.geofencealert.database.repository;

import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.geofencealert.database.entity.ZoneEntity;
import com.geofencealert.database.support.SqlArrays;
import com.geofencealert.domain.Report;
import com.geofencealert.domain.ZoneClass;

/** Table {@code zone}: static reference data loaded by migration. Containment is computed in PostGIS. */
@Repository
public class ZoneRepository {

    private final JdbcTemplate jdbc;

    public ZoneRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<ZoneEntity> findAll() {
        return jdbc.query("SELECT zone_id, name, zone_class FROM zone ORDER BY zone_id",
                (rs, n) -> new ZoneEntity(rs.getString("zone_id"), rs.getString("name"),
                        ZoneClass.valueOf(rs.getString("zone_class"))));
    }

    /** Each zone with its repaired geometry as GeoJSON text (6 decimals, about 0.1 m), ordered by zoneId. */
    public List<String[]> findAllWithGeoJson() {
        return jdbc.query("SELECT zone_id, ST_AsGeoJSON(geom, 6) FROM zone ORDER BY zone_id",
                (rs, n) -> new String[] { rs.getString(1), rs.getString(2) });
    }

    /**
     * For each report (same order), the ids of the zones of any class covering its position, sorted.
     * ST_Covers: a point on the boundary counts as inside.
     */
    public List<List<String>> findZoneIdsCovering(List<Report> reports) {
        List<List<String>> result = new ArrayList<>();
        for (int i = 0; i < reports.size(); i++) {
            result.add(new ArrayList<>());
        }
        if (reports.isEmpty()) {
            return result;
        }
        jdbc.query(con -> {
            PreparedStatement ps = con.prepareStatement("""
                    SELECT u.i, z.zone_id
                    FROM unnest(?::float8[], ?::float8[]) WITH ORDINALITY AS u(lon, lat, i)
                    JOIN zone z ON ST_Covers(z.geom, ST_SetSRID(ST_MakePoint(u.lon, u.lat), 4326))
                    ORDER BY u.i, z.zone_id
                    """);
            ps.setArray(1, SqlArrays.float8(con, reports, Report::lon));
            ps.setArray(2, SqlArrays.float8(con, reports, Report::lat));
            return ps;
        }, rs -> {
            result.get(rs.getInt(1) - 1).add(rs.getString(2));
        });
        return result;
    }
}
