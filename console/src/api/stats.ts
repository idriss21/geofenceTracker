import { http } from './client';
import type { Stats } from './types';

/** `GET /api/v1/stats` → totals including `alerts: { open, claimed, resolved }`. */
export function getStats(): Promise<Stats> {
  return http.get<Stats>('/api/v1/stats');
}
