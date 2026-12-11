# Installing Geofence Alert (offline)

The delivery is one file, `geofence-alert-bundle.tar.gz`, and its checksum file
`geofence-alert-bundle.tar.gz.sha256`. It contains every container image (`images.tar`),
the compose file, the load balancer configuration, this guide and the runbook. Nothing is
built or downloaded on the target machine.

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

Run the commands from the directory that holds the two bundle files.

## (a) Start the latest version (1.0.0 in this bundle) on an empty database

```sh
sha256sum -c geofence-alert-bundle.tar.gz.sha256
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
sha256sum -c geofence-alert-bundle.tar.gz.sha256
tar -xzf geofence-alert-bundle.tar.gz
docker load -i geofence-alert/images.tar
cat /path/to/users.json > geofence-alert/secrets/users.json
docker compose -f geofence-alert/compose.yaml --env-file geofence-alert/versions-1.0.0.env up -d
```

## (c) Upgrade a running 1.0.0 to 1.1.0, one instance at a time

*pending*: delivered with version 1.1.0 and matching `docs/CR-1.md`.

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
| `console` | `geofence-alert-console:<version>` | static console files |
| `lb` | `nginxinc/nginx-unprivileged:1.28.1-alpine` | load balancer; the only published port |

No container is privileged, uses the host network, adds capabilities or mounts the Docker
socket. Backends, console and load balancer run as non-root users with read-only file systems
and all capabilities dropped. The only host files mounted are `secrets/users.json` and
`config/lb.conf`, both inside the bundle directory.
