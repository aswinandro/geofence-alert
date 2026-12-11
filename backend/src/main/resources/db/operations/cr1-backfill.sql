-- CR-1, step 3 (backfill): sets source_type on reports stored before step 1. psql script.
--   docker compose exec -T db psql -U geofence -d geofence < sql/cr1-backfill.sql
-- Optional: -v batch_size=5000 -v pause_ms=50 (defaults). Stop at any time (Ctrl-C, or
-- pg_cancel_backend on its pid); running it again continues where it stopped.
\set ON_ERROR_STOP on
\if :{?batch_size}
\else
  \set batch_size 5000
\endif
\if :{?pause_ms}
\else
  \set pause_ms 50
\endif

SELECT 'starting' AS cr1_backfill, next_id, last_id, rows_set FROM source_type_backfill;

CALL backfill_report_source_type(:batch_size, make_interval(secs => :pause_ms / 1000.0));

SELECT 'finished' AS cr1_backfill, rows_set, started_at, finished_at,
       round(extract(epoch FROM finished_at - started_at)::numeric, 1) AS seconds
FROM source_type_backfill;
