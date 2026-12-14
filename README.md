# geofence-alert

A position-tracking and geofence alerting system. It ingests an at-least-once,
out-of-order position feed, keeps the current position and track of every asset,
raises an alert when an asset enters a restricted zone, and gives operators a live map
console to claim, release and resolve those alerts with a full audit trail.
It is delivered as an offline bundle that runs with no internet connection.

| Part | Technology |
|---|---|
| Backend | Java 21, Spring Boot 3, Maven, JdbcTemplate, Flyway |
| Database | PostgreSQL 16 + PostGIS |
| Frontend | React 18, TypeScript (strict), MapLibre GL (no remote tiles, fonts or glyphs) |
| Runtime | Docker Compose: PostgreSQL, 2 backend instances, 2 console instances, nginx load balancer, linux/amd64 |

> Every number in this file was measured, and the evidence says how. Nothing is an estimate
> presented as a measurement.

---

## Contents

1. [How to run](#1-how-to-run)
2. [Architecture and data flow](#2-architecture-and-data-flow)
3. [Rule table](#3-rule-table)
4. [Key decisions](#4-key-decisions)
5. [Data findings](#5-data-findings)
6. [Evidence](#6-evidence)
7. [Running on MariaDB](#7-running-on-mariadb)
8. [Building and patching inside an air gap](#8-building-and-patching-inside-an-air-gap)
9. [Limitations and incomplete areas](#9-limitations-and-incomplete-areas)
10. [Effort](#10-effort)
11. [AI-assisted development](#11-ai-assisted-development)

Related documents: [INSTALL.md](INSTALL.md) · [docs/CR-1.md](docs/CR-1.md) · [docs/RUNBOOK.md](docs/RUNBOOK.md)

### Repository layout

```
backend/                       Spring Boot API (Maven)
  src/main/java/com/geofencealert/
    config/                    application-wide Spring config; properties/ = typed settings
    controller/                HTTP layer only: maps requests to services, no SQL, no transactions
    dto/request, dto/response  API shapes from openapi.yaml, kept apart from database rows
    domain/                    core model and rules (Report, ParsedLine, codes, roles)
    service/                   business logic and transaction boundaries
    database/
      entity/                  one record per table row
      repository/              all SQL, one repository per table (JdbcTemplate)
      support/                 JDBC helpers (array binding for set-based statements)
    security/                  JWT issue/verify, users file, filter chain
    exception/                 catalogue codes and RFC 9457 problem responses
    filter/                    X-Request-Id and access log
    util/                      paging and cursors
  src/main/resources/db/migration/   Flyway migrations (forward-only, never edited once applied)
  src/test/                    unit tests + integration tests on real PostgreSQL + PostGIS (Testcontainers)
frontend/                      React + TypeScript console (Vite)
  src/api/                     contract types, fetch client (problem+json), SSE parser
  src/live/                    versioned stores, live connection (stream + snapshot), announcer
  src/map/                     MapLibre map, offline style, canvas-drawn asset symbols
  src/alerts/                  alert panel and operator workflow
  src/assets/, src/zones/      asset detail + track; non-map zone membership list
  src/auth/, src/shell/        sign-in and session; layout and connection state
deploy/
  dev/              local development database (compose)
  bundle/           delivery: compose.yaml (db, 2 backends, 2 consoles, lb), config/lb.conf,
                    build-bundle.sh (images + compose + INSTALL.md + sql/ -> one .tar.gz)
data/               supplied reference data: zones.geojson, replay.py
backend/src/main/resources/db/
  migration/        Flyway migrations V1..V6 (V6: CR-1 expand)
  operations/       operator SQL for CR-1: status, backfill, contract, rollback (bundle: sql/)
docs/
  api/openapi.yaml  the API contract (1.1.0)
  CR-1.md           change record for 1.1.0 (source type)
  RUNBOOK.md        diagnosis: slow ingest, console not updating, claim that hangs
  evidence/         measured results: query plans, console check, test report
tools/
  feed_findings.py      independent count of feed problems (section 5)
  viewport_latency.py   viewport query latency through the load balancer
  console-check/        headless Chrome: profile at 5x replay, axe, keyboard, external requests
  test-report.sh        runs every test and writes docs/evidence/test-report.md
```

---

## 1. How to run

### Offline (target machine)
Follow [INSTALL.md](INSTALL.md). It uses only `docker`, `docker compose`, `tar`, `gzip`,
`cat` and `sha256sum`. The API and console are served on port **8080**.

### Online (from a clean checkout)
Requires Java 21, Maven 3.9 and Docker.

```bash
# Tests (start their own PostGIS container)
cd backend && mvn test
tools/test-report.sh                               # all tests -> docs/evidence/test-report.md

# Local database + backend
cp deploy/dev/.env.example deploy/dev/.env        # set POSTGRES_PASSWORD
docker compose -f deploy/dev/compose.yaml up -d
cd backend
DB_PASSWORD=<same password> \
USERS_FILE=/path/outside/repo/users.json \
JWT_SECRET_FILE=/path/outside/repo/jwt.key \
  mvn spring-boot:run                              # users.json: [{"username","role","password"}]; jwt.key: >= 32 random bytes
curl localhost:8080/health

# Console (Node 22+), proxies /api to localhost:8080
cd frontend && npm ci
npm test && npm run lint && npm run build          # unit/component tests, lint, strict type check + bundle
npm run dev                                         # http://localhost:5173

# Offline bundle (images for linux/amd64 + compose + config + INSTALL.md + RUNBOOK.md)
deploy/bundle/build-bundle.sh 1.0.0 1.1.0          # each version built from its git tag
deploy/bundle/build-bundle.sh --worktree 1.0.0 1.1.0   # last version from the working tree (before its tag)
# -> deploy/bundle/out/: geofence-alert-bundle.tar.gz, INSTALL.md, SHA256SUMS (the release files)
```

### Users file
The users file (username, role, password) is a deploy-time secret. It is mounted into the
backend containers at start-up and is never committed or baked into an image.
Passwords are hashed with BCrypt when loaded. See INSTALL.md for the location.

---

## 2. Architecture and data flow

```
                                ┌──► backend-1 ──┐
 replay / feed ──► lb :8080 ────┤                ├──► PostgreSQL + PostGIS
 browser ◄── console + SSE ─────┤                │    (single source of truth)
                                ├──► backend-2 ──┘
                                └──► console-1, console-2 (static files)
```

**Delivery topology** ([deploy/bundle/compose.yaml](deploy/bundle/compose.yaml)): `lb` (stock
nginx, the only published port) routes `/api` and `/health` to the two backends and everything
else to the two console instances. Consoles have their own containers, so upgrading them never
restarts the load balancer, and there are two so that one serves while the other is replaced.
Everything except the published port is on an `internal` Docker network with no route out of
the host. Backends and consoles have fixed addresses there, and the load balancer uses those
addresses, not names. A recreated container comes back at the same address, and no DNS lookup
can leave the host while a name is briefly missing. A refused connection is retried on the
other instance; during a console upgrade a build file missing on one version (404) is fetched
from the other. A batch may also be retried
after it was sent, because R1 makes a repeat harmless. On SIGTERM a backend closes its live
streams first (consoles reconnect to the other instance), then finishes in-flight requests.

**Principle: every rule is enforced in the database.** Two backend instances share one
database, so an in-memory lock or cache in one instance protects nothing in the other.

**Ingest path (one batch):**
1. Each line is parsed and validated on its own, with no database work. Bad lines become rejections.
2. One transaction: rejected lines are stored for inspection; valid reports are bulk-inserted with
   `ON CONFLICT (report_id) DO NOTHING RETURNING`. The returned rows are the accepted reports;
   the rest are duplicates.
3. For accepted reports, per asset, the newest report is compared with the current position under a
   row lock taken in `asset_id` order (no deadlocks between instances). Only a newer report moves it.
4. Zones newly entered (RESTRICTED only) open an alert with an `OPENED` audit entry in the same transaction.

**Live updates (Server-Sent Events, `GET /api/v1/live/stream`):**
1. Every write to `asset_position` or `alert` stamps the row with its transaction id (`changed_xid`)
   and a new `version` from the `live_version` sequence.
2. Each instance polls the database every 250 ms. In one `REPEATABLE READ` read it takes the
   snapshot's `xmin` (every transaction below it has finished) and reads the rows whose
   `changed_xid` lies between the previous horizon and this one. A change therefore reaches the
   browsers once, only after it has committed, whichever instance wrote it.
   Polling "version greater than the last one seen" would lose a change whose transaction took its
   version early but committed late; [ChangeFeedTest](backend/src/test/java/com/geofencealert/service/ChangeFeedTest.java)
   holds such a transaction open and fails when the horizon is replaced by that naive one.
3. Each browser has a bounded queue drained by its own virtual thread. A client that falls behind
   is disconnected rather than slowing the others; it reconnects and reloads the snapshot.
4. On connect or reconnect the console loads `GET /api/v1/live/assets` and `/live/alerts`, then
   applies stream events, keeping the higher `version` for each asset or alert.

**Console (React + TypeScript, strict):**

| Concern | Design |
|---|---|
| Where state lives | Positions and alerts: `VersionedStore`s **outside React**, written only by `LiveConnection`. Views subscribe and re-render at their own pace (alert panel ≤ every 300 ms, zone list ≤ 1 s, map layer ≤ every 250 ms), so 1,500 updates/s never become 1,500 React renders. Zones: loaded once. UI state (selection, forms, tabs): local React state. Session: `sessionStorage`. |
| Rendering thousands of assets | One MapLibre GeoJSON source redrawn at most 4×/s on the GPU. Symbols are canvas-drawn arrows rotated by heading (a dot when heading is unknown); alerting assets differ in colour and outline. |
| Live stream from two instances | `fetch`-based SSE reader (EventSource cannot send the bearer token, and a token in the URL would reach access logs). Order on every (re)connect: open stream → load snapshot → apply held events by version. |
| Connection state | Header pill plus a banner whenever not live: "interrupted at 06:00:05 UTC". A stream with no data for 2 heartbeats (+2 s) is treated as lost; retries back off 1–10 s, and the browser's `online` event retries at once. After any outage the console is correct again without a reload. |
| Lost races | `409 ALERT_ALREADY_CLAIMED` reads "op07 claimed this alert first. Nothing was changed"; each catalogue code has its own wording. |
| Accessibility | Every action is a real button or form control; visible 3 px focus ring; focus moves to the next sensible control after each command (never back to the page start). New alerts are announced through one polite live region, summarised at most once per 10 s ("12 new alerts. Latest: …"). "Zones and assets" tab lists which assets are inside which zone without the map. Status is never shown by colour alone. |
| No external calls | No basemap, glyphs, sprite or web fonts; system fonts only. The built bundle was checked for absolute URLs: only licence comments, error strings and MapLibre attribution links (controls disabled) remain, none fetched. |
| Responsiveness evidence | `?perf` shows long-task counts (PerformanceObserver); `window.__longTasks` exposes them for a scripted run. Measured: no task over 200 ms at 5× replay; longest 78–166 ms over six runs (section 6). |

Tests: [liveConnection.test.ts](frontend/src/live/liveConnection.test.ts) (snapshot/stream merge by
version, resync after a lost connection drops alerts resolved during the gap, silent stream
reconnects, 401 stops, no duplicate loops; verified to fail when held events are applied before
the snapshot), [AlertItem.test.tsx](frontend/src/alerts/AlertItem.test.tsx) (lost claim race
explained and focused; claim and resolve by keyboard only), SSE parser, store, announcer, meridian
geometry.

---

## 3. Rule table

| Rule | Mechanism | Test that proves it |
|---|---|---|
| R1 Exactly-once effect | Unique `report_id`; `INSERT … ON CONFLICT DO NOTHING RETURNING`; only returned rows drive position and alerts | [R1ExactlyOnceTest](backend/src/test/java/com/geofencealert/rules/R1ExactlyOnceTest.java): same batch twice, same batch on 8 connections at once, conflicting duplicate, repeat inside one request |
| R2 Event-time order | One position row per asset, locked in `asset_id` order; moved only by a newer report (equal `observedAt`: greater `reportId` wins); newer reports applied in event-time order | [R2EventTimeOrderTest](backend/src/test/java/com/geofencealert/rules/R2EventTimeOrderTest.java): late report, tie-break in both orders, 600 shuffled reports on 8 parallel connections. Verified to fail when the newer-than check is removed |
| R3 One active alert | Partial unique index on `(asset_id, zone_id) WHERE status IN ('OPEN','CLAIMED')`; alerts opened with `ON CONFLICT … DO NOTHING` in the ingest transaction | [R3OneActiveAlertTest](backend/src/test/java/com/geofencealert/rules/R3OneActiveAlertTest.java): re-entry while open/claimed, new alert after resolve, direct insert refused by the database, in/out batches in parallel. [AlertRuleTest](backend/src/test/java/com/geofencealert/rules/AlertRuleTest.java) covers the alert rule (overlap, hole, multi-part, 180° meridian, advisory, late and redelivered reports). Verified to fail when the index is weakened |
| R4 One owner | Conditional update `… WHERE id = ? AND status = 'OPEN'`: PostgreSQL re-checks the condition after waiting for a concurrent claim, so the losers update zero rows and get 409 `ALERT_ALREADY_CLAIMED` with `claimedBy` | [R4OneOwnerTest](backend/src/test/java/com/geofencealert/rules/R4OneOwnerTest.java): 10 operators claim at once (repeated 3 times), owner repeat, release racing claims. Verified to fail when the `status = 'OPEN'` guard is removed |
| R5 Audit trail | Audit entry written in the same `@Transactional` service method as the change; OPENED written in the same SQL statement that opens the alert; a trigger makes `alert_audit` append-only | [R5AuditTrailTest](backend/src/test/java/com/geofencealert/rules/R5AuditTrailTest.java): full lifecycle in order, no entry for refused or repeated commands, **a forced audit failure rolls the claim back**, UPDATE/DELETE refused |
| R6 Bad input isolated | Per-line validation before any database work; rejected lines stored with raw text, code, reason, time and request id; listed by `GET /api/v1/rejections` | [R6BadInputIsolatedTest](backend/src/test/java/com/geofencealert/rules/R6BadInputIsolatedTest.java) (mixed batch, all-bad batch, bad and good batches in parallel, inspection API) and [ReportParserTest](backend/src/test/java/com/geofencealert/service/ReportParserTest.java) (every validity rule) |

---

## 4. Key decisions

| # | Decision | Alternatives rejected, and why |
|---|---|---|
| 1 | Enforce rules with database constraints and conditional writes | Application-level checks or locks: race between two instances |
| 2 | Plain SQL with JdbcTemplate; Flyway owns the schema | JPA/Hibernate: hides the exact SQL that the rules depend on |
| 3 | Stateless JWT signed with a key from a mounted secret shared by both instances | Opaque tokens in the database: one extra query per request |
| 4 | Reject `observedAt` further in the future than a small clock-skew allowance | Accept: one bad timestamp would freeze an asset's current position for years (R2) |
| 5 | A point on a zone boundary is inside (`ST_Covers`) | `ST_Contains`: a restricted-zone boundary should not be a blind spot |
| 6 | Live updates by commit-horizon polling of the database, pushed over SSE | LISTEN/NOTIFY (payload limits, lost while a listener reconnects, PostgreSQL-only); a message broker (one more service to deliver and run offline) |
| 7 | Load balancer, console and backends in separate containers; stock nginx with a mounted config | One nginx for both: a console upgrade would restart the load balancer and fail requests |
| 8 | Database password and token key generated on first start into a Docker volume | Shipped in the bundle (same secret at every site); typed by the operator (not repeatable, breaks the five-command install) |
| 9 | Load balancer reaches backends and consoles by fixed address on an internal network | Docker DNS names re-resolved by nginx: found by the upgrade rehearsal, while a container was being replaced its name was forwarded to the host's DNS, which answered with a public address; nginx tried it and a request failed |
| 10 | CR-1 as expand, backfill, contract: nullable column + `CHECK … NOT VALID` + trigger for 1.0.0 writers; batched resumable backfill; `VALIDATE` then `SET NOT NULL` without a scan ([docs/CR-1.md](docs/CR-1.md)) | `ADD COLUMN … GENERATED … STORED` or `NOT NULL`: rewrite or scan 500 M rows under an exclusive lock; `DEFAULT 'UNKNOWN'`: wrong values until backfilled and no way to tell which rows are done |
| 11 | No index for `?sourceType=`: the filter applies to one asset's rows found by `(asset_id, observed_at)` | A new index on 500 M rows: tens of GB and slower inserts for a filter on an already narrow result; can be added `CONCURRENTLY` if measurements call for it |


---

## 5. Data findings

Counted by [tools/feed_findings.py](tools/feed_findings.py), an independent re-statement of the
rules, and checked against what the system stored after a full replay: both give **215,962
accepted, 8,920 duplicates, 866 rejected** of 225,748 lines, with the same count per rejection
code. The test feed will differ; every case below is handled by a rule, not by a list of known
values, and each rejection is stored with its line, code and reason (R6).

**Feed: rejected (866)**

| Problem | Lines | Code | Note |
|---|---|---|---|
| Truncated JSON | 261 | MALFORMED_JSON | |
| Valid JSON but not an object (`"heartbeat"`) | 20 | MALFORMED_JSON | the format is one object per line |
| A required field missing or empty | 220 | MISSING_FIELD | |
| `lat`/`lon` not a number (`"--"`, `"N/A"`, `{}`, `[]`) | 62 | INVALID_COORDINATE | strings are not coerced |
| `lat`/`lon` out of range (`lon` −761, `lat` 210) | 160 | INVALID_COORDINATE | |
| `observedAt` not an instant (`"yesterday"`, `2026-13-45T99:00:00Z`) | 110 | INVALID_TIMESTAMP | parsed, not pattern-matched |
| `observedAt` in 2031 | 3 | INVALID_TIMESTAMP | more than 5 min ahead of the server clock; accepted, it would be the asset's current position for five years (R2) |
| `assetId` outside `^[A-Z0-9][A-Z0-9-]{2,31}$` (`<script>…`, `AST-1'; DROP TABLE…`, `ast-00017`, `AST-éè`) | 30 | INVALID_FIELD | not upper-cased (that would merge two identities); stored as text, bound as a parameter, rendered escaped |

**Feed: accepted, but worth knowing**

| Finding | Count | What the system does |
|---|---|---|
| Duplicate `reportId` | 8,920 | stored once (R1); the repeat changes nothing |
| …of which with different content (position moved 0.5°) | 5 | the first stored version wins, as the rule says; counted in metric `ingest.duplicates.conflicting` and logged with the id |
| Late reports (older than the asset's newest so far, in file order) | 6,004 | stored in the track; never replace a newer current position (R2) |
| Same asset and `observedAt`, two `reportId`s | 3 | deterministic tie-break: the greater `reportId` is newer, on every instance, in any arrival order |
| `observedAt` = 1970-01-01 | 3 | accepted (a valid past instant): stored in the track, never current |
| `observedAt` with an offset (`+04:00`) | 9 | accepted, stored and returned in UTC |
| `headingDeg` = 360 | 35 | normalised to 0 (an angle, not an error) |
| Negative `speedKn` | 2 | stored as sent: optional and not used by any rule |
| Position (0, 0) | 5 | accepted: valid by the rules; rejecting it would invent a rule. It causes most of the 18 jumps faster than 1,000 kn, which are also accepted and not interpolated |
| Unknown extra fields (`meta`, `altM`) | 144 | ignored |
| `source` missing or unknown prefix (`XYZ-9`) | 145 / 72 | stored; source type UNKNOWN (CR-1) |

**Zones (12)**, repaired once in migration V2 and proven by `ZoneGeometryTest`:

| Zone | Problem | What the system does |
|---|---|---|
| Z-08 Hotel Line | crosses the 180° meridian (179.3 → −179.4); read naively it is a band 358.7° wide, putting every asset at that latitude inside (an alert storm) | detected by a longitude span over 180°, cut at 180° into a MultiPolygon (RFC 7946 §3.1.9); the console outlines it without the cut, so it reads as one zone |
| Z-02 Bravo Corridor | exterior ring clockwise | forced counter-clockwise (RFC 7946 §3.1.6) |
| Z-03 Charlie Basin | has a hole | a point in the hole is outside (tested) |
| Z-06 Foxtrot Islands | MultiPolygon | moving between its parts is staying inside: no new alert (tested) |
| Z-04 / Z-05 | overlap | entering the overlap raises one alert per restricted zone |
| Z-11 Kilo Point | about 3 km across; a fast asset can pass it between two reports | containment is tested at reported positions only, as the rule states; no interpolation (documented limitation) |
| Z-09, Z-10 | ADVISORY | shown on the map, never alert |
| Z-12 Lima Bank | entirely west of 180° | the map unwraps longitudes so it is drawn next to its neighbours |
| all | boundary points | inside (`ST_Covers`), decision 5 |

---

## 6. Evidence

| Item | Result | How measured |
|---|---|---|
| Ingest throughput (target ≥ 2,000 lines/s) | **14,257 lines/s**: whole feed, 225,748 lines in 15.8 s; 0 HTTP errors, 0 retries | Offline bundle installed per INSTALL.md on a Windows laptop (Docker Desktop, so not the 2-core target); `replay.py --speed max` (4 connections, 250-line batches) through the load balancer. To be repeated on a 2-CPU limit. |
| Rolling restart under load | **0 failed requests**: backend-1 then backend-2 restarted during the replay; 451 concurrent API reads all succeeded; the live stream moved between instances | Same run; `docker compose restart backend-1`, wait for healthy, then `backend-2` |
| CR-1 upgrade 1.0.0 → 1.1.0 under traffic | **0 failed requests** of 6,949 (447 ingest batches, 5,524 API reads, 978 console page loads) in 113 s; backfill of 261,569 rows 9.0 s; NOT NULL set without a scan | Bundle installed as 1.0.0 per INSTALL.md (b), full feed preloaded, then steady traffic at 1,000 new reports/s plus API reads (including the track with `?sourceType=`), console page loads and a live stream, no client retries; INSTALL.md (c) run verbatim. Same laptop |
| CR-1 rollback and repeat under traffic | **0 failed requests** of 9,348 in 160 s: consoles and backends back to 1.0.0, schema rollback, then the full upgrade again | Same site, same traffic, INSTALL.md (c) "Back to 1.0.0" then (c) again |
| CR-1 migration under concurrent writers | **0 failed statements** of about 4,300 writes and 1,000 reads from 1.0.0 and 1.1.0 writers across expand, backfill, contract, rollback, re-expand; longest statement 16–210 ms across runs | `Cr1MigrationTest` (Testcontainers); details in [docs/CR-1.md](docs/CR-1.md) |
| CR-1 backfill rate | **≈ 14,000 rows/s** at the default throttle (5 M rows in 357 s; VALIDATE 9.5 s) → about 10 h for 500 M rows | 5 M synthetic rows, database container limited to 2 CPUs / 2 GB, bundle settings |
| Viewport query p95 (target ≤ 100 ms) | **38–39 ms** with 1,000 assets in the box (p50 20–22 ms, p99 42–46 ms); 500 assets: 33–34 ms; 100 assets: 30 ms. 0 failed of 4,000 requests | [tools/viewport_latency.py](tools/viewport_latency.py): 2,000 requests, 4 concurrent, random boxes of 1,000 / 500 / 100 assets (one across 180°), through the load balancer on the installed bundle (3,039 assets, 522,250 reports); once idle and once while ingesting at 2,000 lines/s. Same laptop. Database time is about 4 ms of it; the rest is HTTP, JSON and nginx |
| Query plans | Viewport, track with `?sourceType=`, zone lookup and live poll all 0.02–3.8 ms | [docs/evidence/query-plans.md](docs/evidence/query-plans.md) (`EXPLAIN ANALYZE BUFFERS` on the installed system) |
| Frontend profile (target: no task > 200 ms) | **No main-thread task over 200 ms.** Final run: 3 tasks over 50 ms, the longest **89 ms**, in 151 s at 5× replay with 3,039 assets, while panning (123), zooming (492), claiming/releasing (41) and opening assets (24); 9,037 frames at 60 fps on average. Over six runs with the map visible: longest task 78–166 ms, never over 200 ms. Frame gaps (time between two painted frames) reached 200–250 ms in some runs with no long task of that length, so those pauses are outside the page's JavaScript; their cause was not investigated. The observer was checked in each run: a deliberate 250 ms block was reported as 250 ms. The browser made **0 requests to other hosts**. An earlier run reported 0 long tasks with the map **0 px tall** (see section 11, case 10); it was discarded, and the check now fails if the map is not visible | [tools/console-check](tools/console-check/check.mjs): headless Chrome against the 1.1.0 bundle installed per INSTALL.md (a); Long Tasks API and frame gaps recorded in the page while `replay.py --speed 5` ran (225,748 lines in 150 s, 0 errors). Same laptop. Result: [docs/evidence/console-check.json](docs/evidence/console-check.json) |
| Accessibility checks (WCAG 2.1 AA) | **axe-core: 0 violations** on sign-in, alert panel, zone list and asset detail; 0 items needing review, except at most one on the asset detail when a zone label lies under the detail panel (map content under an overlay, not text on the page). Zone labels, legend, scale bar and detail panel have opaque backgrounds, so their contrast does not depend on the map. **Visible focus on every Tab stop**, measured in the rendered page (pixels of the focus colour around the focused element), including the map and its zoom buttons. Keyboard only: claim, resolve, release reached by Tab; focus moves to the next control after each command. 15 announcements in 150 s of alert storm, one per 10 s at most. **Bugs found and fixed:** (1) after Claim, the alert moved below the 100 drawn rows (open sorted before claimed), so focus fell to the page; the list order is now stable, with a regression test ([AlertPanel.test.tsx](frontend/src/alerts/AlertPanel.test.tsx)) that fails without the fix; (2) the map had no visible focus ring and the zoom buttons only a faint one (section 11, case 11) | Same run: axe-core 4.11 tags `wcag2a`, `wcag2aa`, `wcag21a`, `wcag21aa`; keyboard via real key presses; live region watched by a MutationObserver. Automated checks only: no screen-reader session was recorded |
| Test report | **Backend 141 tests, 0 failures** (18 classes, 30 s in the latest run, on the production PostGIS image); **console 25 tests passed**, lint and strict type check clean | `tools/test-report.sh` runs both suites and writes [docs/evidence/test-report.md](docs/evidence/test-report.md) (per-class table from the JUnit XML plus the console output) |

---

## 7. Running on MariaDB

All SQL is in the repositories (`database/repository`) and the Flyway migrations, so a port
touches those and nothing else. What depends on PostgreSQL, and the MariaDB (10.11+) equivalent:

| PostgreSQL behaviour used | Where | On MariaDB |
|---|---|---|
| `INSERT … ON CONFLICT (report_id) DO NOTHING RETURNING` | R1 | `INSERT IGNORE … RETURNING report_id` returns only the inserted rows, but `IGNORE` also hides other errors; safer: `INSERT … ON DUPLICATE KEY UPDATE report_id = report_id`, then read which of the batch's ids carry this transaction's marker |
| Partial unique index `(asset_id, zone_id) WHERE status IN ('OPEN','CLAIMED')` | R3 | no partial indexes: a generated column `active_key = IF(status IN ('OPEN','CLAIMED'), CONCAT(asset_id, '/', zone_id), NULL)` with a UNIQUE index (NULLs do not collide) |
| `UPDATE … WHERE status = 'OPEN'` re-checked after waiting for a concurrent writer; `SELECT … FOR UPDATE` in id order | R2, R4 | the same in InnoDB: UPDATE reads the latest committed row. Run at READ COMMITTED to avoid gap locks from the default REPEATABLE READ |
| Audit in the same transaction; append-only trigger | R5 | the same; the trigger refuses UPDATE/DELETE with `SIGNAL SQLSTATE '45000'` |
| PostGIS: `ST_Covers`, GiST index, repaired MultiPolygons | containment, viewport | MariaDB has R-tree spatial indexes but no `ST_Covers`, and a point on a boundary is not `ST_Contains`-inside. The 12 zones are static: test containment in the application with JTS `covers` (zones cached in memory), and keep the viewport on a spatial index over points (`MBRIntersects`) |
| `xid8` change tracking and `pg_snapshot_xmin` (commit horizon) | live updates | no equivalent. Re-read a trailing window (`updated_at` within the last few seconds) on every poll; the console already keeps the highest version per asset, so repeats are harmless. A commit slower than the window could be missed, so cap transaction time (`innodb_lock_wait_timeout`, `max_statement_time`) below the window |
| `ADD COLUMN` metadata-only, `CHECK … NOT VALID` + `VALIDATE`, `SET NOT NULL` proven by a CHECK | CR-1 | `ADD COLUMN` is `ALGORITHM=INSTANT`; there is no NOT VALID: adding the CHECK or NOT NULL rebuilds the table (`ALGORITHM=INPLACE, LOCK=NONE` keeps writes going but takes hours and disk at 500 M rows). Keep the column nullable with the trigger as the guarantee, or use an online schema-change tool (gh-ost) |
| `unnest(?::text[])` batch insert, `COLLATE "C"`, `::` casts | ingest, ordering | multi-row `INSERT … VALUES`, `COLLATE utf8mb4_bin`, `CAST` |

---

## 8. Building and patching inside an air gap

Today the bundle is built on a connected machine and carried in. To build *inside* the air gap,
everything the build fetches has to exist there first.

- **Mirror what the build pulls, once, through the site's import process:** base images
  (Maven, Temurin JRE, Node, nginx, postgis) into a local registry (`registry:2` or Harbor),
  Maven dependencies into a repository manager (Nexus/Artifactory) as a proxy-less hosted repo,
  and npm packages via the same manager. `mvn dependency:go-offline` and `npm ci` against
  the lock file list exactly what is needed. Each import is checksummed and scanned at the
  boundary and recorded (a bill of materials per release, for example from `syft`).
- **Point the build at the mirrors:** `settings.xml` mirror for Maven, `.npmrc` registry for
  npm, `FROM registry.site/...` via a build argument for base images. The build script and
  Dockerfiles stay the same, and pinned versions and digests guarantee the same inputs.
- **Patching:** a security fix arrives as a new import batch (new base image digest or
  dependency version). It goes through a version bump in the repository, the same tests, a
  new bundle, and the documented rolling upgrade (one instance at a time). Nothing is
  patched in a running container. Images are rebuilt and replaced, and the previous bundle
  stays available for rollback.
- **Reproducibility check:** the site builds the same tag twice, or compares against the
  vendor-built bundle, and compares image digests and the jar's contents. Differences point
  to an input that was not pinned.

---

## 9. Limitations and incomplete areas

- **Alert paging while alerts are being opened.** Pages follow `(openedAt, alertId)`. An alert
  that commits after a client has already read past its opening time is not seen by that walk.
  A walk over a quiet system returns every alert exactly once, in `openedAt` order (tested).
- **Audit trail response** is capped at 1,000 entries per alert; the contract defines no paging for it.
- **Live updates wait for the oldest open transaction.** A long-running transaction anywhere in the
  database holds the horizon back, so live events pause (nothing is lost) until it finishes.
  Ingest transactions are short; [the runbook](docs/RUNBOOK.md) shows how to find and end a stuck one.
- **"Resolved this session"** in the console lists alerts resolved while it was open (up to 500);
  older resolved alerts are in the API (`GET /api/v1/alerts?status=RESOLVED`), not in the panel.
- **Recent track** in the asset detail is the last 30 minutes of event time, first 500 reports,
  then extended live; a late report older than the newest point appears after "Reload track".
- **Topology changed after the `v1.0.0` tag.** The first upgrade rehearsal failed 3 requests:
  nginx re-resolved a backend name while its container was being replaced and got an address
  from the host's DNS, and the single console container could not be replaced without a gap.
  The bundle's compose file and load balancer configuration (shared by both versions) now use
  an internal network with fixed addresses and two console instances; the rehearsals above ran
  on that topology. A site that had installed the bundle built at the `v1.0.0` tag would adopt
  it once, in a planned restart of the load balancer and console, before the zero-downtime
  upgrade.
- **`asset_position` update churn.** Every position update changes indexed columns, so none is a
  HOT update; the table carries dead row versions until autovacuum runs (981 pages for 3,039 rows
  after the rehearsals). Autovacuum kept up in every run; under sustained load it is the table to
  watch (docs/evidence/query-plans.md).
- **Live endpoints are additions** to the supplied contract (`/api/v1/live/*`, `/api/v1/zones`),
  used only by the console.

---

## 10. Effort

| Stage (commit) | Committed |
|---|---|
| Backend skeleton, zone schema and repairs | 2026-12-11 07:44 |
| Errors, request ids, JSON logs, JWT login | 07:51 |
| Batch ingest R1, R2, R6; layered package layout | 08:19 |
| Alerts with claim, release, resolve, audit R3–R5 | 08:32 |
| Asset reads, zones GeoJSON, live updates over SSE | 09:13 |
| Operator console | 10:04 |
| Offline delivery: images, topology, bundle, INSTALL, runbook (`v1.0.0`) | 10:33 |
| CR-1 (`v1.1.0`), upgrade rehearsals | 22:05 |
| Evidence: data findings, latency, query plans, console check, test report | 2026-12-12 |

Commit times show the order of the work, not the hours spent on it.

**Actual effort: about 10 hours** of focused work, with AI assistance (section 11).

---

## 11. AI-assisted development

**Tool:** Claude Code (Anthropic's coding agent, model Claude Opus) in VS Code.

**How it was used:**
- I made the design decisions (persistence, auth, timestamp and boundary rules, package layout)
  and gave them to the agent as standing instructions; the agent wrote the code, tests, scripts
  and documents for one stage at a time.
- The agent neverd unsquashed. committed.committed it myself, so the history is mine an
- Nothing was accepted because it compiled or because the agent said it worked. Every stage was
  run for real: the test suites on PostGIS, the bundle installed from its own INSTALL.md, replay.py
  at maximum speed, the 1.0.0 → 1.1.0 upgrade under traffic, a headless-browser console check,
  and a probe of the running bundle with contract and edge-case requests.
- The instructions given to the agent are in [docs/ai-instructions.md](docs/ai-instructions.md).

**Where the AI was wrong, and how it was caught:**

| # | What the AI produced | How it was caught | Fix |
|---|---|---|---|
| 1 | The backend Dockerfile copied a versioned jar name, but the `pom.xml` sets a `finalName` without the version | The image build failed | Dockerfile copies `geofence-alert-backend.jar` |
| 2 | `GET /api/v1/zones` produced only `application/geo+json`, so the console's `Accept: application/json` got **406**. Its own backend test sent `Accept: */*`, which hid the problem | Running the console against the backend | Serves both types; a new test asks for plain JSON ([AssetEndpointTest](backend/src/test/java/com/geofencealert/controller/AssetEndpointTest.java)) |
| 3 | The connection banner, a live region, had a counter that changed every second, so a screen reader would read it out every second | Review of the accessibility design | The announced text changes only with the state; the counter is `aria-hidden` |
| 4 | Under React `StrictMode`'s start, stop, start of effects, the live connection could run two loops | Review and a test | A generation counter; test "a stop and immediate restart leaves exactly one connection loop" |
| 5 | The first 1.0.0 → 1.1.0 upgrade rehearsal **failed 3 requests**: nginx re-resolved a backend that was being replaced, Docker forwarded the lookup to the host's DNS, and a public address came back; the single console container also left a gap | The upgrade rehearsal under traffic | Internal network with fixed addresses; two consoles (decision 9). The second rehearsal still failed 16 console requests (nginx marked the healthy console as down); fixed with `max_fails=0` and health checks; then 0 failed of 6,949 |
| 6 | **An accessibility bug in the console:** the alert list sorted OPEN before CLAIMED, so a just-claimed alert moved below the 100 rows drawn and keyboard focus fell to the page | The scripted keyboard check in [tools/console-check](tools/console-check/check.mjs) | Stable order; regression test [AlertPanel.test.tsx](frontend/src/alerts/AlertPanel.test.tsx), which fails without the fix |
| 7 | The check's own mistakes: it expected focus on "Release" after Claim (the design moves it to "Resolve…"), and its long-task self-test blocked the page from `page.evaluate`, which the Long Tasks API does not report, so a broken observer would have looked like "0 long tasks" | Reading the failures; a probe showing a block scheduled with `setTimeout` is reported (250 ms) | Expectation corrected; the self-test now blocks from a timer and the run reports it |
| 8 | Counted 208 backend tests from leftover JUnit XML of an old package layout (Maven reported 140) | Comparing with Maven's own total | Reports are generated after `mvn clean test` |
| 9 | The generated test report contained the absolute path of the local checkout | Checking the generated file before committing | The report writes paths relative to the repository |
| 10 | **The map was 0 px tall in the console**, in 1.0.0 and 1.1.0. MapLibre adds its class to the map element and its stylesheet, loaded after ours, set `position: relative` over our `position: absolute; inset: 0`. Every automated check passed: the console check only waited for the map's canvas to exist, so its first profile ("0 long tasks") measured an empty map | Looking at the console in a browser while practising the start-up | Our rule made more specific (`.map-area .map`), as its own commit under the `v1.0.0` tag so both versions in the bundle draw the map; the console check now fails unless the map is at least 300 × 300 px; the profile was measured again on the fixed bundle (2 tasks over 50 ms, longest 78 ms). With the map visible, axe could no longer decide the contrast of text drawn over it, so labels, legend and scale bar were given opaque backgrounds |
| 11 | **The map had no visible keyboard focus.** Its 3 px ring is drawn outside the map canvas, and MapLibre's map box (`overflow: hidden`) cut it off; MapLibre also replaced the ring of its zoom buttons with a faint 2 px glow. The console check reported focus as visible because it read the outline from CSS, and it never stopped on the map | Reviewing a screenshot of the map after tabbing to it, then counting focus-colour pixels: 0 on the map and the zoom buttons, hundreds on every other control | The ring is drawn inside the map (`outline-offset: -3px`) and the zoom buttons use the console's ring; the check now measures visible focus in pixels for every Tab stop, and fails the old build |
| 12 | **`GET /alerts` was not in `openedAt` order.** The contract says "oldest first"; the list was ordered by id, and `opened_at` was the start of the batch transaction. Two batches running at once take ids in one order and opening times in the other: after a full replay at max speed, 4 of 259 alerts were out of order, by up to 454 ms. Every test passed, because tests send one batch at a time | A probe of the running bundle with contract and edge-case requests (166 checks), run after a full parallel replay | Ordered by `(opened_at, id)` with a cursor that holds both; times are taken when the row is written (`clock_timestamp()`), so audit entries of one alert are in time order too. As its own commit under the `v1.0.0` tag, so both versions read each other's cursors during an upgrade. New test [AlertEndpointTest](backend/src/test/java/com/geofencealert/controller/AlertEndpointTest.java) `listIsInOpenedAtOrderEvenWhenIdsAreNot` fails on the old order; after the fix a full replay gives 0 out of order |

The pattern: the AI's code was usually right in the parts it tested. The mistakes were where
pieces meet (image and build, console and API, nginx and Docker DNS, a list and the focus, two
stylesheets, a map and its focus ring, id order and time order under parallel writes) or in its own measurement tools. Running the real thing caught them; reading the code
alone did not, and case 10 shows that a check passing is not the same as looking at the result.

---


