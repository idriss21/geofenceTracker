/**
 * Contract types — mirror the fixed API exactly (camelCase, ISO-8601 UTC).
 * Source: candidate-pack/openapi.yaml and docs/02-frontend.md §2.2.
 */

export type Role = 'OPERATOR' | 'SUPERVISOR' | 'INGEST';
export type AlertStatus = 'OPEN' | 'CLAIMED' | 'RESOLVED';
export type AuditAction = 'OPENED' | 'CLAIMED' | 'RELEASED' | 'RESOLVED';
export type SourceType = 'SATELLITE' | 'GROUND' | 'MOBILE' | 'UNKNOWN';

// ---- auth ----------------------------------------------------------------

export interface User {
  username: string;
  role: Role;
}

export interface LoginRequest {
  username: string;
  password: string;
}

export interface LoginResponse {
  accessToken: string;
  tokenType: string;
  expiresInSec: number;
  user: User;
}

// ---- assets --------------------------------------------------------------

export interface AssetPosition {
  assetId: string;
  kind: string | null;
  reportId: string;
  observedAt: string;
  lat: number;
  lon: number;
  speedKn: number | null;
  headingDeg: number | null;
  source: string | null;
  /** v1.1.0 */
  sourceType?: SourceType;
}

export interface AssetPage {
  items: AssetPosition[];
  truncated: boolean;
}

// ---- track ---------------------------------------------------------------

export interface TrackPoint {
  reportId: string;
  observedAt: string;
  lat: number;
  lon: number;
  source: string | null;
  /** v1.1.0 */
  sourceType?: SourceType;
}

export interface TrackPage {
  items: TrackPoint[];
  truncated: boolean;
}

// ---- alerts --------------------------------------------------------------

export interface Alert {
  alertId: string;
  assetId: string;
  zoneId: string;
  status: AlertStatus;
  openedAt: string;
  triggerReportId: string;
  triggerObservedAt: string;
  claimedBy: string | null;
  claimedAt: string | null;
  resolvedBy: string | null;
  resolvedAt: string | null;
  resolutionNote: string | null;
}

export interface AlertPage {
  items: Alert[];
  nextCursor: string | null;
}

export interface AuditEntry {
  at: string;
  actor: string;
  action: AuditAction;
  fromStatus: string | null;
  toStatus: AlertStatus;
}

export interface AuditPage {
  items: AuditEntry[];
}

// ---- stats ---------------------------------------------------------------

export interface Stats {
  received: number;
  accepted: number;
  duplicates: number;
  rejected: number;
  assets: number;
  alerts: { open: number; claimed: number; resolved: number };
}

// ---- errors (RFC 9457 problem+json) --------------------------------------

export type ProblemCode =
  | 'VALIDATION_FAILED'
  | 'UNAUTHENTICATED'
  | 'FORBIDDEN'
  | 'NOT_ALERT_OWNER'
  | 'NOT_FOUND'
  | 'ALERT_ALREADY_CLAIMED'
  | 'INVALID_STATE'
  | 'PAYLOAD_TOO_LARGE'
  | 'UNSUPPORTED_MEDIA_TYPE'
  | 'INTERNAL_ERROR';

export interface Problem {
  type: string;
  title: string;
  status: number;
  code: ProblemCode;
  detail?: string;
  instance?: string;
}

// ---- zones (GeoJSON) -----------------------------------------------------

export type ZoneClass = 'RESTRICTED' | 'ADVISORY';

export interface ZoneProperties {
  zoneId: string;
  name: string;
  class: ZoneClass;
}

export interface ZoneFeature extends GeoJSON.Feature {
  properties: ZoneProperties;
}

export interface ZoneCollection extends GeoJSON.FeatureCollection {
  features: ZoneFeature[];
}
