-- CR-1, step 4 (contract): proves that every report has a source type and makes the column
-- NOT NULL. psql script; safe to run again.
--   docker compose exec -T db psql -U geofence -d geofence < sql/cr1-contract.sql
\set ON_ERROR_STOP on

-- Precondition: the backfill has finished.
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM source_type_backfill WHERE finished_at IS NOT NULL) THEN
        RAISE EXCEPTION 'CR-1: the backfill has not finished; run cr1-backfill.sql first';
    END IF;
END
$$;

-- 4a. Scans report to prove the CHECK on every existing row. SHARE UPDATE EXCLUSIVE lock:
-- inserts, updates and reads continue throughout. Fails (and changes nothing) if any row
-- still lacks a source type.
ALTER TABLE report VALIDATE CONSTRAINT report_source_type_check;

-- 4b. NOT NULL. The validated CHECK already proves it, so PostgreSQL skips the table scan
-- (the DEBUG line below says so): an ACCESS EXCLUSIVE lock for milliseconds, taken with a
-- 100 ms wait limit and retried, so inserts queue for at most that long.
SET client_min_messages = debug1;
DO $$
DECLARE
    attempt integer := 0;
BEGIN
    PERFORM set_config('lock_timeout', '100ms', true);
    LOOP
        BEGIN
            ALTER TABLE report ALTER COLUMN source_type SET NOT NULL;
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
SET client_min_messages = notice;

SELECT a.attnotnull AS source_type_not_null, c.convalidated AS check_validated
FROM pg_attribute a
JOIN pg_constraint c ON c.conrelid = a.attrelid AND c.conname = 'report_source_type_check'
WHERE a.attrelid = 'report'::regclass AND a.attname = 'source_type';
