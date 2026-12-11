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

> **Status:** in progress. Sections marked *pending* will be filled with real
> measurements and results as each part is completed. Nothing in this file is
> an estimate presented as a measurement.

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
# -> deploy/bundle/out/geofence-alert-bundle.tar.gz (+ .sha256); install with INSTALL.md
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
| Responsiveness evidence | `?perf` shows long-task counts (PerformanceObserver); `window.__longTasks` exposes them for a scripted run. Measured numbers: *pending*. |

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

*More detail and any further decisions will be added as they are made.*

---

## 5. Data findings

*pending* — what is wrong in the supplied feed and zone file, counted, and what the system does
about each problem (for example a zone crossing the 180° meridian, ring winding, holes,
multi-part zones, impossible timestamps, conflicting duplicates and out-of-range coordinates).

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
| Viewport query p95 (target ≤ 100 ms) | *pending* | |
| Query plans | *pending* | |
| Frontend profile (target: no task > 200 ms) | *pending* | |
| Accessibility checks (WCAG 2.1 AA) | *pending* | |
| Test report | *pending* | |

---

## 7. Running on MariaDB

*pending* — which parts depend on PostgreSQL behaviour and how the same guarantees would be kept.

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

- **Alert paging while alerts are being opened.** Pages follow the alert id. An alert whose
  transaction takes an id and commits after a client has already read past that id is not seen by
  that walk. A walk over a quiet system returns every alert exactly once (tested).
- **Audit trail response** is capped at 1,000 entries per alert; the contract defines no paging for it.
- **Live updates wait for the oldest open transaction.** A long-running transaction anywhere in the
  database holds the horizon back, so live events pause (nothing is lost) until it finishes.
  Ingest transactions are short; the runbook will say how to find a stuck one.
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
- **Live endpoints are additions** to the supplied contract (`/api/v1/live/*`, `/api/v1/zones`),
  used only by the console.

*More to be added as the work continues.*

---

## 10. Effort

| Day | Hours | Work |
|---|---|---|
| | | |

---

## 11. AI-assisted development

*pending* — tools used and how; at least three concrete cases where generated output was wrong,
unsafe or not good enough, how it was noticed and what was changed; and any instruction files given
to the agent.
