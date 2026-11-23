import type L from 'leaflet';
import { listAssets } from '../api/assets';
import { ApiError } from '../api/client';
import { bboxFromBounds } from '../map/geometry';
import { positionStore } from './positionStore';
import type { AppDispatch } from '../state/store';
import { setTruncatedViewport } from '../state/uiSlice';
import { setLive, setReconnecting, setOffline } from '../state/connectionSlice';

const POLL_MS = 1000;

/**
 * Polls `GET /api/v1/assets` about once per second and whenever the viewport
 * settles (moveend). Builds the bbox from the map bounds, normalises
 * longitudes, handles the antimeridian, requests `limit=5000`, reads
 * `truncated`, and cancels the previous request with AbortController so there
 * is at most one request in flight.
 */
export class ViewportPoller {
  private readonly map: L.Map;
  private readonly dispatch: AppDispatch;
  private abort: AbortController | null = null;
  private timer: ReturnType<typeof setInterval> | null = null;
  private consecutiveErrors = 0;
  private running = false;

  constructor(map: L.Map, dispatch: AppDispatch) {
    this.map = map;
    this.dispatch = dispatch;
  }

  start(): void {
    if (this.running) return;
    this.running = true;
    this.map.on('moveend', this.onMoveEnd);
    this.timer = setInterval(() => void this.poll(), POLL_MS);
    void this.poll();
  }

  stop(): void {
    this.running = false;
    if (this.timer !== null) {
      clearInterval(this.timer);
      this.timer = null;
    }
    this.map.off('moveend', this.onMoveEnd);
    this.abort?.abort();
    this.abort = null;
  }

  private readonly onMoveEnd = (): void => {
    void this.poll();
  };

  /** Immediately request the current viewport (e.g. after reconnect). */
  refresh(): void {
    void this.poll();
  }

  private async poll(): Promise<void> {
    if (!this.map || !this.running) return;
    // At most one request in flight: abort the previous.
    this.abort?.abort();
    const ac = new AbortController();
    this.abort = ac;
    const b = this.map.getBounds();
    const bbox = bboxFromBounds(b.getWest(), b.getSouth(), b.getEast(), b.getNorth());
    try {
      const page = await listAssets(bbox, 5000, ac.signal);
      if (ac.signal.aborted) return;
      positionStore.replace(page.items);
      positionStore.prune();
      this.dispatch(setTruncatedViewport(page.truncated));
      this.consecutiveErrors = 0;
      this.dispatch(setLive());
    } catch (e) {
      if (ac.signal.aborted) return; // superseded by a newer request
      this.consecutiveErrors++;
      if (this.consecutiveErrors >= 2) this.dispatch(setReconnecting());
      if (this.consecutiveErrors >= 5) this.dispatch(setOffline());
      // Swallow: the badge reflects the state. No request storm — the next
      // interval tick retries.
      if (e instanceof ApiError) void e;
    }
  }
}
