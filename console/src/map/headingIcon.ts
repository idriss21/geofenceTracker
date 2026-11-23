import L from 'leaflet';

/**
 * Heading marker icon for Leaflet. The original MapLibre implementation drew a
 * vessel glyph on a <canvas> and registered it via `map.addImage` so the symbol
 * layer could rotate it per-feature. Leaflet has no `addImage`; instead we use a
 * `L.divIcon` whose HTML is an inline SVG vessel pointing north, and rotate the
 * SVG element in place via `setMarkerHeading` on each live update. No external
 * image files are loaded (air-gapped).
 */

const SIZE = 32;

/** CSS class shared by the div-icon root and the rotatable SVG inside it. */
export const HEADING_ICON_ID = 'heading-icon';

// Vessel body: rounded triangle pointing up (north), centred in a 32×32 box.
const BODY_PATH = 'M16 4 Q23 18 21 26 L11 26 Q9 18 16 4 Z';
// Heading notch at the tip, in an accent colour (matches the canvas original).
const NOTCH_PATH = 'M16 4 L18.5 10 L13.5 10 Z';

/** Inline-SVG HTML for the heading icon, rotated by `headingDeg` (0 = north). */
export function headingIconHtml(headingDeg = 0): string {
  return (
    `<div class="${HEADING_ICON_ID}">` +
    `<svg class="${HEADING_ICON_ID}__arrow" width="24" height="24" ` +
    `viewBox="0 0 ${SIZE} ${SIZE}" style="transform: rotate(${headingDeg}deg)">` +
    `<path d="${BODY_PATH}" fill="#ffffff" stroke="#0b1220" stroke-width="2" stroke-linejoin="round"/>` +
    `<path d="${NOTCH_PATH}" fill="#1f7ae0"/>` +
    `</svg></div>`
  );
}

/** A div-icon for an asset marker; `headingDeg` bakes in the initial rotation. */
export function createHeadingIcon(headingDeg = 0): L.DivIcon {
  return L.divIcon({
    className: HEADING_ICON_ID,
    html: headingIconHtml(headingDeg),
    iconSize: [24, 24],
    iconAnchor: [12, 12],
    popupAnchor: [0, -12],
  });
}

/**
 * Rotate an existing asset marker to a new heading without rebuilding its icon.
 * `marker.getElement()` is only available once the marker is on the map; callers
 * should therefore also bake the initial heading into `createHeadingIcon`.
 */
export function setMarkerHeading(marker: L.Marker, headingDeg: number): void {
  const el = marker.getElement();
  const svg = el?.querySelector<SVGElement>(`.${HEADING_ICON_ID}__arrow`);
  if (svg) svg.style.transform = `rotate(${headingDeg}deg)`;
}
