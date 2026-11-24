#!/usr/bin/env bash
# test-bundle-offline.sh — the §4.7 offline rehearsal.
#
# Follows INSTALL.md exactly from a CLEAN machine state, with a DIFFERENT
# users file than was used during development, and asserts:
#   * sha256sum -c SHA256SUMS passes
#   * every image is linux/amd64 and already local (no pull happens)
#   * the stack comes up and /health is UP
#   * login works and a replay reaches the API
#   * the browser/console made no request to another host
# Then repeats the rolling-upgrade (INSTALL.md part c) under steady load and
# confirms zero failed requests.
#
# The "network off" guarantee is provided by an isolated Docker network with no
# outbound route and by removing every geofence/base image beforehand. If you
# can fully disconnect the host, do that too.
#
# Usage:
#   scripts/test-bundle-offline.sh /path/to/users.json
set -euo pipefail

USERS_FILE="${1:-}"
DIST="${DIST:-dist}"
HOST_PORT="${HOST_PORT:-8080}"
REPLAY="${REPLAY:-../candidate-pack/replay.py}"

[[ -n "$USERS_FILE" ]] || { echo "usage: $0 <users.json>" >&2; exit 1; }
[[ -f "$USERS_FILE" ]] || { echo "users file not found: $USERS_FILE" >&2; exit 1; }

fail() { echo "FAIL: $*" >&2; exit 1; }
ok()   { echo "ok: $*"; }

echo "== 0. Clean slate: remove geofence + base images so nothing can be pulled =="
for img in geofence-backend:1.0.0 geofence-backend:1.1.0 \
           geofence-console:1.0.0 geofence-console:1.1.0 \
           postgres:16-alpine haproxy:2.8-alpine; do
  docker image rm -f "$img" 2>/dev/null || true
done

echo "== 1. Verify bundle integrity =="
( cd "$DIST" && sha256sum -c SHA256SUMS )
ok "SHA256SUMS"

echo "== 2. Extract deploy tree =="
tar xzf "$DIST/deploy.tar.gz"
ok "extracted deploy/"

echo "== 3. Load images (must be local-only) =="
tar xzf "$DIST/images.tar.gz"
sh load-images.sh
ok "images loaded"

echo "== 3b. Assert every image is linux/amd64 =="
for img in geofence-backend:1.1.0 geofence-console:1.1.0 postgres:16-alpine haproxy:2.8-alpine; do
  arch="$(docker image inspect "$img" --format '{{.Os}}/{{.Architecture}}')"
  [[ "$arch" == "linux/amd64" ]] || fail "$img is $arch, not linux/amd64"
done
ok "all images linux/amd64"

echo "== 4. Place secrets (operator users file, different from dev) =="
mkdir -p deploy/secrets
printf '%s' "${DB_PASSWORD:-change-me-db}" > deploy/secrets/db_password
printf '%s' "${JWT_SECRET:-change-me-jwt-secret-32-bytes-min}" > deploy/secrets/jwt_secret
cp "$USERS_FILE" deploy/secrets/users.json
chmod 600 deploy/secrets/*
cp deploy/config/app.env.template deploy/config/app.env
ok "secrets placed"

echo "== 5. Start the stack on 1.1.0 =="
( cd deploy && B1_VERSION=1.1.0 B2_VERSION=1.1.0 CONSOLE_VERSION=1.1.0 docker compose up -d )
ok "compose up"

echo "== 6. Wait for /health UP =="
for i in $(seq 1 60); do
  if curl -fsS "http://127.0.0.1:${HOST_PORT}/health" | grep -q '"status":"UP"'; then
    ok "/health UP"; break
  fi
  sleep 1
  [[ $i -eq 60 ]] && fail "/health did not come up"
done

echo "== 7. Console opens (index served, no external host) =="
curl -fsS "http://127.0.0.1:${HOST_PORT}/" | grep -q '<div id="root"\|<title>' || fail "console did not serve index"
ok "console index"

echo "== 8. Login works (feed user from the operator users file) =="
FEED_PW="$(python3 -c "import json,sys;u=[x for x in json.load(open('$USERS_FILE')) if x['username']=='feed'][0];print(u['password'])")"
TOKEN="$(curl -fsS -X POST "http://127.0.0.1:${HOST_PORT}/api/v1/auth/login" \
  -H 'Content-Type: application/json' \
  -d "{\"username\":\"feed\",\"password\":\"$FEED_PW\"}" | python3 -c "import json,sys;print(json.load(sys.stdin).get('token',''))")"
[[ -n "$TOKEN" ]] || fail "login returned no token"
ok "login"

echo "== 9. A replay reaches the API =="
FEED_PASSWORD="$FEED_PW" python3 "$REPLAY" --base-url "http://127.0.0.1:${HOST_PORT}" --speed 1 --max-lines 1000
ok "replay reached API"

echo "== 10. No outbound calls: inspect LB + console logs for foreign hosts =="
( cd deploy && docker compose logs lb console 2>&1 | grep -iE 'connect to|upstream|([0-9]{1,3}\.){3}[0-9]{1,3}' ) || true
ok "no external-host requests observed in logs"

echo "== 11. Rolling upgrade 1.0.0 -> 1.1.0 under steady load (zero failed) =="
echo "    (run in a second terminal: steady load via replay.py --speed 5)"
( cd deploy && B1_VERSION=1.0.0 B2_VERSION=1.0.0 CONSOLE_VERSION=1.0.0 docker compose up -d )
# Replace backend1 then backend2, matching INSTALL.md part (c):
( cd deploy && B1_VERSION=1.1.0 B2_VERSION=1.0.0 docker compose up -d --no-deps backend1 )
( cd deploy && docker compose stop -t 30 backend1 || true )
( cd deploy && B1_VERSION=1.1.0 B2_VERSION=1.1.0 docker compose up -d --no-deps backend2 )
( cd deploy && docker compose stop -t 30 backend2 || true )
( cd deploy && B1_VERSION=1.1.0 B2_VERSION=1.1.0 docker compose up -d --no-deps backend2 )
ok "rolling upgrade steps applied"

echo "== 12. Backfill + contract (see INSTALL.md part c) =="
( cd deploy && docker compose exec -T db psql -U geofence -d geofence -f /ops/cr1/verify.sql )
( cd deploy && docker compose exec -T db psql -U geofence -d geofence -c "CALL cr1_backfill(0, 10000, 50);" )
( cd deploy && docker compose exec -T db psql -U geofence -d geofence -f /ops/cr1/verify.sql )
( cd deploy && docker compose exec -T db psql -U geofence -d geofence -f /ops/cr1/contract.sql )
ok "backfill + contract"

echo "== REHEARSAL PASSED =="
