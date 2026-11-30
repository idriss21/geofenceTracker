# INSTALL — run the images in Docker (air-gapped)

Target: an air-gapped Linux x86_64 host with Docker Engine + Compose and only
`tar`, `gzip`, `cat`, `sha256sum`. Every image is `linux/amd64` and arrives in
`dist/` — nothing is built or pulled here.

Console (once running): **http://<host>:8080/**

## Bundle contents

    images.tar.gz    load-images.sh + all images (base + backend/console 1.0.0 & 1.1.0)
    deploy.tar.gz    deploy/ (compose.yml + config templates) + INSTALL.md + docs/
    SHA256SUMS       sha256 of both archives

Load **once** — every version is present, so starting and upgrading need no
further images.

## (a) Start v1.1.0 on an empty database — 5 commands

    # 1. verify
    sha256sum -c SHA256SUMS

    # 2. unpack the deploy tree and load ALL images (no pull)
    tar xzf deploy.tar.gz && tar xzf images.tar.gz && sh load-images.sh

    # 3. secrets (the users file goes in deploy/secrets/users.json)
    #    db_password : fixed deployment password ("geofence"). No length
    #                  requirement; must be IDENTICAL across both backends and
    #                  the db service, and unchanged across the v1.0.0 -> v1.1.0
    #                  upgrade (the postgres volume keeps its password).
    #    jwt_secret  : raw HS256 signing key, used verbatim (not base64-decoded),
    #                  >= 32 bytes, no trailing newline, single line. Must be
    #                  identical across both backends and unchanged across the
    #                  v1.0.0 -> v1.1.0 upgrade.
    #    jwt_secret uses only /dev/urandom + coreutils (tr, head); no openssl.
    #    LC_ALL=C keeps tr byte-oriented (needed on BSD tr; harmless on GNU).
    mkdir -p deploy/secrets && \
      printf '%s' 'geofence' > deploy/secrets/db_password && \
      LC_ALL=C tr -dc 'A-Za-z0-9' < /dev/urandom | head -c 48 > deploy/secrets/jwt_secret && \
      cp /path/to/operator/users.json deploy/secrets/users.json && \
      chmod 600 deploy/secrets/*

    # 4. non-secret config
    cp deploy/config/app.env.template deploy/config/app.env

    # 5. start the stack on v1.1.0
    cd deploy && B1_VERSION=1.1.0 B2_VERSION=1.1.0 CONSOLE_VERSION=1.1.0 docker compose up -d

A single `docker compose up -d` starts the whole stack: the database, the two
backend instances (backend1, backend2), the load balancer in front of them, and
the console. The API is reachable on port 8080 through the load balancer.

Wait for healthchecks (db -> backends -> lb):

    docker compose ps
    curl -s http://127.0.0.1:8080/health        # {"status":"UP"}

The **users file** (the real operator file) is `deploy/secrets/users.json`, mounted
read-only at runtime — never baked into an image. Its shape is shown in the shipped
`deploy/config/users.example.json`: a JSON array of `{ "username", "role", "password" }`
objects (roles: `INGEST`, `OPERATOR`, `SUPERVISOR`). Copy that file as a starting point
and replace every `CHANGE_ME_AT_DEPLOY` password:

    cp deploy/config/users.example.json deploy/secrets/users.json
    # edit deploy/secrets/users.json -> set real per-user passwords

`db_password` and `jwt_secret` are single-line, no-newline values in `deploy/secrets/`;
both backends and the db service read the same files, so do not regenerate them on
upgrade.

## (b) Start v1.0.0 on an empty database

The images are already loaded by (a). Point the same deploy tree at 1.0.0:

    cd deploy && B1_VERSION=1.0.0 B2_VERSION=1.0.0 CONSOLE_VERSION=1.0.0 docker compose up -d

## (c) Upgrade a running v1.0.0 -> v1.1.0 (one instance at a time)

No downtime, no long lock; run from `deploy/`. Images are already loaded by (a).

    # 0. baseline
    docker compose exec -T db psql -U geofence -d geofence -f /ops/cr1/verify.sql

    # 1. backend1 -> 1.1.0 (Flyway V2 adds nullable source_type + trigger)
    B1_VERSION=1.1.0 B2_VERSION=1.0.0 docker compose up -d --no-deps backend1
    docker compose ps backend1

    # 2. backend2 -> 1.1.0
    B1_VERSION=1.1.0 B2_VERSION=1.1.0 docker compose up -d --no-deps backend2
    docker compose ps backend2

    # 3. console -> 1.1.0 (stateless)
    CONSOLE_VERSION=1.1.0 docker compose up -d --no-deps console

    # 4. drain the old instances (30s grace; HAProxy redispatches in-flight)
    docker compose stop -t 30 backend1 backend2

    # 5. backfill source_type (resumable from the last printed seq)
    docker compose exec -T db psql -U geofence -d geofence -f /ops/cr1/backfill.sql
    docker compose exec -T db psql -U geofence -d geofence -c "CALL cr1_backfill(0, 10000, 50);"

    # 6. verify zero NULL, then contract (SET NOT NULL)
    docker compose exec -T db psql -U geofence -d geofence -f /ops/cr1/verify.sql
    docker compose exec -T db psql -U geofence -d geofence -f /ops/cr1/contract.sql
    docker compose exec -T db psql -U geofence -d geofence -f /ops/cr1/verify.sql

Full rationale and per-step rollback: `docs/CR-1.md`.
