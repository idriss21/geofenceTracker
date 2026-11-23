/**
 * Locally-generated lat/lon grid (graticule) for the air-gapped map. MapLibre GL
 * does not implement the Mapbox `graticule` source type, so we generate GeoJSON
 * LineStrings here — no external tiles, no network. The grid gives geographic
 * context on the otherwise empty dark background so assets/zones are visibly
 * placed in space rather than floating on a void.
 */

export const GRATICULE_SOURCE = 'graticule';

const STEP = 10; // degrees between grid lines
const LAT_MIN = -85;
const LAT_MAX = 85;
const LON_MIN = -180;
const LON_MAX = 180;

/** The equator and prime meridian are emphasised (thicker/brighter). */
function isMajor(value: number): boolean {
  return Math.abs(value) < 1e-9;
}

/**
 * Build the graticule as a GeoJSON FeatureCollection of LineStrings. Meridians
 * run pole-to-pole at fixed longitude; parallels run around the globe at fixed
 * latitude. Each feature carries `axis` ("lon"|"lat"), `value`, and `major`
 * (1 for the equator / prime meridian, else 0) so the layer can style them
 * distinctly via a data-driven `match` expression.
 */
export function createGraticule(): GeoJSON.FeatureCollection<GeoJSON.LineString> {
  const features: GeoJSON.Feature<GeoJSON.LineString>[] = [];

  // Meridians (constant longitude). -180 and +180 are the same line, so stop
  // before +180 to avoid a duplicate.
  for (let lon = LON_MIN; lon < LON_MAX; lon += STEP) {
    features.push({
      type: 'Feature',
      geometry: { type: 'LineString', coordinates: [
        [lon, LAT_MIN],
        [lon, LAT_MAX],
      ] },
      properties: { axis: 'lon', value: lon, major: isMajor(lon) ? 1 : 0 },
    });
  }

  // Parallels (constant latitude).
  for (let lat = LAT_MIN; lat <= LAT_MAX; lat += STEP) {
    features.push({
      type: 'Feature',
      geometry: { type: 'LineString', coordinates: [
        [LON_MIN, lat],
        [LON_MAX, lat],
      ] },
      properties: { axis: 'lat', value: lat, major: isMajor(lat) ? 1 : 0 },
    });
  }

  return { type: 'FeatureCollection', features };
}

/** A single shared graticule collection (regenerating 50+ features per style
 *  request would be wasteful; the grid is static). */
export const GRATICULE = createGraticule();
