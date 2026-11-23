import { URLSearchParams } from 'url';
import { http, asPage, asItems } from './client';
import type { Alert, AlertPage, AlertStatus, AuditEntry } from './types';

export interface AlertListQuery {
  status?: AlertStatus;
  assetId?: string;
  zoneId?: string;
  limit?: number;
  cursor?: string;
}

/** `GET /api/v1/alerts?status=&assetId=&zoneId=&limit=&cursor=` → `{ items, nextCursor }`. */
export async function listAlerts(query: AlertListQuery = {}) : Promise<AlertPage> {
  const params = new URLSearchParams();

  Object.entries(query).forEach(([key,value]) =>{
      if(value !== undefined && value !== null && value !== ''){
        params.set(key, String(value));
      }
  });

  const endpoint  = '/api/v1/alerts';
  const url = params.size > 0 ? 
    `${endpoint}?${params.toString()}`:
    endpoint;

    const res = await http.get<Alert[] | AlertPage>(url);
    return asPage<Alert>(res);
}

/** `GET /api/v1/alerts/{id}` → one alert or 404. */
export function getAlert(id: string): Promise<Alert> {
  return http.get<Alert>(`/api/v1/alerts/${encodeURIComponent(id)}`);
}

/** `GET /api/v1/alerts/{id}/audit` → `{ items }` (normalized from array or object). */
export async function getAudit(id: string): Promise<AuditEntry[]> {
  const res = await http.get<AuditEntry[] | { items: AuditEntry[] }>(
    `/api/v1/alerts/${encodeURIComponent(id)}/audit`,
  );
  return asItems<AuditEntry>(res);
}

/** Commands return the updated alert; never update optimistically. */
export function claimAlert(id: string): Promise<Alert> {
  return http.post<Alert>(`/api/v1/alerts/${encodeURIComponent(id)}/claim`);
}

export function releaseAlert(id: string): Promise<Alert> {
  return http.post<Alert>(`/api/v1/alerts/${encodeURIComponent(id)}/release`);
}

export function resolveAlert(id: string, note: string): Promise<Alert> {
  return http.post<Alert>(`/api/v1/alerts/${encodeURIComponent(id)}/resolve`, { note });
}
