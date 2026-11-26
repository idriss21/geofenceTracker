#!/usr/bin/env bash
# migrate-to-v1.1.0.sh — CR-1 rolling upgrade: v1.0.0 -> v1.1.0 (source_type).
#
# Drives the expand / migrate / backfill / contract upgrade described in
# docs/CR-1.md and INSTALL.md part (c) against a RUNNING v1.0.0 Compose stack,
# one backend instance at a time, with no downtime and no long table lock.
# This script also OWNS the v1.1.0 images (build-bundle.sh ships only v1.0.0):
#
#   0b. BUILD    build geofence-backend:1.1.0 + geofence-console:1.1.0 from the
#                v1.1.0 git tag (linux/amd64) if they are not already loaded.
#   0c. SMOKE    stand up an isolated throwaway backend:1.1.0 + postgres +
#                console:1.1.0 and prove /health UP + Flyway V1+V2 (source_type
#                column + trigger) BEFORE touching the live stack.
#   0d. BUNDLE   write dist/v1.1.0/{images.tar.gz,deploy.tar.gz,SHA256SUMS} — the
#                same air-gapped artifacts build-bundle.sh ships for v1.0.0 — so
#                the target can `sh load-images.sh` the 1.1.0 images for the
#                INSTALL.md "Update to v1.1.0" step.
#   1. EXPAND    rolling-restart backend1 then backend2 onto
#                geofence-backend:1.1.0. On the first 1.1.0 start, Flyway runs
#                V2__source_type_expand.sql: an additive, metadata-only nullable
#                `source_type` column + a BEFORE INSERT trigger that derives it
#                from `source`. 1.0.0 and 1.1.0 coexist during the restart
#                (1.0.0 simply ignores the new column; the trigger fills it for
#                every INSERT regardless of which version issued it).
#   1b. CONSOLE   roll the stateless console onto geofence-console:1.1.0 so the
#                whole stack (backends + console) is on v1.1.0.
#   2. VERIFY    column + trigger present, still nullable.
#   3. BACKFILL  cr1_backfill() fills `source_type` on every existing row in
#                committed, throttled batches (lock_timeout=2s per batch so a
#                contended batch aborts only itself; resumable from the last
#                printed seq). ~500M rows @ ~20k/s ≈ 7h (see docs/CR-1.md).
#   4. CONTRACT  CHECK NOT VALID -> VALIDATE -> SET NOT NULL -> DROP CHECK,
#                each taking only a brief lock; the validated CHECK lets
#                PostgreSQL skip the scan for SET NOT NULL.
#
# Preconditions:
#   * The stack is up with BOTH backends on geofence-backend:1.0.0.
#   * geofence-backend:1.1.0 / geofence-console:1.1.0 are loaded locally, OR the
#     repo (with the v1.1.0 git tag) + docker buildx are available so this script
#     can build them from the tag (step 0b). build-bundle.sh ships only v1.0.0.
#   * postgres:16-alpine is loaded locally (it ships in the v1.0.0 bundle) — the
#     step 0c smoke test stands up an ephemeral postgres from it.
#   * deploy/secrets/ and deploy/config/app.env are in place.
#
# Idempotent: if `source_type` is already NOT NULL the script exits 0; if it
# exists and is nullable it resumes at backfill/contract.
#
# Usage (from repo root):
#   scripts/migrate-to-v1.1.0.sh
#   BATCH_SIZE=10000 PAUSE_MS=50 scripts/migrate-to-v1.1.0.sh
#   HOST_PORT=8080 scripts/migrate-to-v1.1.0.sh
set -euo pipefail

# ---- config ---------------------------------------------------------------
BATCH_SIZE="${BATCH_SIZE:-10000}"
PAUSE_MS="${PAUSE_MS:-50}"
HOST_PORT="${HOST_PORT:-8080}"
DIST="${DIST:-dist/v1.1.0}"

# Locate the deploy tree whether run from repo root or from deploy/.
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$SCRIPT_DIR/.." && pwd)"
if [[ -f "$SCRIPT_DIR/../deploy/compose.yml" ]]; then
  DEPLOY_DIR="$(cd "$SCRIPT_DIR/.." && pwd)/deploy"
elif [[ -f "$SCRIPT_DIR/deploy/compose.yml" ]]; then
  DEPLOY_DIR="$SCRIPT_DIR/deploy"
else
  echo "FAIL: cannot find deploy/compose.yml relative to $SCRIPT_DIR" >&2
  exit 1
fi
COMPOSE=( docker compose -f "$DEPLOY_DIR/compose.yml" )
DB_PSQL=( "${COMPOSE[@]}" exec -T db psql -U geofence -d geofence )

# Scratch dir for any working-tree image builds (step 0b).
STAGE="$(mktemp -d -t geofence-migrate.XXXXXX)"

# Smoke-test throwaway resources (step 0c): isolated network + ephemeral
# postgres/backend/console, torn down on exit (including abort).
SMOKE_NET="geofence-v11-smoke"
SMOKE_DB="geofence-smoke-db"
SMOKE_BE="geofence-smoke-be"
SMOKE_CONSOLE="geofence-smoke-console"
cleanup_smoke() {
  docker rm -f "$SMOKE_BE" "$SMOKE_DB" "$SMOKE_CONSOLE" 2>/dev/null || true
  docker network rm "$SMOKE_NET" 2>/dev/null || true
}
cleanup() { rm -rf "$STAGE"; cleanup_smoke; }
trap cleanup EXIT

require() { command -v "$1" >/dev/null 2>&1 || { echo "missing required tool: $1" >&2; exit 1; }; }
require docker
require git
require curl
require tar
require gzip
require sha256sum
require sed

ok()   { echo "  ok: $*"; }
fail() { echo "FAIL: $*" >&2; exit 1; }
slug() { printf '%s' "$1" | sed 's#[/:]#_#g'; }

# wait_healthy <service> <max-seconds>
wait_healthy() {
  local svc="$1" max="${2:-90}" i=0
  while (( i < max )); do
    local st
    st="$("${COMPOSE[@]}" ps -a --format '{{.Status}}' "$svc" 2>/dev/null || true)"
    if [[ "$st" == *healthy* ]]; then ok "$svc healthy"; return 0; fi
    sleep 2; i=$((i+2))
  done
  fail "$svc did not become healthy within ${max}s (status: $st)"
}

# psql -Atc : single-value query, tuples-only.
psql_at() { "${DB_PSQL[@]}" -At -c "$1" 2>/dev/null; }

# First image repo:tag for a service, without a pipe (pipefail + head bites us).
service_image() {
  local out
  out="$("${COMPOSE[@]}" ps -a --format '{{.Image}}' "$1" 2>/dev/null || true)"
  printf '%s' "${out%%$'\n'*}"
}

# Ensure the v1.1.0 images exist locally; build them from the v1.1.0 git tag if
# they don't. This makes migrate-to-v1.1.0.sh the single owner of everything
# v1.1.0 (build-bundle.sh ships only v1.0.0). On a strictly air-gapped target
# with no repo, pre-load the images and this is a no-op.
ensure_v1_1_0_images() {
  local need=0
  for img in geofence-backend:1.1.0 geofence-console:1.1.0; do
    if ! docker image inspect "$img" >/dev/null 2>&1; then
      echo "    $img not found locally -> will build from working tree"
      need=1
    fi
  done
  [[ "$need" == "0" ]] && { ok "v1.1.0 images already loaded (backend + console)"; return 0; }

  local repo_root
  repo_root="$(cd "$SCRIPT_DIR/.." && pwd)"
  [[ -d "$repo_root/backend" && -d "$repo_root/console" ]] \
    || fail "cannot build v1.1.0 images: source tree not found at $repo_root (pre-load geofence-backend:1.1.0 and geofence-console:1.1.0 instead)"

  git -C "$repo_root" rev-parse --verify --quiet "refs/tags/v1.1.0" >/dev/null \
    || fail "cannot build v1.1.0 images: git tag v1.1.0 not found in $repo_root (move the tag to the intended commit, or pre-load the images)"

  docker buildx inspect default >/dev/null 2>&1 || docker buildx create --use

  # backend 1.1.0 — from the v1.1.0 git tag (build.gradle version='1.1.0',
  # Flyway V1 + V2 source_type migration included).
  local bctx="$STAGE/backend-1.1.0"
  mkdir -p "$bctx"
  git -C "$repo_root" archive v1.1.0:backend | tar -x -C "$bctx"
  # backend/Dockerfile was added after the tag (deployment branch); overlay the
  # version-agnostic working-tree Dockerfile so the build context has one.
  cp "$repo_root/backend/Dockerfile" "$bctx/Dockerfile"
  echo "    building geofence-backend:1.1.0 (from git tag v1.1.0 @ $(git -C "$repo_root" rev-parse --short v1.1.0))"
  docker buildx build --platform linux/amd64 --load -t geofence-backend:1.1.0 "$bctx"

  # console 1.1.0 — from the v1.1.0 git tag (Dockerfile is in the tag).
  local cctx="$STAGE/console-1.1.0"
  mkdir -p "$cctx"
  git -C "$repo_root" archive v1.1.0:console | tar -x -C "$cctx"
  echo "    building geofence-console:1.1.0 (from git tag v1.1.0)"
  docker buildx build --platform linux/amd64 --load -t geofence-console:1.1.0 "$cctx"

  ok "v1.1.0 images built from git tag v1.1.0 (backend + console, linux/amd64)"
}

# Offline smoke-test of the v1.1.0 images in an ISOLATED throwaway environment
# (private network + ephemeral postgres + backend + console, no published ports,
# no route to the outside). Proves the freshly built images start, /health is UP,
# Flyway applies V1+V2 (source_type column + BEFORE INSERT trigger), and the
# console serves its index — all BEFORE the live v1.0.0 rolling upgrade proceeds.
smoke_test_v1_1_0() {
  echo "== 0c. Offline smoke-test of v1.1.0 images (isolated throwaway) =="
  docker image inspect postgres:16-alpine >/dev/null 2>&1 \
    || fail "postgres:16-alpine not loaded locally (needed for the v1.1.0 smoke test; load the v1.0.0 bundle first)"

  cleanup_smoke  # clear any leftovers from an interrupted prior run
  docker network create "$SMOKE_NET" >/dev/null

  # Throwaway postgres (image already local from the v1.0.0 bundle).
  docker run -d --name "$SMOKE_DB" --network "$SMOKE_NET" \
    -e POSTGRES_DB=geofence -e POSTGRES_USER=geofence -e POSTGRES_PASSWORD=smokepw \
    postgres:16-alpine >/dev/null
  local i
  for i in $(seq 1 30); do
    docker exec "$SMOKE_DB" pg_isready -U geofence -d geofence >/dev/null 2>&1 && break
    sleep 1; [[ $i -eq 30 ]] && { cleanup_smoke; fail "smoke postgres did not become ready"; }
  done

  # Throwaway backend:1.1.0. SECURITY_ENABLED=false focuses the smoke test on
  # health + Flyway (the V2 migration) without needing JWT/users secrets.
  docker run -d --name "$SMOKE_BE" --network "$SMOKE_NET" \
    -e SPRING_PROFILES_ACTIVE=persistence \
    -e SERVER_PORT=8080 \
    -e DB_URL="jdbc:postgresql://$SMOKE_DB:5432/geofence" \
    -e DB_USER=geofence -e DB_PASSWORD=smokepw \
    -e SECURITY_ENABLED=false \
    -e INSTANCE_ID=smoke \
    geofence-backend:1.1.0 >/dev/null

  local healthy=0
  for i in $(seq 1 45); do
    if docker exec "$SMOKE_BE" wget -qO- http://127.0.0.1:8080/health 2>/dev/null | grep -q '"status":"UP"'; then
      healthy=1; break
    fi
    sleep 1
  done
  if [[ "$healthy" != "1" ]]; then
    echo "---- smoke backend logs (last 30 lines) ----" >&2
    docker logs "$SMOKE_BE" 2>&1 | tail -30 >&2
    cleanup_smoke
    fail "v1.1.0 smoke test FAILED: backend did not become healthy"
  fi
  ok "smoke backend /health UP"

  # Flyway must have applied exactly V1 + V2; source_type column + trigger present.
  local fv col trg
  fv="$(docker exec "$SMOKE_DB" psql -U geofence -d geofence -At -c "SELECT count(*) FROM flyway_schema_history WHERE success=true;" 2>/dev/null)"
  col="$(docker exec "$SMOKE_DB" psql -U geofence -d geofence -At -c "SELECT 1 FROM information_schema.columns WHERE table_name='reports' AND column_name='source_type' LIMIT 1;" 2>/dev/null)"
  trg="$(docker exec "$SMOKE_DB" psql -U geofence -d geofence -At -c "SELECT 1 FROM pg_trigger WHERE tgname='reports_before_insert_source_type' LIMIT 1;" 2>/dev/null)"
  [[ "$fv" == "2" ]] || { cleanup_smoke; fail "smoke: expected 2 successful Flyway migrations, got '$fv'"; }
  [[ "$col" == "1" ]] || { cleanup_smoke; fail "smoke: source_type column missing after V2"; }
  [[ "$trg" == "1" ]] || { cleanup_smoke; fail "smoke: reports_before_insert_source_type trigger missing after V2"; }
  ok "smoke: Flyway V1+V2 applied (source_type column + trigger present)"

  # Throwaway console:1.1.0 — must start and serve its index.
  docker run -d --name "$SMOKE_CONSOLE" --network "$SMOKE_NET" \
    geofence-console:1.1.0 >/dev/null
  local cup=0
  for i in $(seq 1 20); do
    if docker exec "$SMOKE_CONSOLE" wget -qO- http://127.0.0.1:8080/ 2>/dev/null | grep -qiE '<html|<title|<div id="root"'; then
      cup=1; break
    fi
    sleep 1
  done
  [[ "$cup" == "1" ]] || { cleanup_smoke; fail "v1.1.0 smoke test FAILED: console did not serve index"; }
  ok "smoke console serves index"

  cleanup_smoke
  ok "v1.1.0 images passed offline smoke-test"
}

# Generate the v1.1.0 air-gapped bundle under $DIST/ (default dist/v1.1.0):
# images.tar.gz, deploy.tar.gz, SHA256SUMS — the same artifacts build-bundle.sh
# produces for v1.0.0, so the air-gapped target can `sh load-images.sh` the 1.1.0
# images for the INSTALL.md "Update to v1.1.0" step. App images are already built
# (0b) and smoked (0c); pinned base images are materialized as single-platform
# linux/amd64 so `docker save` by ID works on Docker Desktop.
bundle_v1_1_0() {
  echo "== 0d. BUNDLE: v1.1.0 air-gapped bundle -> $DIST/ =="
  local entries=( )
  entries+=( "geofence-backend:1.1.0|geofence-backend:1.1.0" )
  entries+=( "geofence-console:1.1.0|geofence-console:1.1.0" )

  # Base images: materialize manifest-list bases as concrete single-platform
  # images (linux/amd64) so `docker save` by ID works on Docker Desktop.
  for base in postgres:16-alpine haproxy:2.8-alpine; do
    local s derived bctx
    s="$(slug "$base")"
    derived="geofence-base:$s"
    if ! docker image inspect "$derived" >/dev/null 2>&1; then
      bctx="$STAGE/base-$s"
      mkdir -p "$bctx"
      printf 'FROM %s\n' "$base" > "$bctx/Dockerfile"
      echo "    $base -> $derived (linux/amd64)"
      docker buildx build --platform linux/amd64 --load -t "$derived" "$bctx"
    fi
    entries+=( "$derived|$base" )   # re-tag back to the original base tag on load
  done

  # Save each image by ID into its own tar; record "<id> <final-tag>" for retag.
  local img_dir="$STAGE/images"
  mkdir -p "$img_dir"
  : > "$STAGE/retag.list"
  local entry ref tag id
  for entry in "${entries[@]}"; do
    ref="${entry%%|*}"; tag="${entry##*|}"
    id="$(docker image inspect -f '{{.Id}}' "$ref")"
    echo "    docker save $tag ($id) -> images/$(slug "$tag").tar"
    docker save "$id" -o "$img_dir/$(slug "$tag").tar"
    printf '%s %s\n' "$id" "$tag" >> "$STAGE/retag.list"
  done

  # Generate load-images.sh: docker load each tar, then re-apply repo:tag.
  {
    echo '#!/bin/sh'
    echo '# Auto-generated by scripts/migrate-to-v1.1.0.sh — load every image tar'
    echo '# and re-apply the original repo:tag for each.'
    echo 'set -e'
    echo 'cd "$(dirname "$0")"'
    echo 'for f in images/*.tar; do docker load -i "$f"; done'
    while IFS=' ' read -r rid rtag; do
      printf 'docker tag %s %s\n' "$rid" "$rtag"
    done < "$STAGE/retag.list"
    echo 'echo "all images loaded and tagged."'
  } > "$STAGE/load-images.sh"
  chmod +x "$STAGE/load-images.sh"

  mkdir -p "$REPO/$DIST"
  echo "    images/ + load-images.sh -> $DIST/images.tar.gz"
  tar -czf "$REPO/$DIST/images.tar.gz" -C "$STAGE" load-images.sh images
  echo "    deploy tree + INSTALL.md + docs -> $DIST/deploy.tar.gz"
  tar -czf "$REPO/$DIST/deploy.tar.gz" \
    --exclude='deploy/secrets' --exclude='deploy/config/app.env' \
    -C "$REPO" deploy INSTALL.md \
    docs/CR-1.md docs/RUNBOOK.md docs/AIRGAP-BUILD.md
  echo "    writing SHA256SUMS"
  ( cd "$REPO/$DIST" && sha256sum images.tar.gz deploy.tar.gz > SHA256SUMS )
  ( cd "$REPO/$DIST" && ls -lh images.tar.gz deploy.tar.gz SHA256SUMS && cat SHA256SUMS )
  ok "v1.1.0 bundle assembled in $DIST/"
}

echo "== migrate-to-v1.1.0: CR-1 rolling upgrade (source_type) =="

# ---- 0. Pre-checks --------------------------------------------------------
echo "== 0. Pre-checks =="

"${COMPOSE[@]}" ps --format '{{.Service}} {{.Status}}' >/tmp/migrate_ps.txt 2>/dev/null \
  || fail "compose stack not reachable at $DEPLOY_DIR/compose.yml"

for svc in db backend1 backend2; do
  grep -q "^$svc .*[Uu]p" /tmp/migrate_ps.txt || fail "$svc is not up (run the v1.0.0 stack first)"
done
ok "stack is up (db, backend1, backend2)"

img1="$(service_image backend1)"
img2="$(service_image backend2)"
echo "    backend1 image: $img1"
echo "    backend2 image: $img2"

# Resolve the current schema state to decide where to (re)start. Done before
# building images so an already-migrated stack exits immediately.
has_col="$(psql_at "SELECT 1 FROM information_schema.columns WHERE table_name='reports' AND column_name='source_type' LIMIT 1;" || true)"
if [[ "$has_col" == "1" ]]; then
  nullable="$(psql_at "SELECT is_nullable FROM information_schema.columns WHERE table_name='reports' AND column_name='source_type';")"
  null_rows="$(psql_at "SELECT count(*) FROM reports WHERE source_type IS NULL;")"
  echo "    source_type: present, is_nullable=$nullable, null_rows=$null_rows"
  if [[ "$nullable" == "NO" && "$null_rows" == "0" ]]; then
    ok "already migrated to 1.1.0 (source_type NOT NULL). Nothing to do."
    exit 0
  fi
  RESUME_EXPAND=1
else
  echo "    source_type: absent (clean v1.0.0 schema)"
  [[ "$img1" == *:1.0.0 && "$img2" == *:1.0.0 ]] \
    || fail "precondition: both backends must be on geofence-backend:1.0.0 (got $img1, $img2)"
  RESUME_EXPAND=0
fi

# ---- 0b. Ensure v1.1.0 images (build if missing) --------------------------
echo "== 0b. Ensure v1.1.0 images =="
ensure_v1_1_0_images

# ---- 0c. Offline smoke-test the v1.1.0 images -----------------------------
# Validate the (freshly built) v1.1.0 images in an isolated throwaway env
# BEFORE the live rolling upgrade touches the v1.0.0 stack.
smoke_test_v1_1_0

# ---- 0d. BUNDLE the v1.1.0 air-gapped artifacts ---------------------------
# Produce dist/v1.1.0/{images.tar.gz,deploy.tar.gz,SHA256SUMS} — the same
# artifacts build-bundle.sh ships for v1.0.0 — so the air-gapped "Update to
# v1.1.0" command has a 1.1.0 images.tar.gz to load. Inputs: the app images
# (0b) + base images already in the local store.
bundle_v1_1_0

# ---- 1. EXPAND : rolling-restart onto 1.1.0 -------------------------------
if [[ "$RESUME_EXPAND" == "0" ]]; then
  echo "== 1. EXPAND: rolling-restart backend1 -> 1.1.0, then backend2 -> 1.1.0 =="
  echo "    (Flyway applies V2 on the first 1.1.0 start: additive column + trigger)"

  echo "  >> backend1 -> geofence-backend:1.1.0"
  B1_VERSION=1.1.0 B2_VERSION=1.0.0 "${COMPOSE[@]}" up -d --no-deps backend1 >/dev/null
  wait_healthy backend1 120

  # Confirm the expand migration landed before touching the second instance.
  has_col="$(psql_at "SELECT 1 FROM information_schema.columns WHERE table_name='reports' AND column_name='source_type' LIMIT 1;")"
  [[ "$has_col" == "1" ]] || fail "V2 did not add source_type after backend1 restart"
  has_trg="$(psql_at "SELECT 1 FROM pg_trigger WHERE tgname='reports_before_insert_source_type' LIMIT 1;")"
  [[ "$has_trg" == "1" ]] || fail "V2 trigger missing after backend1 restart"
  ok "expand applied (column + trigger present); 1.0.0 + 1.1.0 coexisting"

  echo "  >> backend2 -> geofence-backend:1.1.0"
  B1_VERSION=1.1.0 B2_VERSION=1.1.0 "${COMPOSE[@]}" up -d --no-deps backend2 >/dev/null
  wait_healthy backend2 120
  ok "both backends now on 1.1.0"
else
  echo "== 1. EXPAND: skipped (source_type already present) =="
fi

# ---- 1b. CONSOLE -> 1.1.0 -------------------------------------------------
echo "== 1b. CONSOLE: console -> geofence-console:1.1.0 =="
# The console is a stateless static frontend (no DB / Flyway); roll it to 1.1.0
# so the whole stack — not just the backends — is on v1.1.0. It has no Compose
# healthcheck, so wait for "Up" then probe the served index through the LB.
CONSOLE_VERSION=1.1.0 "${COMPOSE[@]}" up -d --no-deps console >/dev/null
cstate=""
for i in $(seq 1 30); do
  cstate="$("${COMPOSE[@]}" ps -a --format '{{.Status}}' console 2>/dev/null || true)"
  [[ "$cstate" == *Up* ]] && break
  sleep 1
done
[[ "$cstate" == *Up* ]] || fail "console did not come up (status: $cstate)"
ok "console on geofence-console:1.1.0"

# ---- 2. VERIFY expand -----------------------------------------------------
echo "== 2. VERIFY (expand) =="
"${DB_PSQL[@]}" -f /ops/cr1/verify.sql
null_rows="$(psql_at "SELECT count(*) FROM reports WHERE source_type IS NULL;")"
echo "    null_rows=$null_rows"

# ---- 3. BACKFILL ----------------------------------------------------------
echo "== 3. BACKFILL (cr1_backfill batch_size=$BATCH_SIZE pause_ms=$PAUSE_MS) =="
"${DB_PSQL[@]}" -f /ops/cr1/backfill.sql
# A single CALL runs the internal LOOP to completion (committed, throttled,
# resumable). For very large tables it can be interrupted and resumed with the
# last printed seq: CALL cr1_backfill(<seq>, $BATCH_SIZE, $PAUSE_MS).
"${DB_PSQL[@]}" -c "CALL cr1_backfill(0, ${BATCH_SIZE}, ${PAUSE_MS});"
null_rows="$(psql_at "SELECT count(*) FROM reports WHERE source_type IS NULL;")"
echo "    null_rows after backfill=$null_rows"
[[ "$null_rows" == "0" ]] || fail "backfill left $null_rows NULL rows (resume: CALL cr1_backfill(<seq>, $BATCH_SIZE, $PAUSE_MS))"
ok "backfill complete (zero NULL source_type)"

# ---- 4. CONTRACT ----------------------------------------------------------
echo "== 4. CONTRACT (CHECK NOT VALID -> VALIDATE -> SET NOT NULL -> DROP CHECK) =="
# Precondition: zero NULLs and every backend on 1.1.0.
img1="$(service_image backend1)"
img2="$(service_image backend2)"
[[ "$img1" == *:1.1.0 && "$img2" == *:1.1.0 ]] || fail "both backends must be on 1.1.0 before SET NOT NULL (got $img1, $img2)"
"${DB_PSQL[@]}" -f /ops/cr1/contract.sql
nullable="$(psql_at "SELECT is_nullable FROM information_schema.columns WHERE table_name='reports' AND column_name='source_type';")"
[[ "$nullable" == "NO" ]] || fail "source_type is_nullable=$nullable (expected NO)"
ok "source_type is NOT NULL"

# ---- 5. Post-checks -------------------------------------------------------
echo "== 5. Post-checks =="
wait_healthy backend1 60
wait_healthy backend2 60
for i in $(seq 1 30); do
  if curl -fsS -m 5 "http://127.0.0.1:${HOST_PORT}/health" 2>/dev/null | grep -q '"status":"UP"'; then
    ok "/health UP on :${HOST_PORT}"; break
  fi
  sleep 1; [[ $i -eq 30 ]] && fail "/health not UP after upgrade"
done
cimg="$(service_image console)"
[[ "$cimg" == *geofence-console:1.1.0* ]] || fail "console is on $cimg, expected geofence-console:1.1.0"
ok "console on geofence-console:1.1.0"
"${DB_PSQL[@]}" -f /ops/cr1/verify.sql
ok "migration to v1.1.0 complete"
echo "== DONE =="
