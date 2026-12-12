# Installing Geofence Alert (offline)

The delivery is the release of tag `v1.1.0`: `geofence-alert-bundle.tar.gz`, this guide
(`INSTALL.md`, also inside the bundle) and `SHA256SUMS`, the checksums of both. The bundle
contains every container image for 1.0.0 and 1.1.0 (`images.tar`), the compose file, the load
balancer configuration, the database operation scripts (`sql/`), this guide and the runbook.
Nothing is built or downloaded on the target machine.

**Target machine:** Linux x86_64, 2 CPU cores, 6 GB memory, 20 GB disk, Docker Engine with the
Compose plugin. The commands below use only `docker`, `docker compose`, `tar`, `gzip`, `cat`
and `sha256sum`.

**Console and API:** `http://<host>:8080/` (console) and `http://<host>:8080/api/v1/...` (API).
To use another port, add `PUBLISHED_PORT=<port>` to `geofence-alert/.env` before starting.

## The users file

Accounts come from a JSON file that the site provides. It is a secret: keep it out of
tickets and version control.

```json
[
  { "username": "feed",  "role": "INGEST",     "password": "..." },
  { "username": "op01",  "role": "OPERATOR",   "password": "..." },
  { "username": "sup01", "role": "SUPERVISOR", "password": "..." }
]
```

It goes in **`geofence-alert/secrets/users.json`**. It is mounted read-only into both backends
and must be readable by them (mode 0644 or 0444). Passwords are hashed when loaded and never logged.
To change accounts, replace the file and restart the backends one at a time
(`docker compose restart backend-1`, wait until healthy, then `backend-2`).

The database password and the token signing key are **generated on first start** into the
Docker volume `geofence-alert_generated-secrets`. They are not part of the bundle, and later
starts and upgrades reuse them.

Run the commands from the directory that holds the release files.

## (a) Start the latest version (1.1.0 in this bundle) on an empty database

```sh
sha256sum -c SHA256SUMS
tar -xzf geofence-alert-bundle.tar.gz
docker load -i geofence-alert/images.tar
cat /path/to/users.json > geofence-alert/secrets/users.json
docker compose -f geofence-alert/compose.yaml up -d
```

The system is ready when `docker compose -f geofence-alert/compose.yaml ps` shows `backend-1`
and `backend-2` as `healthy` (about a minute on first start, while the database schema is
created). Then open `http://<host>:8080/` and sign in.

## (b) Start version 1.0.0 on an empty database

Same as (a), with the version file for 1.0.0 in the last command:

```sh
sha256sum -c SHA256SUMS
tar -xzf geofence-alert-bundle.tar.gz
docker load -i geofence-alert/images.tar
cat /path/to/users.json > geofence-alert/secrets/users.json
docker compose -f geofence-alert/compose.yaml --env-file geofence-alert/versions-1.0.0.env up -d
```

## (c) Upgrade a running 1.0.0 to 1.1.0, one instance at a time

Version 1.1.0 adds a source type to every stored report (change record `CR-1.md` in the
repository, `docs/CR-1.md`). The steps below are the steps of the change record, in the same
order. Traffic keeps flowing throughout: while one backend restarts, the load balancer sends
every request to the other one. Run the commands in the directory that holds the running
installation's `geofence-alert/` directory, and the new release files.

```sh
# 0. Unpack the 1.1.0 bundle over the running installation and load its images. Running
#    containers are not touched; secrets/users.json and the data are kept.
sha256sum -c SHA256SUMS
tar -xzf geofence-alert-bundle.tar.gz
docker load -i geofence-alert/images.tar
cd geofence-alert

# 1. Expand: backend-1 on 1.1.0. At start-up it adds the nullable column, its CHECK
#    (not yet validated) and the trigger (migration V6), then becomes healthy.
docker compose --env-file versions-1.1.0.env up -d --no-deps --wait backend-1
docker compose exec -T db psql -U geofence -d geofence < sql/cr1-status.sql

# 2. backend-2 on 1.1.0, then the two console instances.
docker compose --env-file versions-1.1.0.env up -d --no-deps --wait backend-2
docker compose --env-file versions-1.1.0.env up -d --no-deps --wait console-1
docker compose --env-file versions-1.1.0.env up -d --no-deps --wait console-2

# 3. Backfill the reports stored before step 1 (resumable; see "Stopping" below).
docker compose exec -T db psql -U geofence -d geofence < sql/cr1-backfill.sql

# 4. Contract: validate and make the column NOT NULL.
docker compose exec -T db psql -U geofence -d geofence < sql/cr1-contract.sql
docker compose exec -T db psql -U geofence -d geofence < sql/cr1-status.sql
```

`--no-deps --wait <service>` replaces exactly one container and returns when it is healthy;
nothing else is restarted. Check after each step: `cr1-status.sql` shows the applied
migrations, the column state, the backfill progress and which version each connected backend
runs. The upgrade is complete when it shows `source_type_not_null = t`, `check_validated = t`
and backfill `percent = 100`.

**Stopping and rolling back.** Every step can be stopped, and 1.0.0 runs correctly at every
step, including after step 4:

- During the backfill: press Ctrl-C. Completed batches are kept; running step 3 again continues.
- Back to 1.0.0, one instance at a time (consoles first):

  ```sh
  docker compose --env-file versions-1.0.0.env up -d --no-deps --wait console-2
  docker compose --env-file versions-1.0.0.env up -d --no-deps --wait console-1
  docker compose --env-file versions-1.0.0.env up -d --no-deps --wait backend-2
  docker compose --env-file versions-1.0.0.env up -d --no-deps --wait backend-1
  cat versions-1.0.0.env > .env
  ```

  The last command makes 1.0.0 the default for later `docker compose up -d`.
- Optionally, after both backends run 1.0.0, return the schema to the 1.0.0 shape
  (it refuses to run while a 1.1.0 backend is connected):

  ```sh
  docker compose exec -T db psql -U geofence -d geofence < sql/cr1-rollback.sql
  ```

## Everyday commands

These assume you are in `geofence-alert/`.

| Task | Command |
|---|---|
| Status and health | `docker compose ps` |
| Logs (JSON, one line per event) | `docker compose logs --since 10m backend-1 backend-2 lb` |
| Stop, keep data | `docker compose stop` |
| Start again | `docker compose up -d` |
| Remove containers, keep data | `docker compose down` |
| Remove everything incl. data and generated secrets | `docker compose down -v` |

Diagnosis (slow ingest, console not updating, a claim that hangs): see `RUNBOOK.md`.

## What runs

| Service | Image | Role |
|---|---|---|
| `secrets` | postgis (one-shot) | generates the database password and token key on first start |
| `db` | `postgis/postgis:16-3.4` | PostgreSQL 16 + PostGIS; data in volume `geofence-alert_db-data` |
| `backend-1`, `backend-2` | `geofence-alert-backend:<version>` | API, ingest, live updates |
| `console-1`, `console-2` | `geofence-alert-console:<version>` | static console files |
| `lb` | `nginxinc/nginx-unprivileged:1.28.1-alpine` | load balancer; the only published port |

No container is privileged, uses the host network, adds capabilities or mounts the Docker
socket. Database, backends and consoles are only on `geofence-alert_internal`, a Docker network
with no route out of the host (subnet `10.89.42.0/24`; if it overlaps a site network, change it
in `compose.yaml` and `config/lb.conf`); the load balancer also joins `geofence-alert_edge`
for its published port. Backends, console and load balancer run as non-root users with read-only file systems
and all capabilities dropped. The only host files mounted are `secrets/users.json` and
`config/lb.conf`, both inside the bundle directory.
