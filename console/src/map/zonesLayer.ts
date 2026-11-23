import L from 'leaflet';
import type { ZoneCollection, ZoneProperties } from '../api/types';
import { createHeadingIcon, setMarkerHeading } from './headingIcon';
import { GRATICULE } from './graticule';

export const ZONES_SOURCE = 'zones';
export const ASSETS_SOURCE = 'assets';

/**
 * RestRICTED and ADVISORY are visually distinct by OUTLINE (thick solid vs
 * dashed), not by colour alone — the fills use colour too, but the line pattern
 * carries the distinction so it survives colour-blindness and monochrome.
 */
function zoneStyle(props: ZoneProperties): L.PathOptions {
  if (props.class === 'RESTRICTED') {
    return { fillColor: '#d23b3b', fillOpacity: 0.18, color: '#e05a5a', weight: 2.5 };
  }
  return { fillColor: '#e0a93b', fillOpacity: 0.12, color: '#e0c25a', weight: 1.5, dashArray: '3,2' };
}

/**
 * Locally-generated lat/lon grid (graticule) for the air-gapped map — no tiles,
 * no network. Rendered as non-interactive Leaflet polylines via a single
 * GeoJSON layer; major lines (equator / prime meridian) are brighter + thicker.
 */
export function addGraticule(map: L.Map): L.GeoJSON {
  return L.geoJSON(GRATICULE as unknown as GeoJSON.GeoJSON, {
    interactive: false,
    style: (f) => {
      const major = Number(f?.properties?.major ?? 0) === 1;
      // Bright enough to read as a grid against the #0b1220 background; the
      // equator / prime meridian are emphasised (lighter + thicker).
      return {
        color: major ? '#7a9bd0' : '#335086',
        weight: major ? 1.25 : 0.7,
        opacity: major ? 0.9 : 0.7,
        fill: false,
        interactive: false,
      };
    },
  }).addTo(map);
}

/** Add zones (RESTRICTED + ADVISORY) as a single styled GeoJSON layer. */
export function addZonesLayers(map: L.Map, zones: ZoneCollection): L.GeoJSON {
  return L.geoJSON(zones as unknown as GeoJSON.GeoJSON, {
    style: (f) => zoneStyle((f?.properties ?? {}) as ZoneProperties),
  }).addTo(map);
}

function escapeHtml(s: string): string {
  return s.replace(/[&<>"]/g, (c) =>
    c === '&' ? '&amp;' : c === '<' ? '&lt;' : c === '>' ? '&gt;' : '&quot;',
  );
}

/**
 * Manages asset markers on a Leaflet map. Each asset is one `L.Marker` using the
 * heading div-icon; positions/rotations are upserted on every flush and markers
 * that leave the viewport are pruned. This mirrors the MapLibre GeoJSON-source
 * approach (one source, `setData` per rAF tick) but with imperative markers.
 */
export class AssetsLayer {
  private readonly group: L.LayerGroup;
  private readonly markers = new Map<string, L.Marker>();
  private readonly onSelect: (assetId: string) => void;

  constructor(map: L.Map, onSelect: (assetId: string) => void) {
    this.onSelect = onSelect;
    this.group = L.layerGroup().addTo(map);
  }

  /** Replace the visible asset set with `features` (diffed, not rebuilt). */
  setData(features: GeoJSON.Feature<GeoJSON.Point>[]): void {
    const seen = new Set<string>();
    for (const f of features) {
      const assetId = String(f.properties?.assetId ?? '');
      if (!assetId) continue;
      seen.add(assetId);
      const [lng, lat] = f.geometry.coordinates;
      const heading = Number(f.properties?.heading ?? 0) || 0;

      const existing = this.markers.get(assetId);
      if (existing) {
        existing.setLatLng([lat, lng]);
        setMarkerHeading(existing, heading);
        continue;
      }

      const marker = L.marker([lat, lng], {
        icon: createHeadingIcon(heading),
        keyboard: false,
        interactive: true,
      });
      marker.bindPopup(`<strong>${escapeHtml(assetId)}</strong>`, {
        closeButton: true,
        closeOnClick: true,
      });
      marker.on('click', () => this.onSelect(assetId));
      marker.addTo(this.group);
      this.markers.set(assetId, marker);
    }

    // Prune markers no longer present in the viewport response.
    for (const [assetId, marker] of this.markers) {
      if (!seen.has(assetId)) {
        this.group.removeLayer(marker);
        this.markers.delete(assetId);
      }
    }
  }

  /** Tear the whole layer down (on map unmount). */
  remove(): void {
    this.group.remove();
    this.markers.clear();
  }
}

export interface AssetsLayerOptions {
  onSelect: (assetId: string) => void;
}

/** Create an `AssetsLayer` bound to `map`. */
export function createAssetsLayer(map: L.Map, opts: AssetsLayerOptions): AssetsLayer {
  return new AssetsLayer(map, opts.onSelect);
}
