import { http } from './client';
import type { ZoneCollection } from './types';

/**
 * `GET /api/v1/zones` → GeoJSON FeatureCollection. If the backend answers 404
 * (endpoint not provided), fall back to the bundled `public/zones.geojson`,
 * which is served by the static server at the same origin.
 */
import { ApiError } from './client';

export async function loadZones(): Promise<ZoneCollection> {
  try {
    return await http.get<ZoneCollection>('/api/v1/zones');
  } catch (e) {
    if (e instanceof ApiError && e.status === 404) {
      const res = await fetch('/zones.geojson', { credentials: 'same-origin', mode: 'same-origin' });
      if (!res.ok) throw e;
      return (await res.json()) as ZoneCollection;
    }
    throw e;
  }
}
