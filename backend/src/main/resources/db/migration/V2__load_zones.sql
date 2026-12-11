-- Loads the twelve zones from zones.geojson (data/zones.geojson) verbatim, then repairs them.
--
-- Repairs (see README, Data findings):
--  1. Antimeridian: a ring whose longitudes jump across 180 (Z-08 Hotel Line, 179.3 -> -179.4)
--     would otherwise be read as a band 358.7 degrees wide, putting every asset at that latitude
--     "inside". It is detected by a longitude span over 180 degrees, shifted to 0..360,
--     and cut at 180 into a MultiPolygon (RFC 7946, section 3.1.9).
--  2. Winding: exterior rings are forced counter-clockwise (RFC 7946, section 3.1.6), e.g. Z-02.
--  3. Every zone is stored as a valid MultiPolygon so holes (Z-03) and several parts (Z-06)
--     are handled by one containment test.
-- A zone wider than 180 degrees of longitude is not supported; none exists.

CREATE FUNCTION pg_temp.repair_zone(raw text) RETURNS geometry AS $$
    SELECT ST_Multi(ST_ForcePolygonCCW(ST_MakeValid(
        CASE
            WHEN ST_XMax(g) - ST_XMin(g) > 180
                THEN ST_WrapX(ST_ShiftLongitude(g), 180, -360)
            ELSE g
        END)))
    FROM (SELECT ST_SetSRID(ST_GeomFromGeoJSON(raw), 4326) AS g) AS src
$$ LANGUAGE sql IMMUTABLE;

INSERT INTO zone (zone_id, name, zone_class, raw_geometry, geom)
SELECT z.zone_id, z.name, z.zone_class, z.raw::jsonb, pg_temp.repair_zone(z.raw)
FROM (VALUES
    ('Z-01', 'Alpha Range', 'RESTRICTED',
     '{"type":"Polygon","coordinates":[[[168.0,38.0],[168.8,38.0],[168.8,38.6],[168.0,38.6],[168.0,38.0]]]}'),
    ('Z-02', 'Bravo Corridor', 'RESTRICTED',
     '{"type":"Polygon","coordinates":[[[170.5,35.1],[170.7,35.7],[171.2,35.8],[171.6,35.5],[171.5,35.0],[170.9,34.95],[170.5,35.1]]]}'),
    ('Z-03', 'Charlie Basin', 'RESTRICTED',
     '{"type":"Polygon","coordinates":[[[172.5,39.0],[173.9,39.0],[173.9,40.1],[172.5,40.1],[172.5,39.0]],[[173.0,39.4],[173.0,39.8],[173.4,39.8],[173.4,39.4],[173.0,39.4]]]}'),
    ('Z-04', 'Delta Field', 'RESTRICTED',
     '{"type":"Polygon","coordinates":[[[174.0,32.0],[175.0,32.0],[175.0,32.8],[174.0,32.8],[174.0,32.0]]]}'),
    ('Z-05', 'Echo Field', 'RESTRICTED',
     '{"type":"Polygon","coordinates":[[[174.6,32.4],[175.6,32.4],[175.6,33.2],[174.6,33.2],[174.6,32.4]]]}'),
    ('Z-06', 'Foxtrot Islands', 'RESTRICTED',
     '{"type":"MultiPolygon","coordinates":[[[[167.0,33.0],[167.5,33.0],[167.5,33.5],[167.0,33.5],[167.0,33.0]]],[[[167.9,33.2],[168.4,33.2],[168.4,33.8],[167.9,33.8],[167.9,33.2]]]]}'),
    ('Z-07', 'Golf Sector', 'RESTRICTED',
     '{"type":"Polygon","coordinates":[[[176.0,36.0],[177.2,36.0],[177.2,36.4],[176.6,36.4],[176.6,37.0],[176.0,37.0],[176.0,36.0]]]}'),
    ('Z-08', 'Hotel Line', 'RESTRICTED',
     '{"type":"Polygon","coordinates":[[[179.3,34.0],[-179.4,34.0],[-179.4,35.0],[179.3,35.0],[179.3,34.0]]]}'),
    ('Z-09', 'India Advisory', 'ADVISORY',
     '{"type":"Polygon","coordinates":[[[169.5,40.5],[170.3,40.5],[170.3,41.2],[169.5,41.2],[169.5,40.5]]]}'),
    ('Z-10', 'Juliet Advisory', 'ADVISORY',
     '{"type":"Polygon","coordinates":[[[171.9,36.2],[172.4,36.2],[172.4,36.9],[171.9,36.9],[171.9,36.2]]]}'),
    ('Z-11', 'Kilo Point', 'RESTRICTED',
     '{"type":"Polygon","coordinates":[[[169.0,31.0],[169.03,31.0],[169.03,31.03],[169.0,31.03],[169.0,31.0]]]}'),
    ('Z-12', 'Lima Bank', 'RESTRICTED',
     '{"type":"Polygon","coordinates":[[[-178.5,37.0],[-177.6,37.0],[-177.6,37.8],[-178.5,37.8],[-178.5,37.0]]]}')
) AS z(zone_id, name, zone_class, raw);
