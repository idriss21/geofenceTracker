# INSTALL — geofence air-gapped deployment

Target: an **air-gapped** Linux x86_64 host (2 vCPU, 6 GB, 20 GB) with Docker
Engine + Compose and only `tar`, `gzip`, `cat`, `sha256sum`. Nothing is built
or pulled here; every image is `linux/amd64` and arrives in the signed offline
bundle. The only tools used below are `docker`, `docker compose`, `tar`,
`gzip`, `cat`, `sha256sum`.

Console address once running: **http://\<host\>:8080/**

## Bundle contents

```
images.tar.gz    load-images.sh + images/*.tar (per-image, saved by ID), linux/amd64
deploy.tar.gz    deploy/ + INSTALL.md + docs/CR-1.md + docs/RUNBOOK.md + docs/AIRGAP-BUILD.md
SHA256SUMS       sha256 of every other file
```

## (a) Start version 1.1.0 on an empty database

Run from the directory that holds the three bundle files.

> **Images.** The image store must already contain `geofence-backend:1.1.0`
> and `geofence-console:1.1.0` (plus the pinned base images). `images.tar.gz`
> carries the app images for the versions in use; if your bundle was produced
> by `scripts/build-bundle.sh` it ships the 1.0.0 app images, so build/load the
> 1.1.0 images on a connected host first — `scripts/migrate-to-v1.1.0.sh` builds
> them from git tag `v1.1.0` (or ship a 1.1.0 patch bundle and `docker load`
> it) — then run the steps below.

```sh
# 1) Verify the bundle.
sha256sum -c SHA256SUMS

# 2) Extract the deploy tree.
tar xzf deploy.tar.gz

# 3) Load all images into the local image store (no pull). Each image was saved
#    by ID; load-images.sh loads every tar and re-applies the repo:tag.
tar xzf images.tar.gz
sh load-images.sh

# 4) Place the three secret files under deploy/secrets/ (read-only at runtime).
#    db_password : one line, the PostgreSQL password.
#    jwt_secret  : >= 32 bytes (base64), the JWT signing key.
#    users.json  : the REAL users file provided by the operator (different from
#                  any dev file). It goes in secrets/ and is mounted, never copied
#                  into an image.
mkdir -p deploy/secrets
cat > deploy/secrets/db_password <<'EOF'
<your-db-password>
EOF
cat > deploy/secrets/jwt_secret <<'EOF'
<your-jwt-secret>
EOF
cp /path/to/operator/users.json deploy/secrets/users.json
chmod 600 deploy/secrets/*
cp deploy/config/app.env.template deploy/config/app.env

# 5) Start the whole stack on 1.1.0.
cd deploy
B1_VERSION=1.1.0 B2_VERSION=1.1.0 CONSOLE_VERSION=1.1.0 docker compose up -d
```

Wait for all services to be healthy (gated by healthchecks: db → backends → lb):

```sh
docker compose ps
curl -s http://127.0.0.1:8080/health        # {"status":"UP"}
```

## (b) Start version 1.0.0 on an empty database

Identical to (a), but every version variable is `1.0.0`:

```sh
sha256sum -c SHA256SUMS
tar xzf deploy.tar.gz
tar xzf images.tar.gz && sh load-images.sh
# ...place the same three secrets under deploy/secrets/ and copy app.env...
cd deploy
B1_VERSION=1.0.0 B2_VERSION=1.0.0 CONSOLE_VERSION=1.0.0 docker compose up -d
```

## (c) Upgrade a running 1.0.0 to 1.1.0 (rolling, zero downtime)

Matches `docs/CR-1.md` exactly. Keep steady load running in another terminal
(e.g. `python3 replay.py --base-url http://<host>:8080 --speed 5`). Target:
**zero failed requests**.

> `scripts/migrate-to-v1.1.0.sh` automates this entire flow on a connected
> host: it builds the 1.1.0 images from git tag `v1.1.0`, runs an isolated
> smoke test against a throwaway stack, then performs steps 1–4 below and also
> rolls the stateless console onto `geofence-console:1.1.0`. The commands below
> are the manual, air-gapped equivalent.

```sh
cd deploy

# 0) Baseline check.
docker compose exec -T db psql -U geofence -d geofence -f /ops/cr1/verify.sql

# 1) Replace backend1 with 1.1.0. Its migration adds the nullable column +
#    BEFORE INSERT trigger (additive; 1.0.0 can live with it). Wait for healthy.
B1_VERSION=1.1.0 B2_VERSION=1.0.0 docker compose up -d --no-deps backend1
docker compose ps backend1

# 2) Replace backend2 with 1.1.0 the same way.
B1_VERSION=1.1.0 B2_VERSION=1.1.0 docker compose up -d --no-deps backend2
docker compose ps backend2

# 3) Drain each old instance before it stops (health -> 503 -> HAProxy
#    redispatches in-flight to the other). stop_grace_period is 30s.
docker compose stop -t 30 backend1
docker compose stop -t 30 backend2

# 4) Run the backfill (resumable; prints progress + last seq). Watch it.
#    backfill.sql creates the cr1_backfill procedure — it is NOT a Flyway
#    migration — so load it once before the first CALL.
docker compose exec -T db psql -U geofence -d geofence -f /ops/cr1/backfill.sql
docker compose exec -T db psql -U geofence -d geofence -c "CALL cr1_backfill(0, 10000, 50);"
# To resume from the last printed seq, e.g. 1234567:
#   docker compose exec -T db psql -U geofence -d geofence -c "CALL cr1_backfill(1234567, 10000, 50);"

# 5) Verify zero NULL rows and all instances on 1.1.0.
docker compose exec -T db psql -U geofence -d geofence -f /ops/cr1/verify.sql
# must_be_zero (Step 4 precondition) MUST read 0.

# 6) Apply the NOT NULL contract (no long table lock).
docker compose exec -T db psql -U geofence -d geofence -f /ops/cr1/contract.sql
docker compose exec -T db psql -U geofence -d geofence -f /ops/cr1/verify.sql
# is_nullable for source_type MUST read NO.
```

## Rollback (per step)

- After Step 1/2: redeploy 1.0.0 for that instance
  (`B1_VERSION=1.0.0 docker compose up -d --no-deps backend1`). 1.0.0 is still
  compatible with the nullable column + trigger.
- Before Step 6 only: the column stays nullable; nothing to undo.
- After Step 6 (`SET NOT NULL`): rolling the schema back means redeploying 1.0.0
  (which tolerates a nullable column) — see `docs/CR-1.md` for the full matrix.

## Notes

- Metrics are on port **9090** at `/metrics` **inside** the container network;
  the load balancer does **not** route them. Inspect with
  `docker compose exec backend1 wget -qO- http://127.0.0.1:9090/metrics`.
- No secret is baked into an image or committed to the repository. `secrets/`
  is git-ignored and operator-populated at deploy time.
