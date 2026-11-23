import { http } from './client';
import type { AssetPage, TrackPage } from './types';

/** Bounding box, minLon,minLat,maxLon,maxLat. minLon > maxLon crosses ±180°. */
export interface Bbox {
  minLon: number;
  minLat: number;
  maxLon: number;
  maxLat: number;
}

export function toBboxString(b: Bbox): string {
  return `${b.minLon},${b.minLat},${b.maxLon},${b.maxLat}`;
}

/**
 * `GET /api/v1/assets?bbox=...&limit=` → `{ items, truncated }`.
 * Default limit 1000, max 5000. The console always requests 5000.
 */
export function listAssets(bbox: Bbox, limit = 5000, signal?: AbortSignal): Promise<AssetPage> {
  const params = new URLSearchParams({
    bbox: toBboxString(bbox),
    limit: String(limit),
  });
  return http.get<AssetPage>(`/api/v1/assets?${params}`, signal);
}

/** `GET /api/v1/assets/{assetId}` → one position or 404. */
export function getAsset(assetId: string): Promise<AssetPage['items'][number]> {
  return http.get(`/api/v1/assets/${encodeURIComponent(assetId)}`);
}

/**
 * `GET /api/v1/assets/{assetId}/track?from=&to=&limit=` → `{ items, truncated }`,
 * oldest first. Default limit 500, max 5000.
 */
export function getTrack(
  assetId: string,
  opts: { from?: string; to?: string; limit?: number; sourceType?: string } = {},
): Promise<TrackPage> {
  const params = new URLSearchParams();
  if (opts.from) params.set('from', opts.from);
  if (opts.to) params.set('to', opts.to);
  if (opts.limit) params.set('limit', String(opts.limit));
  if (opts.sourceType) params.set('sourceType', opts.sourceType);
  const qs = params.toString();
  const path = `/api/v1/assets/${encodeURIComponent(assetId)}/track`;
  return http.get<TrackPage>(qs ? `${path}?${qs}` : path);
}
