# Runbook

Everything here uses what is inside the environment: `docker compose`, the backends' metrics
port (9090, reachable only from inside the containers), `psql` in the database container and
the JSON logs. Run the commands from the `geofence-alert/` directory. `$M` is shorthand for
`docker compose exec backend-1 wget -qO- http://127.0.0.1:9090/actuator` (use `backend-2` for
the other instance).

**First look, whatever the symptom:**
`docker compose ps` (all `healthy`?), `docker stats --no-stream` (CPU or memory at the limit?),
`docker compose logs --since 10m backend-1 backend-2 | grep '"level":"ERROR"'`.
Every log line carries `requestId`. The load balancer logs it too, so a single id
(`grep <id>`) follows one request through `lb` and the backend that served it.

## 1. Ingest is slow

1. **Measure:** `$M/metrics/ingest.lines` twice, 10 s apart. The difference divided by 10 is
   lines/s. `$M/metrics/http.server.requests?tag=uri:/api/v1/reports/batch` gives batch
   count and time. Rejections: `$M/metrics/ingest.rejections`. A sudden rise means bad input
   (inspect it with `GET /api/v1/rejections`), not slowness.
2. **Waiting on the database?** `$M/metrics/hikaricp.connections.pending` above 0 means
   requests queue for a connection. In the database:
   `docker compose exec db psql -U geofence -c "select pid, application_name, state, wait_event_type, wait_event, now()-xact_start as xact_age, left(query,80) from pg_stat_activity where datname='geofence' and state <> 'idle' order by xact_start"`.
   `application_name` names the instance and version (`geofence-alert-backend/1.1.0 backend-2`).
   Lock waits over 1 s and statements over 1 s are written to `docker compose logs db`.
3. **Retried batches?** The sender re-sends batches that time out. Load balancer lines for
   `/api/v1/reports/batch` with `durationSec` near 60 or status 502/504 show it. Re-sent
   batches are harmless (exactly-once) but cost time.
4. **Disk or CPU bound?** `docker stats`: the `db` container near its CPU share means the
   2 cores are saturated. Throughput then scales with batch size (up to 1,000 lines), not with
   more connections.

## 2. The console stops updating

The console shows a red **"Live updates interrupted at …"** banner when its stream is
down. Without the banner the stream is connected, and an unchanging picture means no changes
are being committed.

1. **Banner shown, retrying:** is the API reachable? `docker compose ps lb backend-1 backend-2`.
   The load balancer logs `/api/v1/live/stream` connections. One healthy backend is enough:
   the console reconnects through the load balancer and reloads the current picture.
2. **Connected but frozen:** live updates are released up to the oldest transaction still
   open in the database. A transaction left open (for example a manual `psql` session in
   `BEGIN`) holds them back. Nothing is lost; they arrive when it ends. Find it with the
   `pg_stat_activity` query above (oldest `xact_age` first) and end it with
   `docker compose exec db psql -U geofence -c "select pg_terminate_backend(<pid>)"`.
3. **Per instance:** `$M/metrics/live.clients` (connected consoles),
   `$M/metrics/live.poll.errors` (should not grow),
   `$M/metrics/live.clients.disconnected.slow` (consoles dropped for not keeping up; they
   reconnect on their own).

## 3. A claim hangs

A claim is a single `UPDATE … WHERE id = ? AND status = 'OPEN'` plus an audit insert in one
short transaction. It only waits if another transaction holds that alert row.

1. **Who blocks whom:**
   `docker compose exec db psql -U geofence -c "select pid, pg_blocking_pids(pid) as blocked_by, now()-query_start as waiting, left(query,80) from pg_stat_activity where cardinality(pg_blocking_pids(pid)) > 0"`.
   Then look up the blocking pid in `pg_stat_activity`. If it is an abandoned session, end
   it with `pg_terminate_backend`.
2. **Pool exhausted:** `$M/metrics/hikaricp.connections.pending` > 0 and
   `hikaricp.connections.active` at 10 means every connection is busy (see section 1).
3. **Follow the request:** the console sends an `X-Request-Id` with every command. Find it in
   the load balancer log, see which backend served it (`upstream`), and read that backend's
   lines for the id. If it never reached a backend, the load balancer line shows the 502/504.
4. **Lost races are not hangs:** a second operator gets an immediate 409
   ("op07 claimed this alert first"). The audit trail (`History` in the console) shows who
   claimed it and when.
