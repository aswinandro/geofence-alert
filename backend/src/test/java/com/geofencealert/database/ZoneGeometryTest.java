package com.geofencealert.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import com.geofencealert.support.PostgisTestBase;

/**
 * Proves that the zone repairs in V2__load_zones.sql give correct containment
 * for the problems found in the supplied zone file.
 */
class ZoneGeometryTest extends PostgisTestBase {

    @Autowired
    JdbcTemplate jdbc;

    /** Zones whose repaired geometry covers the point, ordered by zone id. */
    private List<String> zonesCovering(double lon, double lat) {
        return jdbc.queryForList(
                "SELECT zone_id FROM zone WHERE ST_Covers(geom, ST_SetSRID(ST_MakePoint(?, ?), 4326)) ORDER BY zone_id",
                String.class, lon, lat);
    }

    @Test
    void allTwelveZonesAreLoadedAndValid() {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM zone", Integer.class)).isEqualTo(12);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM zone WHERE zone_class = 'ADVISORY'", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT bool_and(ST_IsValid(geom)) FROM zone", Boolean.class)).isTrue();
    }

    @Test
    void exteriorRingsAreCounterClockwise() {
        // Z-02 arrives clockwise.
        assertThat(jdbc.queryForObject("SELECT bool_and(ST_IsPolygonCCW(geom)) FROM zone", Boolean.class)).isTrue();
    }

    @Test
    void antimeridianZoneIsSplitAndCoversOnlyItsNarrowBand() {
        assertThat(zonesCovering(179.5, 34.5)).containsExactly("Z-08");
        assertThat(zonesCovering(-179.5, 34.5)).containsExactly("Z-08");
        // Read naively, Z-08 would be a 358.7 degree wide band containing these.
        assertThat(zonesCovering(0.0, 34.5)).isEmpty();
        assertThat(zonesCovering(170.0, 34.5)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT ST_NumGeometries(geom) FROM zone WHERE zone_id = 'Z-08'", Integer.class))
                .isEqualTo(2);
    }

    @Test
    void pointInHoleIsNotInside() {
        assertThat(zonesCovering(173.2, 39.6)).isEmpty();          // in the hole of Z-03
        assertThat(zonesCovering(172.7, 39.2)).containsExactly("Z-03");
    }

    @Test
    void bothPartsOfMultiPolygonAreInsideButTheGapIsNot() {
        assertThat(zonesCovering(167.2, 33.2)).containsExactly("Z-06");
        assertThat(zonesCovering(168.1, 33.5)).containsExactly("Z-06");
        assertThat(zonesCovering(167.7, 33.3)).isEmpty();
    }

    @Test
    void overlappingZonesBothCoverAPointInTheOverlap() {
        assertThat(zonesCovering(174.8, 32.6)).containsExactly("Z-04", "Z-05");
    }

    @Test
    void pointOnBoundaryIsInside() {
        assertThat(zonesCovering(168.0, 38.3)).containsExactly("Z-01");   // western edge
        assertThat(zonesCovering(168.0, 38.0)).containsExactly("Z-01");   // corner
    }

    @Test
    void zoneEntirelyInNegativeLongitudesIsUnchanged() {
        assertThat(zonesCovering(-178.0, 37.4)).containsExactly("Z-12");
        assertThat(zonesCovering(178.0, 37.4)).isEmpty();
    }
}
