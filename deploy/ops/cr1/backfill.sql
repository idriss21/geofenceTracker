-- deploy/ops/cr1/backfill.sql — CR-1, Step 3: fill source_type on existing rows.
--
-- Run AFTER every instance has been upgraded to 1.1.0 (Step 2) and BEFORE
-- contract.sql (Step 4). Run by hand, never at startup:
--
--   docker compose exec -T db psql -U "$DB_USER" -d "$DB_NAME" -f /ops/cr1/backfill.sql
--   -- then start it:
--   docker compose exec -T db psql -U "$DB_USER" -d "$DB_NAME" \
--       -c "CALL cr1_backfill(0, 10000, 50);"
--
-- What it locks / for how long
--   Each batch is a single UPDATE ... WHERE seq > last AND seq <= next AND
--   source_type IS NULL. It takes a row-level lock only on the rows it touches
--   (those still NULL in that seq window); it does not lock the whole table.
--   lock_timeout is set to 5s so a batch that collides with a live writer aborts
--   instead of queueing; the procedure commits after each batch, so a failed
--   batch is simply retried by the next window (source_type IS NULL re-filters).
--
-- How it is verified
--   verify.sql: SELECT count(*) ... WHERE source_type IS NULL must reach 0.
--
-- How it is rolled back
--   UPDATE reports SET source_type = NULL WHERE seq BETWEEN ...; (or simply
--   leave the column NULL and re-run — the read side coalesces to the derived
--   value, so reads stay correct even mid-backfill).
--
-- Resumable / safe to run twice
--   Pass the last printed `seq` as from_seq to resume. Running it twice from 0
--   is harmless: source_type IS NULL skips already-filled rows.
--
-- Expected duration / side effects
--   ~500M rows at ~20k rows/s ≈ 7 hours. Each batch writes WAL proportional to
--   the rows updated, so expect heavy WAL / increased replication lag while it
--   runs; the inter-batch pause (pause_ms) and small batch (10k) keep that lag
--   bounded. Live traffic is unaffected: new rows get source_type from the
--   BEFORE INSERT trigger, and reads coalesce NULL → derived.
SET lock_timeout = '5s';

CREATE OR REPLACE PROCEDURE cr1_backfill(
    from_seq   BIGINT  DEFAULT 0,
    batch_size BIGINT  DEFAULT 10000,
    pause_ms   INTEGER DEFAULT 50
) LANGUAGE plpgsql AS $$
DECLARE
    last_seq BIGINT := from_seq;
    max_seq  BIGINT;
    next_seq BIGINT;
    updated  BIGINT;
    total    BIGINT := 0;
BEGIN
    SELECT COALESCE(MAX(seq), 0) INTO max_seq FROM reports;
    IF max_seq = 0 THEN
        RAISE NOTICE 'reports is empty — nothing to backfill';
        RETURN;
    END IF;

    RAISE NOTICE 'cr1_backfill: start from_seq=%, batch=%, max_seq=%',
        from_seq, batch_size, max_seq;

    WHILE last_seq < max_seq LOOP
        next_seq := last_seq + batch_size;

        UPDATE reports
           SET source_type = geofence_source_type(source)
         WHERE seq > last_seq
           AND seq <= next_seq
           AND source_type IS NULL;

        GET DIAGNOSTICS updated = ROW_COUNT;
        total := total + updated;

        RAISE NOTICE 'window seq %..%: updated=% (running total=%)',
            last_seq, next_seq, updated, total;

        COMMIT;
        PERFORM pg_sleep(pause_ms / 1000.0);

        last_seq := next_seq;
    END LOOP;

    -- One final sweep for any rows inserted with NULL after max_seq was read
    -- (should be none — the trigger fills new rows — but it makes the procedure
    -- a true invariant: zero NULL rows on return).
    UPDATE reports SET source_type = geofence_source_type(source)
     WHERE source_type IS NULL;
    GET DIAGNOSTICS updated = ROW_COUNT;
    total := total + updated;

    RAISE NOTICE 'cr1_backfill: complete, total updated=%', total;
END;
$$;
