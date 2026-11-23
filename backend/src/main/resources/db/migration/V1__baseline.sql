-- V1__baseline.sql — core schema for the geofence alerting system.
--
-- Forward-only Flyway migration. The schema is the single source of truth and
-- the authority for the ingest business rules:
--   * R1 (exactly-once)  -> reports.report_id UNIQUE, enforced via
--                           INSERT ... ON CONFLICT (report_id) DO NOTHING.
--   * R2 (event-time)    -> assets is a one-row-per-asset current position,
--                           advanced only by a conditional UPDATE that keeps the
--                           newest observed_at.
--   * R3 (one active)    -> partial UNIQUE index on (asset_id, zone_id) WHERE
--                           status IN ('OPEN','CLAIMED'); alert opening uses
--                           ON CONFLICT ... DO NOTHING against it.
--   * audit append-only  -> a trigger raises on any UPDATE/DELETE of alert_audit.
--
-- Time is timestamptz (UTC). Identity columns provide a monotonic seq that is
-- also the keyset cursor for list endpoints (V1.1.0). alert_id is the public,
-- human-readable id ("A-1001"...) generated from a sequence seeded at 1001 so
-- the first alert matches the in-memory skeleton convention.

-- ----------------------------------------------------------------------------------
-- reports: every accepted (non-duplicate) report line. Also the track history.
-- ----------------------------------------------------------------------------------
CREATE TABLE reports
(
    seq         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    report_id   VARCHAR(64)      NOT NULL,
    asset_id    VARCHAR(32)      NOT NULL,
    observed_at TIMESTAMPTZ      NOT NULL,
    lat         DOUBLE PRECISION NOT NULL,
    lon         DOUBLE PRECISION NOT NULL,
    kind        VARCHAR(64),
    speed_kn    DOUBLE PRECISION,
    heading_deg DOUBLE PRECISION,
    source      VARCHAR(64),
    CONSTRAINT reports_report_id_uk UNIQUE (report_id),
    CONSTRAINT reports_lat_ck CHECK (lat BETWEEN -90 AND 90),
    CONSTRAINT reports_lon_ck CHECK (lon BETWEEN -180 AND 180)
);

-- Track history / current-position lookup index (asset_id, observed_at, report_id).
CREATE INDEX reports_asset_time_rid_idx
    ON reports (asset_id, observed_at, report_id);

-- ----------------------------------------------------------------------------------
-- assets: one row per asset holding its current position (newest observed_at).
-- ----------------------------------------------------------------------------------
CREATE TABLE assets
(
    asset_id    VARCHAR(32) PRIMARY KEY,
    report_id   VARCHAR(64)      NOT NULL,
    observed_at TIMESTAMPTZ      NOT NULL,
    lat         DOUBLE PRECISION NOT NULL,
    lon         DOUBLE PRECISION NOT NULL,
    kind        VARCHAR(64),
    speed_kn    DOUBLE PRECISION,
    heading_deg DOUBLE PRECISION,
    source      VARCHAR(64),
    CONSTRAINT assets_lat_ck CHECK (lat BETWEEN -90 AND 90),
    CONSTRAINT assets_lon_ck CHECK (lon BETWEEN -180 AND 180)
);

-- ----------------------------------------------------------------------------------
-- zones: reference catalogue (id, name, class, geometry as GeoJSON text).
-- Loaded idempotently at start-up with INSERT ... ON CONFLICT DO NOTHING so two
-- instances can start together. ZoneIndex still keeps JTS geometries in memory.
-- ----------------------------------------------------------------------------------
CREATE TABLE zones
(
    zone_id  VARCHAR(64) PRIMARY KEY,
    name     VARCHAR(128) NOT NULL,
    class    VARCHAR(32)  NOT NULL,
    geometry TEXT         NOT NULL
);

-- ----------------------------------------------------------------------------------
-- alerts: one row per alert. seq is the internal keyset cursor; alert_id is the
-- public id. The partial UNIQUE index enforces R3 (one OPEN/CLAIMED per
-- asset+zone).
-- ----------------------------------------------------------------------------------
CREATE SEQUENCE alert_id_seq START WITH 1001;

CREATE TABLE alerts
(
    seq                 BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    alert_id            VARCHAR(16) NOT NULL
        DEFAULT ('A-' || lpad(nextval('alert_id_seq')::text, 4, '0')),
    asset_id            VARCHAR(32) NOT NULL,
    zone_id             VARCHAR(64) NOT NULL,
    status              VARCHAR(16) NOT NULL,
    opened_at           TIMESTAMPTZ NOT NULL,
    trigger_report_id   VARCHAR(64) NOT NULL,
    trigger_observed_at TIMESTAMPTZ NOT NULL,
    claimed_by          VARCHAR(64),
    claimed_at          TIMESTAMPTZ,
    resolved_by         VARCHAR(64),
    resolved_at         TIMESTAMPTZ,
    resolution_note     VARCHAR(500),
    CONSTRAINT alerts_alert_id_uk UNIQUE (alert_id),
    CONSTRAINT alerts_status_ck
        CHECK (status IN ('OPEN', 'CLAIMED', 'RESOLVED'))
);

-- R3: at most one OPEN/CLAIMED alert per (asset_id, zone_id).
CREATE UNIQUE INDEX alerts_one_active_per_asset_zone_uk
    ON alerts (asset_id, zone_id) WHERE status IN ('OPEN', 'CLAIMED');

CREATE INDEX alerts_asset_idx ON alerts (asset_id);

-- ----------------------------------------------------------------------------------
-- alert_audit: append-only lifecycle trail. A trigger rejects UPDATE/DELETE so
-- the history can never be rewritten.
-- ----------------------------------------------------------------------------------
CREATE TABLE alert_audit
(
    seq         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    alert_id    VARCHAR(16) NOT NULL,
    at          TIMESTAMPTZ NOT NULL,
    actor       VARCHAR(64) NOT NULL,
    action      VARCHAR(16) NOT NULL,
    from_status VARCHAR(16),
    to_status   VARCHAR(16),
    CONSTRAINT audit_action_ck
        CHECK (action IN ('OPENED', 'CLAIMED', 'RELEASED', 'RESOLVED')
)
    );

CREATE INDEX alert_audit_alert_idx ON alert_audit (alert_id, seq);

CREATE
OR REPLACE FUNCTION block_audit_modification()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    RAISE
EXCEPTION 'alert_audit is append-only: UPDATE and DELETE are not allowed';
END;
$$;

CREATE TRIGGER alert_audit_no_update
    BEFORE UPDATE
    ON alert_audit
    FOR EACH ROW
    EXECUTE FUNCTION block_audit_modification();

CREATE TRIGGER alert_audit_no_delete
    BEFORE DELETE
    ON alert_audit
    FOR EACH ROW
    EXECUTE FUNCTION block_audit_modification();

-- ----------------------------------------------------------------------------------
-- rejected_lines: durability for rejected batch lines (request_id, line, code).
-- ----------------------------------------------------------------------------------
CREATE TABLE rejected_lines
(
    seq        BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    request_id VARCHAR(128),
    line_no    INTEGER     NOT NULL,
    payload    TEXT,
    code       VARCHAR(32) NOT NULL,
    detail     VARCHAR(256),
    at         TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE users
(
    username      VARCHAR(64) PRIMARY KEY,
    role          VARCHAR(16) NOT NULL,
    password_hash VARCHAR(72) NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT users_role_ck
        CHECK (role IN ('INGEST', 'OPERATOR', 'SUPERVISOR'))
);
