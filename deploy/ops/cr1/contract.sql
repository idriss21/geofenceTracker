-- deploy/ops/cr1/contract.sql — CR-1, Step 4: make source_type NOT NULL.
--
-- Run AFTER the backfill (verify.sql shows zero NULL rows) AND after every
-- instance is on 1.1.0. Run by hand:
--
--   docker compose exec -T db psql -U "$DB_USER" -d "$DB_NAME" -f /ops/cr1/contract.sql
--
-- Preconditions (verify.sql must confirm):
--   * count(*) WHERE source_type IS NULL = 0   (backfill finished)
--   * every backend instance is 1.1.0          (no 1.0.0 writer left)
--
-- What it locks / for how long
--   Each statement takes only a brief relation lock; lock_timeout = 2s so a
--   statement that hits a live writer aborts instead of queueing, and can be
--   re-run.
--
--   1. ADD CONSTRAINT ... CHECK (source_type IS NOT NULL) NOT VALID
--      metadata-only (NOT VALID skips the scan); brief lock.
--   2. VALIDATE CONSTRAINT — scans all rows but does NOT block writes; the
--      check is enforced only for new writes during the scan.
--   3. ALTER COLUMN source_type SET NOT NULL — PostgreSQL reuses the validated
--      CHECK and skips the full scan; brief lock.
--   4. DROP the now-redundant CHECK; brief lock.
--
-- How it is rolled back
--   ALTER TABLE reports ALTER COLUMN source_type DROP NOT NULL;
--   (the column stays; reads are unchanged.)
SET lock_timeout = '2s';

ALTER TABLE reports
    ADD CONSTRAINT reports_source_type_nn CHECK (source_type IS NOT NULL) NOT VALID;

SET lock_timeout = '2s';
ALTER TABLE reports VALIDATE CONSTRAINT reports_source_type_nn;

SET lock_timeout = '2s';
ALTER TABLE reports ALTER COLUMN source_type SET NOT NULL;

SET lock_timeout = '2s';
ALTER TABLE reports DROP CONSTRAINT reports_source_type_nn;
