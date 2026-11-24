-- cr1 backfill: resumable, throttled PL/pgSQL procedure.
--
-- Fills source_type for existing rows (the BEFORE INSERT trigger set in §4.4
-- Step 1 covers new rows). Updates in batches keyed by the monotonic `seq`,
-- commits after each batch, sleeps between batches, reports progress, and is
-- safe to run twice (WHERE source_type IS NULL skips already-filled rows).
--
-- Run:
--   docker compose exec -T db psql -U geofence -d geofence -f /ops/cr1/backfill.sql
--   docker compose exec -T db psql -U geofence -d geofence -c "CALL cr1_backfill(0, 10000, 50);"
--
-- Resume from the last printed seq (e.g. 1234567):
--   docker compose exec -T db psql -U geofence -d geofence -c "CALL cr1_backfill(1234567, 10000, 50);"
--
-- Expected duration: ~500M rows at ~20 000 rows/s ≈ 7 hours (see docs/CR-1.md).
-- A short lock_timeout means a contended batch aborts that batch only; the
-- procedure prints the failure and continues with the same window on retry.

CREATE OR REPLACE PROCEDURE cr1_backfill(
  p_from_seq   BIGINT DEFAULT 0,
  p_batch_size INTEGER DEFAULT 10000,
  p_pause_ms   INTEGER DEFAULT 50
) LANGUAGE plpgsql AS $$
DECLARE
  v_last      BIGINT := p_from_seq;
  v_max_seq   BIGINT;
  v_upper     BIGINT;
  v_updated   INTEGER;
  v_lockwaits INTEGER;
  v_batch_ms  NUMERIC;
  v_done      BIGINT := 0;
BEGIN
  SET lock_timeout = '2s';

  LOOP
    SELECT max(seq) INTO v_max_seq FROM reports;
    EXIT WHEN v_max_seq IS NULL OR v_last >= v_max_seq;

    v_upper := least(v_last + p_batch_size, v_max_seq);

    BEGIN
      WITH upd AS (
        UPDATE reports
           SET source_type = CASE
               WHEN source IS NULL        THEN 'UNKNOWN'
               WHEN source LIKE 'SAT%'    THEN 'SATELLITE'
               WHEN source LIKE 'GND%'    THEN 'GROUND'
               WHEN source LIKE 'MOB%'    THEN 'MOBILE'
               ELSE 'UNKNOWN'
             END
         WHERE seq > v_last AND seq <= v_upper AND source_type IS NULL
         RETURNING 1
      )
      SELECT count(*) INTO v_updated FROM upd;

      v_done := v_done + v_updated;
      v_last := v_upper;
    EXCEPTION WHEN lock_not_available THEN
      RAISE NOTICE 'cr1_backfill: lock timeout at seq<=%, retrying same window', v_upper;
      CONTINUE;
    END;

    SELECT count(*) INTO v_lockwaits
      FROM pg_stat_activity
     WHERE wait_event_type = 'Lock';

    v_batch_ms := extract(epoch FROM (clock_timestamp() - transaction_timestamp())) * 1000;

    RAISE NOTICE 'cr1_backfill: up to seq %, batch=%, done=%, lockwaits=%, %.0f ms, pause % ms',
      v_last, v_updated, v_done, v_lockwaits, v_batch_ms, p_pause_ms;

    COMMIT;
    PERFORM pg_sleep(p_pause_ms / 1000.0);
  END LOOP;

  RAISE NOTICE 'cr1_backfill: reached max seq %, done. Total filled=%.', v_last, v_done;
END;
$$;

\echo 'Procedure cr1_backfill(from_seq, batch_size, pause_ms) created.'
\echo 'Start:    CALL cr1_backfill(0, 10000, 50);'
\echo 'Resume:   CALL cr1_backfill(<last-printed-seq>, 10000, 50);'
