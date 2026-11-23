import { listAlerts } from '../api/alerts';
import type { Alert, AlertStatus } from '../api/types';
import { BackoffScheduler } from './backoff';
import type { AppDispatch } from '../state/store';
import {
  upsertAlert,
  upsertManyAlerts,
  replaceActiveAlerts,
  removeAlert,
} from '../state/alertsSlice';

const STREAM_PATH = '/api/v1/stream/alerts';
const POLL_MS = 2000;
const ACTIVE_STATUSES: AlertStatus[] = ['OPEN', 'CLAIMED'];

/**
 * Live alert updates. Reads `GET /api/v1/stream/alerts` with `fetch` and a
 * stream reader (native `EventSource` cannot send the Authorization header).
 * Remembers the last event id and sends it as `Last-Event-ID` on reconnect.
 * Always reconciles with a fresh list after a reconnect. If the stream is
 * unavailable, polls the two active statuses every 2 s and treats alerts that
 * disappear from the active lists as resolved.
 */
export class AlertFeed {
  private readonly dispatch: AppDispatch;
  private readonly token: () => string | null;
  private readonly backoff = new BackoffScheduler();
  private lastEventId: string | null = null;
  private mode: 'stream' | 'poll' | 'idle' = 'idle';
  private pollTimer: ReturnType<typeof setInterval> | null = null;
  private abort: AbortController | null = null;
  private running = false;

  constructor(dispatch: AppDispatch, token: () => string | null) {
    this.dispatch = dispatch;
    this.token = token;
  }

  start(): void {
    if (this.running) return;
    this.running = true;
    void this.startStream();
  }

  stop(): void {
    this.running = false;
    this.backoff.cancel();
    if (this.pollTimer !== null) {
      clearInterval(this.pollTimer);
      this.pollTimer = null;
    }
    this.abort?.abort();
    this.abort = null;
    this.mode = 'idle';
  }

  /** Force a reconnect (e.g. after the network returns). */
  reconnect(): void {
    this.abort?.abort();
    if (this.pollTimer !== null) {
      clearInterval(this.pollTimer);
      this.pollTimer = null;
    }
    void this.reconcile().finally(() => {
      if (this.running) void this.startStream();
    });
  }

  // ---- stream ------------------------------------------------------------

  private async startStream(): Promise<void> {
    if (!this.running) return;
    this.mode = 'stream';
    const ac = new AbortController();
    this.abort = ac;
    const headers: Record<string, string> = { Accept: 'text/event-stream' };
    const tok = this.token();
    if (tok) headers.Authorization = `Bearer ${tok}`;
    if (this.lastEventId) headers['Last-Event-ID'] = this.lastEventId;
    try {
      const res = await fetch(STREAM_PATH, {
        method: 'GET',
        headers,
        credentials: 'same-origin',
        mode: 'same-origin',
        signal: ac.signal,
      });
      if (!res.ok || !res.body) {
        this.fallBackToPoll();
        return;
      }
      // Reconnected successfully: reconcile against a fresh list.
      this.backoff.success();
      void this.reconcile();
      await this.readStream(res.body, ac.signal);
    } catch {
      if (!this.running) return;
      // Stream failed or aborted (not by us): back off and retry.
      this.mode = 'idle';
      this.backoff.failure();
      this.backoff.schedule(() => void this.startStream());
    }
  }

  private async readStream(body: ReadableStream<Uint8Array>, signal: AbortSignal): Promise<void> {
    const reader = body.getReader();
    const decoder = new TextDecoder();
    let buffer = '';
    try {
      for (;;) {
        const { done, value } = await reader.read();
        if (done) break;
        if (signal.aborted) return;
        buffer += decoder.decode(value, { stream: true });
        // SSE events are separated by a blank line.
        let idx: number;
        while ((idx = buffer.indexOf('\n\n')) !== -1) {
          const rawEvent = buffer.slice(0, idx);
          buffer = buffer.slice(idx + 2);
          this.handleEvent(rawEvent);
        }
      }
    } finally {
      try {
        reader.releaseLock();
      } catch {
        /* noop */
      }
    }
  }

  private handleEvent(raw: string): void {
    let id: string | null = null;
    const dataLines: string[] = [];
    for (const line of raw.split('\n')) {
      if (line.startsWith('id:')) id = line.slice(3).trim();
      else if (line.startsWith('data:')) dataLines.push(line.slice(5).trimStart());
    }
    if (id) this.lastEventId = id;
    if (dataLines.length === 0) return;
    try {
      const alert = JSON.parse(dataLines.join('\n')) as Alert;
      this.dispatch(upsertAlert(alert));
    } catch {
      /* ignore malformed event */
    }
  }

  // ---- poll fallback -----------------------------------------------------

  private fallBackToPoll(): void {
    if (!this.running || this.mode === 'poll') return;
    this.mode = 'poll';
    if (this.pollTimer !== null) clearInterval(this.pollTimer);
    void this.pollOnce();
    this.pollTimer = setInterval(() => void this.pollOnce(), POLL_MS);
  }

  private knownActive: Set<string> | null = null;

  private async pollOnce(): Promise<void> {
    if (!this.running) return;
    try {
      const seen = new Set<string>();
      const collected: Alert[] = [];
      for (const status of ACTIVE_STATUSES) {
        let cursor: string | null = null;
        for (let guard = 0; guard < 50; guard++) {
          const page = await listAlerts({ status, limit: 500, cursor: cursor ?? undefined });
          for (const a of page.items) {
            seen.add(a.alertId);
            collected.push(a);
          }
          if (!page.nextCursor) break;
          cursor = page.nextCursor;
        }
      }
      this.dispatch(upsertManyAlerts(collected));
      // Treat alerts that disappeared from the active lists as resolved.
      if (this.knownActive) {
        for (const id of this.knownActive) {
          if (!seen.has(id)) this.dispatch(removeAlert(id));
        }
      }
      this.knownActive = seen;
      this.backoff.success();
    } catch {
      this.backoff.failure();
    }
  }

  /** Reconcile: replace the active set with a fresh full load. */
  private async reconcile(): Promise<void> {
    try {
      const collected: Alert[] = [];
      for (const status of ACTIVE_STATUSES) {
        let cursor: string | null = null;
        for (let guard = 0; guard < 50; guard++) {
          const page = await listAlerts({ status, limit: 500, cursor: cursor ?? undefined });
          collected.push(...page.items);
          if (!page.nextCursor) break;
          cursor = page.nextCursor;
        }
      }
      const byId = new Map<string, Alert>();
      for (const a of collected) byId.set(a.alertId, a);
      this.knownActive = new Set(byId.keys());
      this.dispatch(replaceActiveAlerts([...byId.values()]));
    } catch {
      /* swallow; next tick retries */
    }
  }
}
