-- CR-1: where the change stands. Read-only and cheap (catalog and one-row tables): safe to run
-- at any time, also on a 500-million-row table.
--   docker compose exec -T db psql -U geofence -d geofence < sql/cr1-status.sql

-- Migrations applied (6 = CR-1 expand).
SELECT version, description, success, installed_on FROM flyway_schema_history
WHERE version IS NOT NULL ORDER BY installed_rank;

-- Schema: column, CHECK, trigger.
SELECT
    (SELECT attnotnull FROM pg_attribute
      WHERE attrelid = 'report'::regclass AND attname = 'source_type' AND NOT attisdropped) AS source_type_not_null,
    (SELECT convalidated FROM pg_constraint
      WHERE conrelid = 'report'::regclass AND conname = 'report_source_type_check') AS check_validated,
    (SELECT count(*) > 0 FROM pg_trigger
      WHERE tgrelid = 'report'::regclass AND tgname = 'report_fill_source_type') AS trigger_present;

-- Backfill progress (the table exists from step 1 on).
SELECT to_regclass('source_type_backfill') IS NOT NULL AS cr1_expanded \gset
\if :cr1_expanded
SELECT next_id, last_id, rows_set,
       CASE WHEN last_id = 0 THEN 100
            ELSE round(100.0 * least(next_id - 1, last_id) / last_id, 1) END AS percent,
       started_at, finished_at, updated_at
FROM source_type_backfill;
\else
\echo 'CR-1 step 1 has not run: no source_type column yet'
\endif

-- Which backend versions are connected (application_name is set by 1.1.0 and later;
-- 1.0.0 connections show the driver's default name).
SELECT application_name, count(*) AS connections
FROM pg_stat_activity WHERE datname = current_database() AND backend_type = 'client backend'
GROUP BY application_name ORDER BY application_name;
