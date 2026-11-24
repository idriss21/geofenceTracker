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
