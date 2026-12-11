-- CR-1, step 1 of 4 (expand): every stored report gets a source type derived from its source.
-- See docs/CR-1.md. Applied by Flyway when the first 1.1.0 instance starts, while 1.0.0
-- instances keep writing. Step 2 upgrades the other instances; steps 3 (backfill) and
-- 4 (contract) are run by the operator:
-- db/operations/cr1-backfill.sql and cr1-contract.sql.
--
-- Nothing here scans or rewrites report:
--   * the new column is nullable with no default: a catalog change only;
--   * the CHECK is NOT VALID: enforced for every new or updated row at once, existing rows
--     are proven later (VALIDATE CONSTRAINT, step 4) without blocking writes;
--   * the trigger fills source_type for writers that do not know the column (1.0.0), so the
--     CHECK holds for them too, and a rollback to 1.0.0 stays possible after every step.
-- The ALTER needs an ACCESS EXCLUSIVE lock for milliseconds. A waiting ALTER would queue every
-- insert behind it, so it waits at most 100 ms per attempt and retries (sessions wait at most
-- that long, nobody fails).

-- The rule, in one place for the trigger and the backfill. The application applies the same
-- rule (SourceType.of); a test checks that both agree. Prefixes are case-sensitive.
CREATE FUNCTION source_type_of(source text) RETURNS varchar(16)
    LANGUAGE sql IMMUTABLE PARALLEL SAFE
    RETURN CASE
        WHEN starts_with(source, 'SAT') THEN 'SATELLITE'
        WHEN starts_with(source, 'GND') THEN 'GROUND'
        WHEN starts_with(source, 'MOB') THEN 'MOBILE'
        ELSE 'UNKNOWN'
    END;

CREATE FUNCTION report_fill_source_type() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.source_type IS NULL THEN
        NEW.source_type := source_type_of(NEW.source);
    END IF;
    RETURN NEW;
END
$$;

-- Backfill progress (one row). Rows with id <= last_id were written before the trigger existed;
-- every later row already has its source type.
CREATE TABLE source_type_backfill (
    singleton    boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    next_id      bigint      NOT NULL,
    last_id      bigint      NOT NULL,
    rows_set     bigint      NOT NULL DEFAULT 0,
    started_at   timestamptz,
    finished_at  timestamptz,
    updated_at   timestamptz NOT NULL DEFAULT now()
);

-- Step 3: sets source_type on the old rows in id ranges, one short transaction per range,
-- pausing between ranges. Safe to stop at any time (cancel the session) and to run again: it
-- continues where it stopped. Two runs at once take turns on the progress row.
-- Each range locks only its own rows, which no application statement updates: it never blocks
-- ingest or reads; its cost is I/O and WAL, limited by batch_size and pause.
CREATE PROCEDURE backfill_report_source_type(batch_size integer DEFAULT 5000,
                                             pause interval DEFAULT '50 milliseconds')
    LANGUAGE plpgsql AS $$
DECLARE
    lo      bigint;
    hi      bigint;
    n       bigint;
    batches bigint := 0;
BEGIN
    IF batch_size NOT BETWEEN 1 AND 100000 THEN
        RAISE EXCEPTION 'batch_size must be between 1 and 100000';
    END IF;
    LOOP
        SELECT next_id, last_id INTO lo, hi FROM source_type_backfill FOR UPDATE;
        IF lo > hi THEN
            UPDATE source_type_backfill SET finished_at = coalesce(finished_at, now()), updated_at = now();
            COMMIT;
            RAISE NOTICE 'CR-1 backfill complete';
            RETURN;
        END IF;
        UPDATE report SET source_type = source_type_of(source)
         WHERE id >= lo AND id < lo + batch_size AND id <= hi AND source_type IS NULL;
        GET DIAGNOSTICS n = ROW_COUNT;
        UPDATE source_type_backfill
           SET next_id = lo + batch_size, rows_set = rows_set + n,
               started_at = coalesce(started_at, now()), updated_at = now();
        COMMIT;
        batches := batches + 1;
        IF batches % 200 = 0 THEN
            RAISE NOTICE 'CR-1 backfill: next id % of %', lo + batch_size, hi;
        END IF;
        PERFORM pg_sleep_for(pause);
    END LOOP;
END
$$;

DO $$
DECLARE
    attempt integer := 0;
BEGIN
    PERFORM set_config('lock_timeout', '100ms', true);
    LOOP
        BEGIN
            ALTER TABLE report
                ADD COLUMN source_type varchar(16),
                ADD CONSTRAINT report_source_type_check
                    CHECK (source_type IS NOT NULL
                           AND source_type IN ('SATELLITE', 'GROUND', 'MOBILE', 'UNKNOWN')) NOT VALID;
            CREATE TRIGGER report_fill_source_type BEFORE INSERT ON report
                FOR EACH ROW EXECUTE FUNCTION report_fill_source_type();
            -- Under the lock no insert is in flight, so max(id) is exactly the last row
            -- without a source type. Both come from the primary key index.
            INSERT INTO source_type_backfill (next_id, last_id)
                SELECT coalesce(min(id), 1), coalesce(max(id), 0) FROM report;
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

-- A new installation (no reports yet) has nothing to backfill: it reaches the final shape of
-- step 4 here, with the same statements, instantly on an empty table.
DO $$
BEGIN
    IF (SELECT last_id FROM source_type_backfill) = 0 THEN
        ALTER TABLE report VALIDATE CONSTRAINT report_source_type_check;
        ALTER TABLE report ALTER COLUMN source_type SET NOT NULL;
        UPDATE source_type_backfill SET finished_at = now(), updated_at = now();
    END IF;
END
$$;
