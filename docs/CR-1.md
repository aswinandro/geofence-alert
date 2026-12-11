# CR-1: source type on every stored report (version 1.1.0)

**Change.** Every row of `report` gets `source_type`, derived from `source`: prefix `SAT` → SATELLITE,
`GND` → GROUND, `MOB` → MOBILE, anything else or no source → UNKNOWN (case-sensitive). It is
mandatory for old and new rows. The track endpoint returns `sourceType` on every point and accepts
`?sourceType=`; the console's asset detail shows it; `openapi.yaml` is 1.1.0.

**Constraints.** 500 million rows with constant writes; instances upgraded one at a time, so 1.0.0
and 1.1.0 write together; no downtime, no failed request, no long lock; a way back after every step.

**Approach: expand, backfill, contract.** A nullable column, a CHECK enforced at once for new rows but
not yet proven for old ones, and a trigger that fills the column for writers that do not know it
(1.0.0). Old rows are filled in small batches; the CHECK is then proven without blocking writes,
and NOT NULL follows from it without a scan. Rejected: `ADD COLUMN … GENERATED … STORED` and
`ADD COLUMN … NOT NULL` rewrite or scan the table under an exclusive lock (hours at 500 M rows);
`DEFAULT 'UNKNOWN'` is instant but stores a wrong value until the backfill and hides which rows
are not done.

Files: `db/migration/V6__report_source_type_expand.sql` (Flyway) and the operator scripts
`db/operations/cr1-{status,backfill,contract,rollback}.sql` (in the bundle under `sql/`).
Commands: `INSTALL.md` (c), same steps, same order.

## Steps

| # | What | Lock on `report`, how long | Verify | Roll back |
|---|---|---|---|---|
| 1 | backend-1 on 1.1.0. At start-up Flyway applies V6: rule function `source_type_of`, trigger, progress table, backfill procedure; `ADD COLUMN source_type` (nullable, no default) + `CHECK (… IS NOT NULL AND … IN (…)) NOT VALID`. `last_id` = `max(id)` read under the lock: the last row without a type. | ACCESS EXCLUSIVE, catalog only: **18 ms** measured (independent of table size). Waits at most 100 ms per attempt (`lock_timeout`), retried up to 150 times, so queued inserts wait ≤ 100 ms. | `cr1-status.sql`: migration 6 applied, column nullable, `check_validated = f`, trigger present, backend-1 connected as `geofence-alert-backend/1.1.0`; `docker compose ps` healthy. | Start backend-1 on 1.0.0 (it accepts the newer migration). Schema may stay: 1.0.0 never names the column, the trigger fills it. Optional `cr1-rollback.sql` (step R). |
| 2 | backend-2, then console-1 and console-2, on 1.1.0. | None. | `cr1-status.sql`: both backends 1.1.0; track returns `sourceType`; console shows "Source type". | Same images back to 1.0.0, one at a time. |
| 3 | Backfill: `CALL backfill_report_source_type(5000, '50 ms')`: for ids ≤ `last_id`, `UPDATE … SET source_type = source_type_of(source)` on 5,000-id ranges, one transaction each, commit, pause. | Row locks on ≤ 5,000 rows for one batch (~0.3 s). No application statement updates `report` rows, so nothing waits on them. | Progress row (`next_id`, `rows_set`, `percent` in `cr1-status.sql`); ends with "backfill complete"; `finished_at` set. | Stop: Ctrl-C or `pg_cancel_backend`. Committed batches stay; running it again continues. Values are derived, so a half-done backfill is harmless. |
| 4 | Contract: `VALIDATE CONSTRAINT`, then `ALTER COLUMN source_type SET NOT NULL`. | VALIDATE: SHARE UPDATE EXCLUSIVE for the scan; inserts, updates and reads continue (blocks only DDL and vacuum). SET NOT NULL: ACCESS EXCLUSIVE, **35 ms**, no scan: PostgreSQL reports "existing constraints … sufficient to prove that it does not contain nulls". 100 ms wait cap, retried. | Script prints `source_type_not_null = t`, `check_validated = t`. | Nothing to undo for 1.0.0: it keeps working (trigger). Schema back: step R. |
| R | `cr1-rollback.sql`: drops trigger and column (catalog only), function, procedure, progress table, Flyway row 6. Refuses while a 1.1.0 backend is connected. | ACCESS EXCLUSIVE, milliseconds, 100 ms wait cap, retried. | `rolled_back = t`. Starting 1.1.0 again re-applies step 1. | — |

**Before the final step (4):** the backfill has finished (`finished_at` set; the script refuses
otherwise). Every row with `id > last_id` already has a type (trigger or application) and the
NOT VALID CHECK rejects any new row without one, so VALIDATE can only fail if a row was missed;
it then changes nothing. Step 4 does not need every instance on 1.1.0, and 1.0.0 still runs after
it, because the trigger stays. The trigger, the read-side fallback and the backfill objects are
removed in a later release, once no one will return to 1.0.0.

**Reads during the change.** Until the backfill reaches a row its column is NULL; 1.1.0 reads
`coalesce(source_type, source_type_of(source))`, so every response has a type at every step.
`?sourceType=` is applied to the rows of one asset found by the existing `(asset_id, observed_at)`
index. A dedicated index would cost every insert and tens of GB at 500 M rows for a filter that
narrows an already narrow result; it can be added later with `CREATE INDEX CONCURRENTLY` if
measured filtered-track latency calls for it.

## Backfill at 500 million rows

Measured on 5 million rows (PostgreSQL 16, bundle settings, container limited to 2 CPUs and
2 GB, laptop SSD), default batch 5,000 and pause 50 ms: **357 s, about 14,000 rows/s** (about
16,000 rows/s without the pauses). VALIDATE: 9.5 s.

| At 500 M rows (linear extrapolation) | Estimate |
|---|---|
| Backfill at the default throttle | ≈ 36,000 s, **about 10 hours** |
| VALIDATE CONSTRAINT | ≈ 16 min (longer if the table does not fit in memory) |

The 5 M-row table fit in memory; a 500 M-row one will not, so real time is I/O-bound and should
be re-measured on the first million rows at the site (`rows_set` and `started_at` in
`cr1-status.sql` give the rate) before committing to a window.

**Keeping it from hurting live traffic.** One short transaction per batch (no long-held locks,
no long snapshot holding back vacuum or the live-update horizon); id ranges walk the primary key
(no scans); pause between batches; only one runner at a time (they take turns on the progress
row); stop and resume at any time. Throttle with `-v batch_size=… -v pause_ms=…`: smaller batches
or longer pauses if ingest latency (`http.server.requests`, see RUNBOOK) rises. For a run of
hours, start it detached (`docker compose exec -d db psql … -c "CALL backfill_report_source_type()"`)
and follow `cr1-status.sql`.

**Cost to plan for.** Updating a row writes a new version: on the 5 M test the heap grew from
710 MB to 1,475 MB (indexes 1,185 → 1,322 MB). At 500 M rows, without vacuum keeping up, that is
up to the table size again in disk and WAL. Autovacuum reclaims the old versions for reuse; for a
long backfill, lower `autovacuum_vacuum_scale_factor` on `report` (non-blocking) or run
`VACUUM report` between segments, and check disk and WAL space before starting.

## Evidence

- `Cr1MigrationTest` (Testcontainers, same image): a database at the 1.0.0 schema with 30,000
  reports; three 1.0.0 writers, two 1.1.0 writers and a reader run while steps 1, 3 and 4 run
  (the operator scripts through `psql` in the container), then rollback and re-upgrade.
  **0 failed statements** in about 4,300 write statements (about 86,000 rows) and 1,000 reads,
  longest statement 70 to 210 ms across runs. It also checks: step 4 refused before step 3; the
  NOT NULL proof without a scan; every row's type equals the rule; rollback refused while 1.1.0 is
  connected; a cancelled backfill resumes; a new installation ends in the same schema as an
  upgraded one. Removing the trigger from V6 makes the test fail (1.0.0 inserts rejected).
- Rehearsal of `INSTALL.md` (c) on the bundle: 1.0.0 installed and loaded with the feed, then
  steady traffic (1,000 new reports/s, API reads including `?sourceType=`, console page loads,
  a live stream; no client retries) while the commands ran verbatim: **0 failed requests of
  6,949**. Rollback to 1.0.0 with the schema rollback, then the upgrade again, under the same
  traffic: **0 failed of 9,348**.
