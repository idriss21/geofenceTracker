import type { Bbox } from '../api/assets';

/** Normalise a longitude to [-180, 180). */
export function normaliseLon(lon: number): number {
  let l = lon;
  // Wrap into [-180, 180).
  l = ((l + 180) % 360 + 360) % 360 - 180;
  return l;
}

/**
 * Build a bbox from raw map bounds. Longitudes are normalised to -180..180.
 * When the view crosses the ±180° meridian, `minLon > maxLon` (RFC 7946 §5.2),
 * which the backend interprets as an antimeridian-crossing box.
 */
export function bboxFromBounds(
  west: number,
  south: number,
  east: number,
  north: number,
): Bbox {
  const minLat = Math.max(-90, Math.min(90, south));
  const maxLat = Math.max(-90, Math.min(90, north));
  // If the map reports bounds wider than 360° (whole world), clamp.
  const w = normaliseLon(west);
  const e = normaliseLon(east);
  // If the eastern edge wrapped behind the western edge, the view crosses 180°.
  const crossesAntimeridian = e < w;
  return {
    minLon: w,
    minLat,
    maxLon: crossesAntimeridian ? e : Math.max(w, e),
    maxLat,
  };
}

/** A cheap point-in-polygon test (ray casting) for a single ring. */
function pointInRing(lon: number, lat: number, ring: number[][]): boolean {
  let inside = false;
  for (let i = 0, j = ring.length - 1; i < ring.length; j = i++) {
    const xi = ring[i][0];
    const yi = ring[i][1];
    const xj = ring[j][0];
    const yj = ring[j][1];
    const intersect =
      yi > lat !== yj > lat &&
      lon < ((xj - xi) * (lat - yi)) / (yj - yi || 1e-12) + xi;
    if (intersect) inside = !inside;
  }
  return inside;
}

/**
 * Point-in-polygon for GeoJSON geometries, handling Polygon (with holes),
 * MultiPolygon and GeometryCollection. Returns true if the point is inside any
 * outer ring and not inside one of that ring's holes.
 */
export function pointInGeometry(lon: number, lat: number, geom: GeoJSON.Geometry): boolean {
  switch (geom.type) {
    case 'Polygon': {
      return pointInPolygon(lon, lat, geom.coordinates);
    }
    case 'MultiPolygon': {
      return geom.coordinates.some((poly) => pointInPolygon(lon, lat, poly));
    }
    case 'GeometryCollection': {
      return geom.geometries.some((g) => pointInGeometry(lon, lat, g));
    }
    default:
      return false;
  }
}

function pointInPolygon(lon: number, lat: number, rings: number[][][]): boolean {
  if (rings.length === 0) return false;
  // rings[0] is the outer ring; the rest are holes.
  if (!pointInRing(lon, lat, rings[0])) return false;
  for (let h = 1; h < rings.length; h++) {
    if (pointInRing(lon, lat, rings[h])) return false; // inside a hole
  }
  return true;
}
