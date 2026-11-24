-- V3__source_type_expand.sql — CR-1 Step 1 (ships only in the 1.1.0 tag).
--
-- Additive only: a nullable `source_type` column (metadata-only, no default,
-- no table rewrite) plus a BEFORE INSERT trigger that derives it from
-- `source`. 1.0.0 instances keep writing correct rows because the trigger
-- fires for every INSERT regardless of which version issued it.
--
-- Run with a short lock_timeout and retry. ADD COLUMN is metadata-only (no
-- writer conflict). Creating the trigger briefly takes a lock that conflicts
-- with writers; under load it may need a retry. If Flyway marks this migration
-- failed, run `flyway repair` (or drop the half-applied objects) and retry.
--
-- Roll back (CR-1 Step 1 reverse):
--   DROP TRIGGER IF EXISTS reports_set_source_type_bi ON reports;
--   DROP FUNCTION IF EXISTS reports_set_source_type();
--   ALTER TABLE reports DROP COLUMN IF EXISTS source_type;

SET lock_timeout = '2s';

ALTER TABLE reports ADD COLUMN source_type text;

CREATE OR REPLACE FUNCTION reports_set_source_type()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
  IF NEW.source IS NULL THEN
    NEW.source_type := 'UNKNOWN';
  ELSIF NEW.source LIKE 'SAT%' THEN
    NEW.source_type := 'SATELLITE';
  ELSIF NEW.source LIKE 'GND%' THEN
    NEW.source_type := 'GROUND';
  ELSIF NEW.source LIKE 'MOB%' THEN
    NEW.source_type := 'MOBILE';
  ELSE
    NEW.source_type := 'UNKNOWN';
  END IF;
  RETURN NEW;
END;
$$;

CREATE TRIGGER reports_set_source_type_bi
  BEFORE INSERT ON reports
  FOR EACH ROW
  EXECUTE FUNCTION reports_set_source_type();

RESET lock_timeout;
