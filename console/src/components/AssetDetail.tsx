import { useEffect, useState } from 'react';
import { useAppDispatch, useAppSelector } from '../state/store';
import { selectAsset } from '../state/uiSlice';
import { getAsset, getTrack } from '../api/assets';
import { ApiError } from '../api/client';
import { positionStore } from '../live/positionStore';
import type { AssetPosition, TrackPage, SourceType } from '../api/types';

/**
 * Asset detail: selecting an asset (map click or keyboard) shows its latest
 * report and recent track. From v1.1.0 `sourceType` is shown when present. We
 * say when the track is truncated.
 */
export function AssetDetail(): JSX.Element | null {
  const dispatch = useAppDispatch();
  const selectedAssetId = useAppSelector((s) => s.ui.selectedAssetId);
  const [latest, setLatest] = useState<AssetPosition | null>(null);
  const [track, setTrack] = useState<TrackPage | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(false);

  useEffect(() => {
    if (!selectedAssetId) {
      setLatest(null);
      setTrack(null);
      setError(null);
      return;
    }
    let cancelled = false;
    setLoading(true);
    setError(null);
    // Prefer the live position for the "latest report" snapshot, then enrich
    // with the canonical asset + track from the API.
    const live = positionStore.get(selectedAssetId);
    if (live) setLatest(live);
    Promise.all([
      getAsset(selectedAssetId).catch((e) => {
        if (e instanceof ApiError && e.code === 'NOT_FOUND') return null;
        throw e;
      }),
      getTrack(selectedAssetId, { limit: 500 }),
    ])
      .then(([asset, page]) => {
        if (cancelled) return;
        if (asset) setLatest(asset);
        setTrack(page);
        setLoading(false);
      })
      .catch((e) => {
        if (cancelled) return;
        setError(e instanceof ApiError ? e.detail ?? e.problem.title : 'Failed to load asset');
        setLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [selectedAssetId]);

  if (!selectedAssetId) return null;

  return (
    <section className="asset-detail" aria-label={`Asset ${selectedAssetId} detail`}>
      <header className="asset-detail-header">
        <h2>Asset {selectedAssetId}</h2>
        <button type="button" className="link-btn" onClick={() => dispatch(selectAsset(null))}>
          Close
        </button>
      </header>

      {loading && <p role="status">Loading…</p>}
      {error && <p className="alert-error" role="alert">{error}</p>}

      {latest && (
        <dl className="detail-grid">
          <dt>Kind</dt>
          <dd>{latest.kind ?? '—'}</dd>
          <dt>Report</dt>
          <dd>{latest.reportId}</dd>
          <dt>Observed</dt>
          <dd>
            <time dateTime={latest.observedAt}>{formatTime(latest.observedAt)}</time>
          </dd>
          <dt>Position</dt>
          <dd>
            {latest.lat.toFixed(5)}, {latest.lon.toFixed(5)}
          </dd>
          <dt>Speed</dt>
          <dd>{latest.speedKn != null ? `${latest.speedKn.toFixed(1)} kn` : '—'}</dd>
          <dt>Heading</dt>
          <dd>{latest.headingDeg != null ? `${Math.round(latest.headingDeg)}°` : '—'}</dd>
          <dt>Source</dt>
          <dd>{latest.source ?? '—'}</dd>
          {latest.sourceType && (
            <>
              <dt>Source type</dt>
              <dd>{sourceTypeLabel(latest.sourceType)}</dd>
            </>
          )}
        </dl>
      )}

      {track && (
        <div className="track">
          <h3>Recent track {track.truncated && <span className="truncated">(truncated)</span>}</h3>
          {track.items.length === 0 ? (
            <p className="empty-state">No track points.</p>
          ) : (
            <ol className="track-list">
              {track.items.map((p) => (
                <li key={p.reportId}>
                  <time dateTime={p.observedAt}>{formatTime(p.observedAt)}</time>{' '}
                  <span className="track-coord">
                    {p.lat.toFixed(4)}, {p.lon.toFixed(4)}
                  </span>
                  {p.sourceType && <span className="track-src">{sourceTypeLabel(p.sourceType)}</span>}
                </li>
              ))}
            </ol>
          )}
        </div>
      )}
    </section>
  );
}

function formatTime(iso: string): string {
  try {
    return new Date(iso).toLocaleString(undefined, { hour12: false });
  } catch {
    return iso;
  }
}

function sourceTypeLabel(t: SourceType): string {
  return t.charAt(0) + t.slice(1).toLowerCase();
}
