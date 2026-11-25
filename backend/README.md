# geofence-backend

Spring Boot 3 / Java 21 backend for the geofence alerting system.

## Local dev

```sh
./gradlew bootRun          # skeleton (in-memory stores, no DB)
./gradlew test             # default suite (no Docker needed)
SPRING_PROFILES_ACTIVE=persistence ./gradlew bootRun   # with PostgreSQL
```

## The users file is a deploy-time secret

`USERS_FILE` (property `geofence.users-file`) points at the users JSON — an
array of `{username, role, password}` shaped like
`deploy/config/users.example.json`. Plaintext passwords are bcrypt-hashed on
load by `geofence.security.UsersFileLoader`; already-`$2…` hashes are kept.
**Passwords, tokens and keys must not be committed to the repository, baked
into an image, or written to logs.**

In production the operator places a real `users.json` in `deploy/secrets/` and
the compose stack mounts it read-only at `/run/secrets/users.json`
(`USERS_FILE=/run/secrets/users.json` — see `deploy/compose.yml`). The Docker
image ships **no** users file: `bootJar` excludes `dev-users.json`
(`backend/build.gradle`), so starting the image without `USERS_FILE` fails fast
rather than silently running with leaked credentials.

### Local dev / test fixture

`src/main/resources/dev-users.json` is a **git-ignored** local fixture so the
skeleton and the integration tests (which log in with these credentials under
real RBAC) boot without a mounted secret. It is intentionally **not committed**
and **not packaged into the image**.

A fresh clone does not contain it — regenerate it locally before `bootRun`/tests:

```sh
# From the repo root. Either copy the committed no-password template and fill
# it in, or copy the sample fixture from the (git-ignored) candidate pack:
cp candidate-pack/seed-users.sample.json backend/src/main/resources/dev-users.json
# or
cp deploy/config/users.example.json backend/src/main/resources/dev-users.json
```

`UsersFileLoader` logs only the user count and the resource path — never the
passwords. When `USERS_FILE` is unset and RBAC is enabled, it emits a loud
warning that the bundled dev fixture is unsafe for production.

## Switching the persistence database (PostgreSQL → MariaDB / MySQL)

The `persistence` profile (`application.yml` + `geofence.config.PersistenceConfig`)
currently hard-targets **PostgreSQL 16**: the JDBC driver, the Flyway dialect
module, the Testcontainers image, and — most importantly — the SQL dialect of
the two Flyway migrations (`V1__baseline.sql`, `V2__source_type_expand.sql`)
and the JDBC stores (`geofence.store.jdbc.*`) are all PostgreSQL-specific.
There is **no abstract dialect layer**: switching databases is a port, not a
config flip. MySQL is *not* recommended (see “Why MariaDB over MySQL” below);
the rest of this section targets **MariaDB 10.5+** (10.3+ minimum for
sequences/identity), where the same ingest guarantees can be reproduced.

### What depends on PostgreSQL behaviour

| # | Where | PostgreSQL construct | Guarantee it provides |
|---|-------|----------------------|-----------------------|
| 1 | `V1` + `JdbcAssetStore.markSeen` / `openBatch` | `INSERT ... ON CONFLICT (report_id) DO NOTHING RETURNING report_id` | **R1 exactly-once**: a returned row = accepted, no row = duplicate. |
| 2 | `V1` partial unique index + `JdbcAlertStore.open` / `openBatch` | `CREATE UNIQUE INDEX ... WHERE status IN ('OPEN','CLAIMED')` and `ON CONFLICT (asset_id, zone_id) WHERE ... DO NOTHING RETURNING ...` | **R3 one-active-alert**: at most one OPEN/CLAIMED per asset+zone, race-free across two instances. |
| 3 | `V1` + `JdbcAssetStore.upsertCurrent` | `INSERT ... ON CONFLICT (asset_id) DO UPDATE SET ... WHERE assets.observed_at < excluded.observed_at` | **R2 event-time**: current position advances only when the new report is newer. |
| 4 | `V1` + `JdbcZonesPersister` / `JdbcUserStore` | `INSERT ... ON CONFLICT (key) DO UPDATE SET col = EXCLUDED.col` | Idempotent reference/user upsert so two instances can boot together. |
| 5 | `V1` | `BIGINT GENERATED ALWAYS AS IDENTITY`; `CREATE SEQUENCE alert_id_seq` + `DEFAULT ('A-' \|\| lpad(nextval(...)::text,4,'0'))` | Monotonic `seq` (also the keyset cursor for list endpoints) + human-readable `alert_id` seeded at `A-1001`. |
| 6 | `V1` | `TRUNCATE TABLE ... RESTART IDENTITY CASCADE`; `ALTER SEQUENCE ... RESTART WITH` | Test-only `reset()` that wipes and re-seeds identity/sequence in one statement. |
| 7 | `V1` | `TIMESTAMPTZ` | UTC-stored timestamps; `Timestamp.from(Instant)` round-trips losslessly. |
| 8 | `V1` | `CHECK` constraints (`lat`/`lon` range, `status`/`action`/`role` enums) | Domain validity enforced at the DB. |
| 9 | `V1` | PL/pgSQL `block_audit_modification()` + `BEFORE UPDATE/DELETE` triggers | **Append-only `alert_audit`** — UPDATE/DELETE rejected at the DB. |
| 10 | `V2` | PL/pgSQL `reports_set_source_type()` + `BEFORE INSERT` trigger; `geofence_source_type()` `IMMUTABLE` function | `source_type` derived on insert even when 1.0.0 backends omit it; read-side `coalesce(source_type, geofence_source_type(source))`. |
| 11 | `V2` | `SET lock_timeout='2s'`; `ALTER TABLE ... ADD COLUMN IF NOT EXISTS` (metadata-only) | Rolling, online, re-runnable additive migration with bounded lock waits. |
| 12 | build/runtime | `org.postgresql.Driver`, `flyway-database-postgresql`, Testcontainers `postgresql` | Driver + migration engine + test DB. |

