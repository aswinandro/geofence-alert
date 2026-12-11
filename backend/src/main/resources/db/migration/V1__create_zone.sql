-- Zones are static reference data, loaded by migration (V2), never through the API.
CREATE EXTENSION IF NOT EXISTS postgis;

CREATE TABLE zone (
    zone_id       varchar(32)  PRIMARY KEY,
    name          text         NOT NULL,
    zone_class    varchar(16)  NOT NULL CHECK (zone_class IN ('RESTRICTED', 'ADVISORY')),
    -- Geometry exactly as received from upstream, kept for traceability of the repairs below.
    raw_geometry  jsonb        NOT NULL,
    -- Repaired geometry used for every containment test: always a valid MultiPolygon in WGS84,
    -- exterior rings counter-clockwise, split at the 180 degree meridian when the zone crosses it.
    geom          geometry(MultiPolygon, 4326) NOT NULL CHECK (ST_IsValid(geom))
);

CREATE INDEX zone_geom_gist ON zone USING gist (geom);
