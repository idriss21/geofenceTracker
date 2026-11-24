-- cr1 contract: make source_type NOT NULL with no long table lock.
--
-- Precondition (MUST be verified by verify.sql first):
--   * zero rows with source_type IS NULL
--   * every backend instance is on 1.1.0
--
-- Method (each statement takes only a brief lock; lock_timeout guards it):
--   1. ADD CONSTRAINT ... CHECK (source_type IS NOT NULL) NOT VALID
--      -> metadata only, does NOT scan, does NOT block writes.
--   2. VALIDATE CONSTRAINT
--      -> scans the table but does NOT block writes.
--   3. ALTER COLUMN source_type SET NOT NULL
--      -> PostgreSQL skips the scan because a validated CHECK already proves it.
--   4. DROP the now-redundant CHECK.
--
-- Run:
--   docker compose exec -T db psql -U geofence -d geofence -f /ops/cr1/contract.sql
--
-- Rollback (only if NOT NULL was NOT yet applied): drop the constraint and
-- keep the column nullable. Once SET NOT NULL is applied, rolling back means
-- redeploying 1.0.0 (which tolerates a nullable column) — see docs/CR-1.md.

SET lock_timeout = '2s';

ALTER TABLE reports
    ADD CONSTRAINT reports_source_type_nn
        CHECK (source_type IS NOT NULL) NOT VALID;

VALIDATE CONSTRAINT reports_source_type_nn ON reports;

ALTER TABLE reports ALTER COLUMN source_type SET NOT NULL;

ALTER TABLE reports DROP CONSTRAINT reports_source_type_nn;

\echo 'contract.sql: source_type is now NOT NULL; redundant CHECK dropped.'
