#!/usr/bin/env bash
# Runs every automated test and writes docs/evidence/test-report.md: one row per backend test
# class (from the JUnit XML reports) plus the console tests' output. Needs Java 21, Maven,
# Node 22+, Python 3 and Docker (the backend tests start their own PostGIS container).
#
#   tools/test-report.sh
set -uo pipefail
ROOT=$(git rev-parse --show-toplevel)
OUT="$ROOT/docs/evidence/test-report.md"
LOGS=$(mktemp -d)
trap 'rm -rf "$LOGS"' EXIT
mkdir -p "$(dirname "$OUT")"
PY=python3
"$PY" -c "" 2>/dev/null || PY=python

echo "==> backend: mvn clean test"
(cd "$ROOT/backend" && mvn -B -q clean test) > "$LOGS/backend.log" 2>&1
backend_exit=$?

echo "==> console: vitest, lint, typecheck"
(cd "$ROOT/frontend" && npx vitest run --reporter=verbose && npm run -s lint && npm run -s typecheck) \
  > "$LOGS/console.log" 2>&1
console_exit=$?

"$PY" "$ROOT/tools/test_report.py" "$ROOT" "$OUT" "$backend_exit" "$console_exit" "$LOGS/console.log"
exit $(( backend_exit || console_exit ))
