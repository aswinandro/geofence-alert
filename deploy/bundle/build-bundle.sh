#!/usr/bin/env bash
# Builds the offline delivery bundle: every container image for the given versions
# (docker save), the compose file, its configuration, INSTALL.md and the runbook.
#
#   deploy/bundle/build-bundle.sh 1.0.0 1.1.0             each version built from git tag v<version>
#   deploy/bundle/build-bundle.sh --worktree 1.0.0 1.1.0  the last version from the working tree
#                                                         (testing before its tag exists), the
#                                                         others from their tags
#
# The last version listed is the default in the bundle's .env. Output:
#   deploy/bundle/out/geofence-alert-bundle.tar.gz, INSTALL.md and SHA256SUMS: the release
#   files of tag v<latest> (SHA256SUMS lists the other two)
#
# Needs: git, docker with buildx, tar, gzip, sha256sum. Runs on Linux, macOS or Git Bash.
# Images are built for linux/amd64 whatever the build machine is.
set -euo pipefail

PLATFORM=linux/amd64
# Third-party images, pinned. postgis's tag moves with PostgreSQL minor releases, so its
# digest is pinned and checked; the bundle then carries it under the tag compose uses.
POSTGIS_TAG=postgis/postgis:16-3.4
POSTGIS_DIGEST=sha256:44126d872ac91993766c341e369c539e8196614321765d36a6f1bab0419a5fa5
NGINX=nginxinc/nginx-unprivileged:1.28.1-alpine

ROOT=$(git rev-parse --show-toplevel)
OUT="$ROOT/deploy/bundle/out"
STAGE="$OUT/geofence-alert"

worktree=false
if [[ "${1:-}" == "--worktree" ]]; then
  worktree=true
  shift
fi
if [[ $# -eq 0 ]]; then
  echo "usage: $0 [--worktree] VERSION [VERSION...]" >&2
  exit 2
fi
versions=("$@")
latest="${versions[${#versions[@]}-1]}"

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

images=()
for v in "${versions[@]}"; do
  if $worktree && [[ "$v" == "$latest" ]]; then
    src="$ROOT"
    echo "==> $v from the working tree"
  else
    git -C "$ROOT" rev-parse -q --verify "refs/tags/v$v" >/dev/null || { echo "no tag v$v" >&2; exit 1; }
    src="$work/src-$v"
    mkdir -p "$src"
    git -C "$ROOT" archive "v$v" | tar -x -C "$src"
    echo "==> $v from tag v$v"
  fi
  docker buildx build --platform "$PLATFORM" --load --label "org.opencontainers.image.version=$v" \
    -t "geofence-alert-backend:$v" "$src/backend"
  docker buildx build --platform "$PLATFORM" --load --label "org.opencontainers.image.version=$v" \
    -t "geofence-alert-console:$v" "$src/frontend"
  images+=("geofence-alert-backend:$v" "geofence-alert-console:$v")
  # Each version's compose topology and env file travel with the bundle.
  printf 'BACKEND_1_VERSION=%s\nBACKEND_2_VERSION=%s\nCONSOLE_1_VERSION=%s\nCONSOLE_2_VERSION=%s\n' \
    "$v" "$v" "$v" "$v" > "$work/versions-$v.env"
done

echo "==> third-party images ($PLATFORM)"
docker pull --platform "$PLATFORM" "postgis/postgis@$POSTGIS_DIGEST"
docker tag "postgis/postgis@$POSTGIS_DIGEST" "$POSTGIS_TAG"
docker pull --platform "$PLATFORM" "$NGINX"
images+=("$POSTGIS_TAG" "$NGINX")

for image in "${images[@]}"; do
  arch=$(docker image inspect --format '{{.Os}}/{{.Architecture}}' "$image")
  [[ "$arch" == "$PLATFORM" ]] || { echo "$image is $arch, not $PLATFORM" >&2; exit 1; }
done

echo "==> staging"
rm -rf "$STAGE"
mkdir -p "$STAGE/config" "$STAGE/secrets"
src_latest="$ROOT"
$worktree || src_latest="$work/src-$latest"
cp "$src_latest/deploy/bundle/compose.yaml" "$STAGE/"
cp "$src_latest/deploy/bundle/config/lb.conf" "$STAGE/config/"
cp "$src_latest/INSTALL.md" "$STAGE/"
cp "$src_latest/docs/RUNBOOK.md" "$STAGE/"
# Operator SQL scripts of schema changes (CR-1: status, backfill, contract, rollback).
if [[ -d "$src_latest/backend/src/main/resources/db/operations" ]]; then
  mkdir -p "$STAGE/sql"
  cp "$src_latest"/backend/src/main/resources/db/operations/*.sql "$STAGE/sql/"
fi
cp "$work"/versions-*.env "$STAGE/"
cp "$work/versions-$latest.env" "$STAGE/.env"
cat > "$STAGE/secrets/README.txt" <<'EOF'
Put the users file here as users.json before starting (see INSTALL.md).
It is mounted read-only into the backends and must be readable by them (mode 0644 or 0444).
The database password and the token signing key are generated on first start into the
Docker volume geofence-alert_generated-secrets; they are not in this directory.
EOF
printf '%s\n' "${images[@]}" > "$STAGE/IMAGES.txt"

echo "==> saving ${#images[@]} images (shared layers are stored once)"
docker save -o "$STAGE/images.tar" "${images[@]}"

echo "==> packing"
rm -f "$OUT/geofence-alert-bundle.tar.gz" "$OUT/geofence-alert-bundle.tar.gz.sha256" "$OUT/SHA256SUMS" "$OUT/INSTALL.md"
# Relative paths: GNU tar would read "D:/..." (Git Bash on Windows) as a remote host.
(cd "$OUT" && tar -czf geofence-alert-bundle.tar.gz geofence-alert \
  && cp geofence-alert/INSTALL.md INSTALL.md \
  && sha256sum geofence-alert-bundle.tar.gz INSTALL.md > SHA256SUMS)
rm -rf "$STAGE"
ls -l "$OUT"
cat "$OUT/SHA256SUMS"
