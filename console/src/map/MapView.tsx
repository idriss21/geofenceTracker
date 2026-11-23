import { useEffect, useRef } from 'react';
import L from 'leaflet';
import 'leaflet/dist/leaflet.css';
import { useAppDispatch, useAppSelector } from '../state/store';
import { selectAsset, setMapReady, setTruncatedViewport, setZones } from '../state/uiSlice';
import { loadZones } from '../api/zones';
import { addGraticule, addZonesLayers, createAssetsLayer, type AssetsLayer } from './layers';
import { positionStore } from '../live/positionStore';
import { ViewportPoller } from '../live/viewportPoller';
import type { AssetPosition } from '../api/types';

/** Convert a position into a GeoJSON point feature for the assets layer. */
function toFeature(p: AssetPosition): GeoJSON.Feature<GeoJSON.Point> {
  return {
    type: 'Feature',
    id: p.assetId,
    geometry: { type: 'Point', coordinates: [p.lon, p.lat] },
    properties: {
      assetId: p.assetId,
      heading: p.headingDeg ?? 0,
      kind: p.kind ?? '',
      speedKn: p.speedKn ?? 0,
      source: p.source ?? '',
    },
  };
}

const FLUSH_MIN_MS = 100; // ~10 asset-layer updates per second max.

export function MapView(): JSX.Element {
  const containerRef = useRef<HTMLDivElement>(null);
  const mapRef = useRef<L.Map | null>(null);
  const assetsRef = useRef<AssetsLayer | null>(null);
  const pollerRef = useRef<ViewportPoller | null>(null);
  const dispatch = useAppDispatch();
  const selectedAssetId = useAppSelector((s) => s.ui.selectedAssetId);

  useEffect(() => {
    if (!containerRef.current || mapRef.current) return;
    // React 18 StrictMode mounts → unmounts → remounts effects in dev. If a
    // previous Leaflet map was torn down, leftover panes can remain in the
    // container, so the next map renders a second set on top. Clearing the
    // container first ensures only one map ever lives here.
    containerRef.current.innerHTML = '';

    // Air-gapped map: no tile layer. The dark background comes from `.map-view`
    // CSS; a locally-generated graticule provides geographic context.
    const map = L.map(containerRef.current, {
      center: [36, 170],
      zoom: 3,
      minZoom: 2,
      attributionControl: false,
      zoomControl: true,
      worldCopyJump: true,
    });
    mapRef.current = map;

    addGraticule(map);

    const assets = createAssetsLayer(map, {
      onSelect: (assetId) => dispatch(selectAsset(assetId)),
    });
    assetsRef.current = assets;

    // Load zones: try the backend, fall back to bundled geojson.
    void loadZones()
      .then((fc) => {
        addZonesLayers(map, fc);
        dispatch(setZones(fc.features));
      })
      .catch(() => {
        /* zones optional; map still renders assets */
      });

    // Keep the map layout in sync with its (flexible) container so it stays
    // responsive across window and side-panel resizes, including the stacked
    // layout breakpoint. Leaflet tracks container size itself, but an explicit
    // observer guarantees a relayout when CSS grid transitions settle.
    const resizeObserver = new ResizeObserver(() => {
      mapRef.current?.invalidateSize();
    });
    resizeObserver.observe(containerRef.current);

    map.whenReady(() => {
      // Flex containers can settle after the map initialises; force a relayout
      // so the graticule/zones fill the container instead of rendering at 0 size.
      map.invalidateSize();
      dispatch(setMapReady(true));

      // Start viewport polling (one request in flight, AbortController).
      const poller = new ViewportPoller(map, dispatch);
      poller.start();
      pollerRef.current = poller;
    });

    return () => {
      resizeObserver.disconnect();
      pollerRef.current?.stop();
      pollerRef.current = null;
      assetsRef.current?.remove();
      assetsRef.current = null;
      dispatch(setMapReady(false));
      dispatch(setTruncatedViewport(false));
      map.remove();
      mapRef.current = null;
    };
  }, [dispatch]);

  // rAF-throttled flush of live positions into the assets layer.
  useEffect(() => {
    let raf = 0;
    let last = 0;
    const loop = (t: number) => {
      raf = requestAnimationFrame(loop);
      if (t - last < FLUSH_MIN_MS) return;
      last = t;
      const assets = assetsRef.current;
      if (!assets) return;
      assets.setData(positionStore.all().map(toFeature));
    };
    raf = requestAnimationFrame(loop);
    return () => cancelAnimationFrame(raf);
  }, []);

  // When an asset is selected from outside the map, fly to it.
  useEffect(() => {
    const map = mapRef.current;
    if (!map || !selectedAssetId) return;
    const p = positionStore.get(selectedAssetId);
    if (p) map.flyTo([p.lat, p.lon], Math.max(map.getZoom(), 6));
  }, [selectedAssetId]);

  return <div ref={containerRef} className="map-view" role="application" aria-label="Live asset map" />;
}
