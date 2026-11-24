-- V2__source_type_expand.sql  —  CR-1, version 1.1.0
--
-- Adds a nullable `source_type` column to `reports` plus a BEFORE INSERT
-- trigger that derives it from `source`. This is the "expand" step of the
-- rolling upgrade described in docs/CR-1.md:
--   * additive only — no table rewrite, no default, no NOT NULL, no CHECK;
--   * a 1.0.0 instance can keep reading/writing the table unchanged (it simply
--     ignores the new column), so 1.0.0 and 1.1.0 coexist during the upgrade;
--   * the backfill (filling `source_type` on the ~500M pre-existing rows) and
--     the final NOT NULL step are NOT part of this migration — they are manual
--     scripts under deploy/ops/cr1/, run by the operator.
--
-- Locking: ALTER TABLE ... ADD COLUMN (nullable, no default) is metadata-only
-- in PostgreSQL and takes only a brief lock. CREATE FUNCTION takes no table
-- lock. CREATE TRIGGER needs a lock that briefly conflicts with writers, so we
-- set a short `lock_timeout` (2s) for the whole migration; Flyway will retry a
-- migration that fails with a lock_timeout error (spring.flyway.lock-retry-
-- timeout > 0), and the statement is idempotent enough to re-run.
SET lock_timeout = '2s';

-- 1. New nullable column. IF NOT EXISTS keeps the migration re-runnable.
ALTER TABLE reports ADD COLUMN IF NOT EXISTS source_type VARCHAR(16);

-- 2. Immutable derivation function. Shared by the trigger and the read-side
--    `coalesce(source_type, geofence_source_type(source))` fallback.
CREATE OR REPLACE FUNCTION geofence_source_type(p_source TEXT)
RETURNS TEXT
LANGUAGE sql
IMMUTABLE
AS $$
    SELECT CASE
             WHEN p_source LIKE 'SAT%' THEN 'SATELLITE'
             WHEN p_source LIKE 'GND%' THEN 'GROUND'
             WHEN p_source LIKE 'MOB%' THEN 'MOBILE'
             ELSE 'UNKNOWN'
           END
$$;

-- 3. BEFORE INSERT trigger: fill `source_type` from `source` when the inserter
--    (a 1.0.0 backend) omitted it. 1.1.0 also omits it and lets the trigger set
--    it, so both versions behave identically on insert.
CREATE OR REPLACE FUNCTION reports_set_source_type()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    IF NEW.source_type IS NULL THEN
        NEW.source_type := geofence_source_type(NEW.source);
    END IF;
    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS reports_before_insert_source_type ON reports;
CREATE TRIGGER reports_before_insert_source_type
    BEFORE INSERT ON reports
    FOR EACH ROW
    EXECUTE FUNCTION reports_set_source_type();
