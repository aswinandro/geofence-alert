-- CR-1 rollback of the schema: removes everything step 1 added, from any step.
-- Not needed to run 1.0.0 again (1.0.0 works with the expanded schema at every step); use it
-- to return the database to exactly the 1.0.0 shape. psql script.
--   docker compose exec -T db psql -U geofence -d geofence < sql/cr1-rollback.sql
-- Precondition: no 1.1.0 instance is running (1.1.0 writes the column). The script refuses
-- to run while one is connected. Nothing is lost: source_type is derived from source.
\set ON_ERROR_STOP on

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_stat_activity
               WHERE datname = current_database() AND application_name LIKE 'geofence-alert-backend/1.1.%') THEN
        RAISE EXCEPTION 'CR-1 rollback: a 1.1.0 backend is still connected; run 1.0.0 on every instance first';
    END IF;
END
$$;

-- Stops a running backfill first (it would fail once the column is gone).
SELECT pg_cancel_backend(pid) FROM pg_stat_activity
WHERE datname = current_database() AND pid <> pg_backend_pid()
  AND query ILIKE '%backfill_report_source_type%';

-- Dropping the column is a catalog change (no rewrite; the space is reused over time). It
-- needs an ACCESS EXCLUSIVE lock for milliseconds: 100 ms wait limit, retried.
DO $$
DECLARE
    attempt integer := 0;
BEGIN
    PERFORM set_config('lock_timeout', '100ms', true);
    LOOP
        BEGIN
            DROP TRIGGER IF EXISTS report_fill_source_type ON report;
            ALTER TABLE report DROP COLUMN IF EXISTS source_type;
            EXIT;
        EXCEPTION WHEN lock_not_available THEN
            attempt := attempt + 1;
            IF attempt >= 150 THEN
                RAISE;
            END IF;
            PERFORM pg_sleep(0.1 + random() * 0.3);
        END;
    END LOOP;
END
$$;

DROP PROCEDURE IF EXISTS backfill_report_source_type(integer, interval);
DROP TABLE IF EXISTS source_type_backfill;
DROP FUNCTION IF EXISTS report_fill_source_type();
DROP FUNCTION IF EXISTS source_type_of(text);
-- Lets a later upgrade apply step 1 again.
DELETE FROM flyway_schema_history WHERE version = '6';

SELECT count(*) = 0 AS rolled_back FROM pg_attribute
WHERE attrelid = 'report'::regclass AND attname = 'source_type' AND NOT attisdropped;
