-- Alerts and their append-only audit trail.

CREATE TABLE alert (
    id                   bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    asset_id             varchar(32)  NOT NULL,
    zone_id              varchar(32)  NOT NULL REFERENCES zone (zone_id),
    status               varchar(16)  NOT NULL CHECK (status IN ('OPEN', 'CLAIMED', 'RESOLVED')),
    opened_at            timestamptz  NOT NULL DEFAULT now(),
    trigger_report_id    varchar(64)  NOT NULL,
    trigger_observed_at  timestamptz  NOT NULL,
    claimed_by           varchar(64),
    claimed_at           timestamptz,
    resolved_by          varchar(64),
    resolved_at          timestamptz,
    resolution_note      varchar(500),
    -- Live-update version: takes the next value of live_version on every change.
    version              bigint       NOT NULL,
    -- The columns must agree with the status, whatever code writes the row.
    CONSTRAINT alert_state_consistent CHECK (
        (status = 'OPEN'     AND claimed_by IS NULL     AND resolved_by IS NULL)
     OR (status = 'CLAIMED'  AND claimed_by IS NOT NULL AND claimed_at IS NOT NULL AND resolved_by IS NULL)
     OR (status = 'RESOLVED' AND resolved_by IS NOT NULL AND resolved_at IS NOT NULL
                             AND resolution_note IS NOT NULL))
);

-- R3: for one asset and one zone, never more than one alert that is OPEN or CLAIMED.
-- Enforced by the database, so it holds across instances and whatever order requests arrive in.
CREATE UNIQUE INDEX alert_one_active_per_asset_zone
    ON alert (asset_id, zone_id) WHERE status IN ('OPEN', 'CLAIMED');

-- List filters with cursor paging (id order).
CREATE INDEX alert_status_id_idx ON alert (status, id);
CREATE INDEX alert_asset_id_idx  ON alert (asset_id, id);
CREATE INDEX alert_zone_id_idx   ON alert (zone_id, id);
CREATE INDEX alert_version_idx   ON alert (version);

-- R5: every change of an alert's state, written in the same transaction as the change.
CREATE TABLE alert_audit (
    id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    alert_id     bigint       NOT NULL REFERENCES alert (id),
    at           timestamptz  NOT NULL DEFAULT now(),
    actor        varchar(64)  NOT NULL,
    action       varchar(16)  NOT NULL CHECK (action IN ('OPENED', 'CLAIMED', 'RELEASED', 'RESOLVED')),
    from_status  varchar(16),
    to_status    varchar(16)  NOT NULL
);

CREATE INDEX alert_audit_alert_idx ON alert_audit (alert_id, id);

-- Append-only: rows can be inserted, never changed or removed, by any code path.
CREATE FUNCTION alert_audit_is_append_only() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'alert_audit is append-only (% refused)', TG_OP;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER alert_audit_no_update_delete
    BEFORE UPDATE OR DELETE ON alert_audit
    FOR EACH ROW EXECUTE FUNCTION alert_audit_is_append_only();

CREATE TRIGGER alert_audit_no_truncate
    BEFORE TRUNCATE ON alert_audit
    FOR EACH STATEMENT EXECUTE FUNCTION alert_audit_is_append_only();
