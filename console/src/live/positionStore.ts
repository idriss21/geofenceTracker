import type { AssetPosition } from '../api/types';

/**
 * Live positions live OUTSIDE React/Redux in a plain mutable `Map` keyed by
 * `assetId`. The viewport poller writes here; MapView reads here on a
 * `requestAnimationFrame`-throttled schedule (~10/s) and pushes the data into
 * the MapLibre GeoJSON source. This keeps 1,500 updates/s off the React tree
 * so non-position components never re-render on each fix.
 */
class PositionStore {
  private readonly positions = new Map<string, AssetPosition>();
  /** Set of assetIds that left the last viewport response (for pruning). */
  private visibleIds: Set<string> | null = null;

  /** Replace the visible set (called by the poller with a full page). */
  replace(items: AssetPosition[]): void {
    this.visibleIds = new Set(items.map((i) => i.assetId));
    for (const p of items) this.positions.set(p.assetId, p);
  }

  /** Upsert a single position (e.g. from a stream update). */
  upsert(pos: AssetPosition): void {
    this.positions.set(pos.assetId, pos);
  }

  /** Remove assets that are no longer visible (keeps the map tidy on pan). */
  prune(): void {
    if (!this.visibleIds) return;
    for (const id of [...this.positions.keys()]) {
      if (!this.visibleIds.has(id)) this.positions.delete(id);
    }
  }

  all(): AssetPosition[] {
    return Array.from(this.positions.values());
  }

  get(id: string): AssetPosition | undefined {
    return this.positions.get(id);
  }

  size(): number {
    return this.positions.size;
  }

  clear(): void {
    this.positions.clear();
    this.visibleIds = null;
  }
}

export const positionStore = new PositionStore();
