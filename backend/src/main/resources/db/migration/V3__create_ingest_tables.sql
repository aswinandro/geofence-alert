-- Ingest: stored reports (the track), current position per asset, rejected lines, counters.

-- Every accepted report. The surrogate id gives cheap range walks for future backfills (CR-1)
-- and an insertion order; report_id is the identity of a report (R1).
CREATE TABLE report (
    id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    report_id    varchar(64)      NOT NULL,
    asset_id     varchar(32)      NOT NULL,
    observed_at  timestamptz      NOT NULL,
    lat          double precision NOT NULL CHECK (lat BETWEEN -90 AND 90),
    lon          double precision NOT NULL CHECK (lon BETWEEN -180 AND 180),
    kind         varchar(64),
    speed_kn     double precision,
    heading_deg  double precision,
    source       varchar(64),
    received_at  timestamptz      NOT NULL DEFAULT now(),
    -- R1: a report is stored at most once, whatever the instance or connection.
    CONSTRAINT report_report_id_key UNIQUE (report_id)
);

-- Track of one asset, oldest observedAt first.
CREATE INDEX report_asset_observed_idx ON report (asset_id, observed_at, report_id);

-- Source of the live-update stream: every change of a position or an alert takes the next value.
CREATE SEQUENCE live_version;

-- Current position of each asset (R2): the accepted report with the newest observedAt.
-- A row with no position exists only inside the ingest transaction that creates the asset
-- (it is locked and filled before commit), so readers never see one.
CREATE TABLE asset_position (
    asset_id     varchar(32)      PRIMARY KEY,
    report_id    varchar(64),
    observed_at  timestamptz,
    lat          double precision,
    lon          double precision,
    kind         varchar(64),
    speed_kn     double precision,
    heading_deg  double precision,
    source       varchar(64),
    geom         geometry(Point, 4326),
    -- Zones (any class) that cover the current position, sorted. Basis for entry detection.
    zone_ids     text[]           NOT NULL DEFAULT '{}',
    version      bigint,
    updated_at   timestamptz,
    CONSTRAINT asset_position_complete CHECK (
        (report_id IS NULL AND observed_at IS NULL AND geom IS NULL)
        OR (report_id IS NOT NULL AND observed_at IS NOT NULL AND lat IS NOT NULL
            AND lon IS NOT NULL AND geom IS NOT NULL AND version IS NOT NULL))
);

CREATE INDEX asset_position_geom_gist ON asset_position USING gist (geom);
CREATE INDEX asset_position_version_idx ON asset_position (version);

-- R6: every rejected line can be inspected later: what it was, why, and when.
CREATE TABLE rejected_line (
    id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    received_at  timestamptz NOT NULL DEFAULT now(),
    request_id   varchar(64),
    line_no      integer     NOT NULL,
    code         varchar(32) NOT NULL,
    detail       text        NOT NULL,
    -- The line as delivered, cut at 4096 characters; raw_length is the original length.
    raw          text        NOT NULL,
    raw_length   integer     NOT NULL
);

-- Running totals for GET /stats. Sixteen slots: each batch adds to one random slot, so
-- parallel batches on both instances rarely wait for the same counter row.
CREATE TABLE ingest_counter (
    slot        smallint PRIMARY KEY,
    received    bigint NOT NULL DEFAULT 0,
    accepted    bigint NOT NULL DEFAULT 0,
    duplicates  bigint NOT NULL DEFAULT 0,
    rejected    bigint NOT NULL DEFAULT 0
);

INSERT INTO ingest_counter (slot) SELECT generate_series(0, 15);
