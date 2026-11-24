-- cr1 verify: counts and checks for each CR-1 step. Run before and after each.
--
--   docker compose exec -T db psql -U geofence -d geofence -f /ops/cr1/verify.sql

\echo '== Step 1: column + BEFORE INSERT trigger present =='
SELECT column_name, data_type, is_nullable
  FROM information_schema.columns
 WHERE table_name = 'reports' AND column_name = 'source_type';

SELECT tgname, tgenabled
  FROM pg_trigger
 WHERE tgname = 'reports_set_source_type_bi';

\echo ''
\echo '== Step 2: instances on 1.1.0 (cross-check with: docker compose ps) =='
-- No SQL can see image versions; confirm via `docker compose images` on the host.

\echo ''
\echo '== Step 3: backfill progress =='
SELECT count(*)                                   AS total_rows,
       count(*) FILTER (WHERE source_type IS NULL) AS null_rows,
       count(*) FILTER (WHERE source_type IS NOT NULL) AS filled_rows,
       count(*) FILTER (WHERE source_type = 'SATELLITE') AS satellite,
       count(*) FILTER (WHERE source_type = 'GROUND')    AS ground,
       count(*) FILTER (WHERE source_type = 'MOBILE')    AS mobile,
       count(*) FILTER (WHERE source_type = 'UNKNOWN')   AS unknown
  FROM reports;

\echo ''
\echo '== Step 4 precondition: MUST be zero before contract.sql =='
SELECT count(*) AS must_be_zero FROM reports WHERE source_type IS NULL;

\echo ''
\echo '== Step 4: NOT NULL in place (is_nullable must be NO) =='
SELECT is_nullable
  FROM information_schema.columns
 WHERE table_name = 'reports' AND column_name = 'source_type';

\echo ''
\echo '== Trigger sanity: an INSERT must not leave source_type NULL =='
-- (informational; the trigger enforces it for new rows.)
