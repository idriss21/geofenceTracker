#!/usr/bin/env bash
# build-bundle.sh — build the v1.0.0 images from the v1.0.0 git tag, package an
# air-gapped bundle into dist/, then deploy the stack on Docker — all in one
# execution.
#
# Flow (top to bottom):
#   0. PRE-FLIGHT  validate the operator users file exists + tools + git tag.
#                  The users file is REQUIRED and checked FIRST, before any work.
#   1. BUILD       geofence-backend:1.0.0 + geofence-console:1.0.0 for
#                  linux/amd64 from git tag v1.0.0 (via `git archive`, not the
#                  working tree), plus the pinned base images materialized as
#                  single-platform images. All are --load-ed into Docker.
#   2. BUNDLE      docker save every image into dist/images.tar.gz, tar the
#                  deploy tree + docs into dist/deploy.tar.gz, write SHA256SUMS.
#   3. DEPLOY      tear down any existing stack (+ DB volume) for a clean
#                  schema, place secrets, bring up the v1.0.0 compose stack,
#                  and wait for /health UP.
#
# The v1.1.0 upgrade is NOT part of this script — scripts/migrate-to-v1.1.0.sh
# owns building the 1.1.0 images and the zero-downtime rolling upgrade.
#
# backend/Dockerfile was added after the v1.0.0 tag (deployment branch); it is
# version-agnostic and overlaid from the working tree. console/Dockerfile ships
# in the tag.
#
# Prereqs: docker with buildx, git, tar, gzip, sha256sum, sed, curl.
#
# Usage:
#   scripts/build-bundle.sh <users.json>
#   HOST_PORT=8080 scripts/build-bundle.sh users.json
set -euo pipefail

# ---------------------------------------------------------------------------
# Config
# ---------------------------------------------------------------------------
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO="${GEOFENCE_REPO:-$(cd "$SCRIPT_DIR/.." && pwd)}"
DIST="${DIST:-dist}"
HOST_PORT="${HOST_PORT:-8080}"
USERS_FILE="${1:-}"

# Temp build stage, removed on exit. Each ENTRIES element is
# "<save-ref>|<final-tag>": we `docker save` by ID, then load-images.sh re-applies
# the final-tag on the target machine.
STAGE="$(mktemp -d -t geofence-bundle.XXXXXX)"
ENTRIES=( )

cleanup() { rm -rf "$STAGE"; }
trap cleanup EXIT

# ---------------------------------------------------------------------------
# Helpers
# ---------------------------------------------------------------------------
ok()      { echo "  ok: $*"; }
fail()    { echo "FAIL: $*" >&2; exit 1; }
require() { command -v "$1" >/dev/null 2>&1 || fail "missing required tool: $1"; }
slug()    { printf '%s' "$1" | sed 's#[/:]#_#g'; }

# build_image_from_tag <tag-path> <dockerfile-src|-> <image-tag>
#   Extract <tag-path> from git tag v1.0.0 into a fresh context, optionally
#   overlay a working-tree Dockerfile, build for linux/amd64, and --load it.
build_image_from_tag() {
  local tag_path="$1" dockerfile_src="$2" image_tag="$3"
  local ctx="$STAGE/$(slug "$image_tag")"
  mkdir -p "$ctx"
  git -C "$REPO" archive "v1.0.0:$tag_path" | tar -x -C "$ctx"
  [[ -z "$dockerfile_src" ]] || cp "$dockerfile_src" "$ctx/Dockerfile"
  echo ">>   $image_tag  (from git tag v1.0.0:$tag_path)"
  docker buildx build --platform linux/amd64 --load -t "$image_tag" "$ctx"
  ENTRIES+=( "$image_tag|$image_tag" )
}

# ===========================================================================
# 0. PRE-FLIGHT — users file (FIRST), tools, git tag
# ===========================================================================
require docker; require git; require tar; require gzip
require sha256sum; require sed; require curl

# buildx can target linux/amd64 on any host (incl. Apple Silicon).
docker buildx inspect default >/dev/null 2>&1 || docker buildx create --use

# The users file is required and checked before any work is done.
[[ -n "$USERS_FILE" ]] || fail "usage: $0 <users.json>"
[[ -f "$USERS_FILE" ]] || fail "users file not found: $USERS_FILE"

git -C "$REPO" rev-parse --verify --quiet "refs/tags/v1.0.0" >/dev/null \
  || fail "git tag v1.0.0 not found in $REPO"

echo ">> users file: $USERS_FILE"
echo ">> repo:       $REPO  (v1.0.0 @ $(git -C "$REPO" rev-parse --short v1.0.0))"
echo

# ===========================================================================
# 1. BUILD — v1.0.0 images from the v1.0.0 git tag
# ===========================================================================
echo ">> BUILD: v1.0.0 deployment images (pre-CR-1; no source_type migration)"

# backend: source from the tag, Dockerfile overlaid from the working tree
# (it was added after the tag and is version-agnostic).
build_image_from_tag "backend" "$REPO/backend/Dockerfile" "geofence-backend:1.0.0"
# console: source + Dockerfile both come from the tag.
build_image_from_tag "console" "" "geofence-console:1.0.0"

# Base images: manifest-list bases must be materialized as concrete
# single-platform images so `docker save` works on Docker Desktop.
echo ">>   base images -> single-platform (linux/amd64)"
for base in postgres:16-alpine haproxy:2.8-alpine; do
  s="$(slug "$base")"
  derived="geofence-base:$s"
  ctx="$STAGE/base-$s"
  mkdir -p "$ctx"
  printf 'FROM %s\n' "$base" > "$ctx/Dockerfile"
  echo ">>     $base -> $derived"
  docker buildx build --platform linux/amd64 --load -t "$derived" "$ctx"
  ENTRIES+=( "$derived|$base" )   # re-tag back to the original base tag on load
done
ok "images built + loaded into Docker"
echo

# ===========================================================================
# 2. BUNDLE — save images + deploy tree into dist/
# ===========================================================================
echo ">> BUNDLE: assemble air-gapped bundle into $DIST/"

# Save each image by ID into its own tar; record "<id> <final-tag>" for retag.
img_dir="$STAGE/images"
mkdir -p "$img_dir"
: > "$STAGE/retag.list"
for entry in "${ENTRIES[@]}"; do
  ref="${entry%%|*}"; tag="${entry##*|}"
  id="$(docker image inspect -f '{{.Id}}' "$ref")"
  echo ">>   docker save $tag ($id) -> images/$(slug "$tag").tar"
  docker save "$id" -o "$img_dir/$(slug "$tag").tar"
  printf '%s %s\n' "$id" "$tag" >> "$STAGE/retag.list"
done

# Generate load-images.sh: docker load each tar, then re-apply repo:tag.
{
  echo '#!/bin/sh'
  echo '# Auto-generated by scripts/build-bundle.sh — load every image tar and'
  echo '# re-apply the original repo:tag for each.'
  echo 'set -e'
  echo 'cd "$(dirname "$0")"'
  echo 'for f in images/*.tar; do docker load -i "$f"; done'
  while IFS=' ' read -r id tag; do
    printf 'docker tag %s %s\n' "$id" "$tag"
  done < "$STAGE/retag.list"
  echo 'echo "all images loaded and tagged."'
} > "$STAGE/load-images.sh"
chmod +x "$STAGE/load-images.sh"

mkdir -p "$REPO/$DIST"
echo ">>   images/ + load-images.sh -> $DIST/images.tar.gz"
tar -czf "$REPO/$DIST/images.tar.gz" -C "$STAGE" load-images.sh images
echo ">>   deploy tree + INSTALL.md + docs -> $DIST/deploy.tar.gz"
tar -czf "$REPO/$DIST/deploy.tar.gz" \
  --exclude='deploy/secrets' --exclude='deploy/config/app.env' \
  -C "$REPO" deploy INSTALL.md \
  docs/CR-1.md docs/RUNBOOK.md docs/AIRGAP-BUILD.md
echo ">>   writing SHA256SUMS"
( cd "$REPO/$DIST" && sha256sum images.tar.gz deploy.tar.gz > SHA256SUMS )
( cd "$REPO/$DIST" && ls -lh images.tar.gz deploy.tar.gz SHA256SUMS && cat SHA256SUMS )
ok "bundle assembled"
echo

# ===========================================================================
# 3. DEPLOY — bring up the v1.0.0 stack
# ===========================================================================
echo ">> DEPLOY: bring up the v1.0.0 stack"

# 3a. Tear down any existing stack + DB volume for a clean schema.
if [ -f "$REPO/deploy/compose.yml" ]; then
  ( cd "$REPO/deploy" && docker compose down -v --remove-orphans 2>/dev/null || true )
fi

# 3b. Place secrets (operator users file) + non-secret config.
mkdir -p "$REPO/deploy/secrets"
printf '%s' "${DB_PASSWORD:-change-me-db}" > "$REPO/deploy/secrets/db_password"
printf '%s' "${JWT_SECRET:-change-me-jwt-secret-32-bytes-min}" > "$REPO/deploy/secrets/jwt_secret"
cp "$USERS_FILE" "$REPO/deploy/secrets/users.json"
chmod 600 "$REPO/deploy/secrets/"*
cp "$REPO/deploy/config/app.env.template" "$REPO/deploy/config/app.env"
ok "secrets placed"

# 3c. Start the stack on v1.0.0 (images are already loaded from the BUILD step).
( cd "$REPO/deploy" && B1_VERSION=1.0.0 B2_VERSION=1.0.0 CONSOLE_VERSION=1.0.0 docker compose up -d )
ok "compose up (v1.0.0)"

# 3d. Wait for /health UP (confirms the deploy came up).
for i in $(seq 1 60); do
  if curl -fsS "http://127.0.0.1:${HOST_PORT}/health" | grep -q '"status":"UP"'; then
    ok "/health UP"; break
  fi
  sleep 1
  [[ $i -eq 60 ]] && fail "/health did not come up"
done

echo
echo "== v1.0.0 BUILD + BUNDLE + DEPLOY DONE =="
echo "    Stack is up on v1.0.0."
echo "    To upgrade to v1.1.0, run separately: scripts/migrate-to-v1.1.0.sh"
