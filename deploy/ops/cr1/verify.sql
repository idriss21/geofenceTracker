-- deploy/ops/cr1/verify.sql — CR-1 per-step checks. Run at each step of the
-- rolling upgrade (docs/CR-1.md / INSTALL.md section c):
--
--   docker compose exec -T db psql -U "$DB_USER" -d "$DB_NAME" -f /ops/cr1/verify.sql
\set lock_timeout '2s'

\echo '=== Step 1: column + trigger present ==='
SELECT column_name, data_type, is_nullable
  FROM information_schema.columns
 WHERE table_name = 'reports' AND column_name = 'source_type';

SELECT tgname, tgenabled
  FROM pg_trigger
 WHERE tgrelid = 'reports'::regclass
   AND tgname = 'reports_before_insert_source_type';

\echo '=== Trigger derives on insert (should be 4 rows, one per type) ==='
SELECT source, source_type
  FROM reports
 WHERE source_type IS NOT NULL
 GROUP BY source, source_type
 ORDER BY source_type
 LIMIT 8;

\echo '=== Backfill progress: rows still NULL (must be 0 before Step 4) ==='
SELECT count(*) AS null_rows FROM reports WHERE source_type IS NULL;

\echo '=== Correctness: any non-null source_type outside the 4 allowed values? ==='
SELECT count(*) AS bad_values
  FROM reports
 WHERE source_type IS NOT NULL
   AND source_type NOT IN ('SATELLITE','GROUND','MOBILE','UNKNOWN');

\echo '=== Step 4: NOT NULL enforced? (is_nullable must be NO after contract.sql) ==='
SELECT column_name, is_nullable
  FROM information_schema.columns
 WHERE table_name = 'reports' AND column_name = 'source_type';

\echo '=== Derived counts by source_type ==='
SELECT source_type, count(*) AS n
  FROM reports
 GROUP BY source_type
 ORDER BY source_type;
