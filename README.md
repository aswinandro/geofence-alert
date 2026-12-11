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
| Runtime | Docker Compose: PostgreSQL, 2 backend instances, nginx (load balancer + console), linux/amd64 |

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
frontend/           React + TypeScript console            (pending)
deploy/
  dev/              local development database (compose)
  bundle/           delivery topology and offline bundle   (pending)
data/               supplied reference data: zones.geojson, replay.py
docs/
  api/openapi.yaml  the API contract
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
cd backend && DB_PASSWORD=<same password> mvn spring-boot:run
curl localhost:8080/health
```
*Frontend and image build commands: pending.*

### Users file
The users file (username, role, password) is a deploy-time secret. It is mounted into the
backend containers at start-up and is never committed or baked into an image.
Passwords are hashed with BCrypt when loaded. See INSTALL.md for the location.

---

## 2. Architecture and data flow

```
 replay / feed ──► nginx :8080 ──┬──► backend-1 ──┐
                                 │                ├──► PostgreSQL + PostGIS
 browser console ◄── SSE ────────┴──► backend-2 ──┘   (single source of truth)
```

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
| Ingest throughput (target ≥ 2,000 lines/s) | *pending* | |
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

*pending*

---

## 9. Limitations and incomplete areas

- **Alert paging while alerts are being opened.** Pages follow the alert id. An alert whose
  transaction takes an id and commits after a client has already read past that id is not seen by
  that walk. A walk over a quiet system returns every alert exactly once (tested).
- **Audit trail response** is capped at 1,000 entries per alert; the contract defines no paging for it.
- **Live updates wait for the oldest open transaction.** A long-running transaction anywhere in the
  database holds the horizon back, so live events pause (nothing is lost) until it finishes.
  Ingest transactions are short; the runbook will say how to find a stuck one.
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
