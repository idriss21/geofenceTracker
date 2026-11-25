# CR-1 — `source_type` on every stored report (1.0.0 → 1.1.0)

Every stored report gains `source_type`: `SAT*`→SATELLITE, `GND*`→GROUND,
`MOB*`→MOBILE, anything else or no `source`→UNKNOWN. The `reports` table holds
~500M rows and receives writes continuously. The upgrade is live, one backend
instance at a time, with **no downtime, no failed requests, no long table lock**,
and a rollback after every step.

## Steps (in order)

### Step 1 — Expand (shipped only in the 1.1.0 tag, Flyway `V2`)
- **What:** `ALTER TABLE reports ADD COLUMN source_type varchar(16)` (nullable, no
  default — metadata-only, no rewrite) + a `BEFORE INSERT` trigger that sets
  `source_type` from `source`. The column is `varchar(16)` (longest value
  `SATELLITE` = 9 chars); see `V2__source_type_expand.sql`.
- **Locks:** `ADD COLUMN` = metadata-only, no writer conflict. `CREATE TRIGGER`
  briefly takes a lock that conflicts with writers.
- **Guard:** `SET lock_timeout='2s'`; retry the migration if it fails
  (`flyway repair`, then re-run). Applied by Flyway at the first 1.1.0 start-up.
- **Verify:** `deploy/ops/cr1/verify.sql` — column present, trigger `tgenabled`.
- **Rollback:** `DROP TRIGGER … ; DROP FUNCTION … ; ALTER TABLE … DROP COLUMN source_type;`

### Step 2 — Deploy 1.1.0 one instance at a time
- **What:** `docker compose up -d --no-deps backend1` with `B1_VERSION=1.1.0`;
  wait healthy; then `backend2`. 1.1.0 reads `coalesce(source_type, <derived>)`.
- **Locks:** none on the DB.
- **Verify:** `docker compose ps` (both healthy on 1.1.0); `docker compose images`.
- **Rollback:** redeploy 1.0.0 for that instance (still compatible — column is
  nullable and the trigger writes correct rows for 1.0.0 inserts too).

### Step 3 — Backfill (`deploy/ops/cr1/backfill.sql`)
- **What:** `CALL cr1_backfill(from_seq, batch_size, pause_ms)`. Updates
  `WHERE seq > last AND seq <= last + batch AND source_type IS NULL`, commits
  after each batch, sleeps `pause_ms` between batches, prints progress + last
  `seq`, and aborts only the contended batch on `lock_timeout` (retry same window).
- **Batch:** ~10 000 rows. **Resumable:** restart from the last printed `seq`.
  **Safe to run twice:** `source_type IS NULL` skips filled rows.
- **Duration:** ~500M rows @ ~20 000 rows/s ≈ **7 hours**.
- **WAL/replication:** every UPDATE is a full-row WAL record (PostgreSQL logs
  the row, not the column). Expect WAL volume proportional to rows × row size;
  on a replica this is replayed as UPDATEs — throttle `pause_ms` so the replica
  keeps up and live p95 stays within ~20 % of normal.
- **Verify:** `verify.sql` — `null_rows` decreasing to 0; `must_be_zero` = 0.
- **Rollback:** stop the `CALL`; filled rows are harmless (still nullable).

### Step 4 — Contract (`deploy/ops/cr1/contract.sql`)
- **Precondition (MUST be true):** zero `source_type IS NULL` rows **and** every
  instance on 1.1.0.
- **What:** `ADD CONSTRAINT reports_source_type_nn CHECK (source_type IS NOT
  NULL) NOT VALID` (metadata, no scan, no write block) → `VALIDATE CONSTRAINT`
  (scans, does **not** block writes) → `ALTER COLUMN source_type SET NOT NULL`
  (PostgreSQL skips the scan because the validated CHECK already proves it) →
  `DROP CONSTRAINT`.
- **Locks:** each statement takes only a brief relation lock; `lock_timeout='2s'`.
- **Verify:** `verify.sql` — `is_nullable` = `NO`.
- **Rollback:** before `SET NOT NULL`, drop the constraint and keep nullable.
  After `SET NOT NULL`, rollback = redeploy 1.0.0 (tolerates nullable column).

## No new index
The `?sourceType=` track filter is always combined with an asset, so the
existing `(asset_id, observed_at, report_id)` index is sufficient. No index is
added on the 500M-row table.

## Record
- Backfill rate and total duration are recorded here after the rehearsal:
  - rate: ___ rows/s, duration: ___ h, pause_ms: ___, batch: ___.
- Rolling-upgrade rehearsal: failed requests = **0** at ___ req/s mixed load;
  p95 during upgrade within ___ % of normal.
