# RUNBOOK — geofence on-call (one page)

Use only what exists inside the environment: container logs, `/health`,
Prometheus metrics on port **9090** (inside the container network), and SQL
through `docker compose exec -T db psql -U geofence -d geofence`.

## Quick status

```sh
cd deploy
docker compose ps                                      # service health
docker compose exec backend1 wget -qO- http://127.0.0.1:8080/health
docker compose exec backend1 wget -qO- http://127.0.0.1:9090/metrics
docker compose logs --tail=200 lb
```

## Case 1 — slow ingest

1. Metrics (port 9090, `/metrics`): check `ingest_lines_per_second`,
   `ingest_batch_duration_seconds`, `ingest_accepted_total`,
   `ingest_duplicates_total`, `ingest_rejected_total`. If line rate is high but
   accepted is low, duplicates/rejects are the cause.
2. DB pool: `hikaricp_connections_active`, `hikaricp_connections_pending`,
   `hikaricp_connections_timeout_total`. Pending + timeouts ⇒ pool saturated
   (raise `maximum-pool-size` carefully — two instances share one PostgreSQL).
3. DB locks:
   ```sh
   docker compose exec -T db psql -U geofence -d geofence -c \
   "select pid, state, wait_event_type, wait_event, query from pg_stat_activity where state <> 'idle';"
   ```
4. Throttle ingest at the source (replay `--speed`) before raising limits.

## Case 2 — console stops updating

The console reads alerts via the SSE stream `/api/v1/stream/alerts`.
1. LB log: `docker compose logs --tail=200 lb` — look for the stream path and
   `backend1/backend2` going DOWN (drain) without `redispatch`.
2. Backend health: both backends `UP`? `curl http://<host>:8080/health`.
3. Audit trail — are alert changes still being written?
   ```sh
   docker compose exec -T db psql -U geofence -d geofence -c \
   "select alert_id, action, at from alert_audit order by seq desc limit 20;"
   ```
   If rows keep appearing, the backend is fine and the issue is the stream path
   (LB timeout tunnel / buffering) or the browser connection.

## Case 3 — a claim hangs

A `POST /api/v1/alerts/{id}/claim` that never returns is almost always a
blocked statement.
1. Find blocked statements and the blockers:
   ```sh
   docker compose exec -T db psql -U geofence -d geofence -c \
   "select pid, state, wait_event_type, query from pg_stat_activity where wait_event_type='Lock';"
   docker compose exec -T db psql -U geofence -d geofence -c \
   "select locktype, relation::regclass, mode, granted, pid from pg_locks where not granted;"
   ```
2. Claim path is one conditional `UPDATE alerts … WHERE alert_id=? AND
   status='OPEN'`; a long lock usually means another tx holds an ExclusiveLock
   on the same alert row. Resolve the blocker (cancel `pid` with
   `pg_terminate_backend`) rather than restarting the instance.
3. Metric to watch: `claim_duration_seconds`.

## Case 4 — alerts panel is blank / collapsed

The alerts panel (`AlertPanel`) is a flex column beside the map. On console
images built before the fix it used the default `flex-shrink: 1` and the alert
list had no `min-height: 0`, so when the side column overflowed the panel was
crushed to ~0 height and looked like it had vanished — even though the SSE
stream and the backends were healthy. The fix is CSS only
(`console/src/styles.css`): `.alert-panel { flex-shrink: 0 }` and
`.alert-list { flex: 1 1 auto; min-height: 0 }`.

1. Rule out a backend/stream problem first (Case 2): the `alert_audit` trail
   keeps growing and both backends are `UP`. If so, the disappearing panel is a
   UI/layout issue, not a data issue.
2. Which console image is running?
   ```sh
   docker compose images console
   ```
   The fix ships in the `v1.0.0` and `v1.1.0` tags. If the running image
   predates those tags, that is the cause.
3. Rebuild and redeploy the console from the tag (stateless static frontend,
   no DB involved):
   ```sh
   docker compose build --no-cache console
   docker compose up -d console
   ```
4. Hard-reload the browser. `index.html` is served `no-cache`, but a stale tab
   can still hold an old JS bundle.

## Rolling upgrade (zero failed requests)

Follow `INSTALL.md` part (c) and `docs/CR-1.md` exactly. Drain each instance
with `docker compose stop -t 30 backendN` (health→503→HAProxy redispatch→other
instance). Keep steady load running; target zero failed requests.
