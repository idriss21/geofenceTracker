import { createSlice, createAsyncThunk, type PayloadAction } from '@reduxjs/toolkit';
import {
  listAlerts,
  claimAlert as claimApi,
  releaseAlert as releaseApi,
  resolveAlert as resolveApi,
  getAlert as getAlertApi,
} from '../api/alerts';
import { ApiError, isProblemCode } from '../api/client';
import type { Alert, AlertStatus } from '../api/types';

/**
 * Single source of truth for alerts. Active alerts (OPEN + CLAIMED) are loaded
 * here and kept fresh by the alert feed / poller. RESOLVED alerts are removed
 * from the active list once acknowledged; the audit trail is fetched on demand
 * in the asset/alert detail.
 */
/** Server-side cursor-paged, filterable browse view rendered by AlertPanel. */
export interface AlertFilter {
  status?: AlertStatus;
  assetId?: string;
  zoneId?: string;
}

export interface AlertsPageState {
  byId: Record<string, Alert>;
  /** Ordered ids of the loaded pages (oldest first by openedAt). */
  ids: string[];
  /** Opaque cursor for the next page; null when the view is exhausted. */
  cursor: string | null;
  hasMore: boolean;
  status: 'idle' | 'loading' | 'ready';
  loadingMore: boolean;
  error: string | null;
  filter: AlertFilter;
  pageSize: number;
}

/** Page size for the paged alerts browse (contract default 100, max 500). */
const PAGE_SIZE = 50;
const MAX_LIMIT = 500;

export interface AlertsState {
  byId: Record<string, Alert>;
  /** Ordered ids (oldest first by openedAt). */
  ids: string[];
  status: 'idle' | 'loading' | 'ready';
  /** Per-alert in-flight command, keyed by alertId. */
  pending: Record<string, 'claim' | 'release' | 'resolve' | undefined>;
  /** Per-alert human-readable error message (mapped from problem codes). */
  errors: Record<string, string>;
  /** Cursor-paged, filterable browse view rendered by AlertPanel. */
  page: AlertsPageState;
}

const initialState: AlertsState = {
  byId: {},
  ids: [],
  status: 'idle',
  pending: {},
  errors: {},
  page: {
    byId: {},
    ids: [],
    cursor: null,
    hasMore: false,
    status: 'idle',
    loadingMore: false,
    error: null,
    filter: {},
    pageSize: PAGE_SIZE,
  },
};

function compareAlert(a: Alert, b: Alert): number {
  if (a.openedAt === b.openedAt) return a.alertId < b.alertId ? -1 : 1;
  return a.openedAt < b.openedAt ? -1 : 1;
}

function reindex(state: AlertsState): void {
  state.ids = Object.values(state.byId).sort(compareAlert).map((a) => a.alertId);
}

/** Statuses that belong in the live "active" set rendered by AlertPanel. */
const ACTIVE_STATUSES: ReadonlySet<AlertStatus> = new Set(['OPEN', 'CLAIMED']);

/** Whether an alert belongs in the active set (OPEN + CLAIMED). */
function isActiveAlert(a: Alert): boolean {
  return ACTIVE_STATUSES.has(a.status);
}

/**
 * Merge a fresh active snapshot into the active set (initial load + reconnect).
 * Server-known alerts are upserted with authoritative state. Active alerts
 * already in the set that the snapshot missed — e.g. an alert opened while the
 * snapshot HTTP was in flight and delivered moments later by the stream — are
 * KEPT, so live rows never disappear on a reconnect. Non-active leftovers are
 * dropped.
 */
function mergeActive(state: AlertsState, alerts: Alert[]): void {
  const fresh = new Map<string, Alert>();
  for (const a of alerts) fresh.set(a.alertId, a);
  const next: Record<string, Alert> = {};
  for (const [id, existing] of Object.entries(state.byId)) {
    if (fresh.has(id)) {
      next[id] = fresh.get(id) as Alert;
      fresh.delete(id);
    } else if (isActiveAlert(existing)) {
      // Snapshot missed it (race); keep the live row.
      next[id] = existing;
    }
    // else: existing non-active and gone from snapshot -> drop.
  }
  for (const a of fresh.values()) next[a.alertId] = a;
  state.byId = next;
  reindex(state);
  state.status = 'ready';
}

function reindexPage(state: AlertsState): void {
  state.page.ids = Object.values(state.page.byId).sort(compareAlert).map((a) => a.alertId);
}

/** Whether an alert satisfies the paged view's current filter. */
function matchesFilter(a: Alert, f: AlertFilter): boolean {
  if (f.status && a.status !== f.status) return false;
  if (f.assetId && a.assetId !== f.assetId) return false;
  if (f.zoneId && a.zoneId !== f.zoneId) return false;
  return true;
}

/**
 * Keep the paged browse view consistent with its filter as live updates arrive.
 * An existing page row is updated in place when it still matches the filter and
 * dropped when it no longer does (e.g. OPEN → RESOLVED under a status=OPEN
 * filter). Brand-new alerts are NOT injected: the page is a server-ordered
 * cursor snapshot, so inserting would break cursor ordering — new alerts are
 * surfaced by the live active set / LiveAnnouncer instead.
 */
function syncPageAlert(state: AlertsState, alert: Alert): void {
  const present = alert.alertId in state.page.byId;
  if (matchesFilter(alert, state.page.filter)) {
    if (present) {
      state.page.byId[alert.alertId] = alert;
      reindexPage(state);
    }
  } else if (present) {
    delete state.page.byId[alert.alertId];
    reindexPage(state);
  }
}

function removePageAlert(state: AlertsState, id: string): void {
  if (id in state.page.byId) {
    delete state.page.byId[id];
    reindexPage(state);
  }
}

/** Load OPEN and CLAIMED alerts, paging through nextCursor until null. */
export const loadActiveAlerts = createAsyncThunk<Alert[], void, { rejectValue: string }>(
  'alerts/loadActive',
  async (_arg, { rejectWithValue }) => {
    try {
      const out: Alert[] = [];
      const statuses: AlertStatus[] = ['OPEN', 'CLAIMED'];
      for (const status of statuses) {
        let cursor: string | null = null;
        // Safety cap to avoid an infinite cursor loop on a misbehaving server.
        for (let guard = 0; guard < 100; guard++) {
          const page = await listAlerts({ status, limit: 500, cursor: cursor ?? undefined });
          out.push(...page.items);
          if (!page.nextCursor) break;
          cursor = page.nextCursor;
        }
      }
      // De-duplicate (an alert could match multiple filters in edge cases).
      const seen = new Map<string, Alert>();
      for (const a of out) seen.set(a.alertId, a);
      return [...seen.values()];
    } catch (e) {
      if (e instanceof ApiError) return rejectWithValue(e.detail || e.problem.title);
      return rejectWithValue('Failed to load alerts');
    }
  },
);

/** Refetch a single alert after a conflict so the UI shows the truth. */
export const refreshAlert = createAsyncThunk<Alert | null, string, { rejectValue: string }>(
  'alerts/refresh',
  async (id, { rejectWithValue }) => {
    try {
      return await getAlertApi(id);
    } catch (e) {
      if (e instanceof ApiError && e.code === 'NOT_FOUND') return null;
      if (e instanceof ApiError) return rejectWithValue(e.detail || e.problem.title);
      return rejectWithValue('Failed to refresh alert');
    }
  },
);

/**
 * Load the first page of the cursor-paged, filterable alerts browse
 * (`GET /api/v1/alerts?status=&assetId=&zoneId=&limit=`). Changing the filter
 * reloads from page one. The returned `{ items, nextCursor, filter }` is
 * applied by the `pageLoad` extra-reducers.
 */
export const loadAlertsPage = createAsyncThunk<
  { items: Alert[]; nextCursor: string | null; filter: AlertFilter },
  AlertFilter,
  { rejectValue: string }
>('alerts/pageLoad', async (filter, { rejectWithValue }) => {
  try {
    const limit = Math.min(PAGE_SIZE, MAX_LIMIT);
    const page = await listAlerts({ ...filter, limit });
    return { items: page.items, nextCursor: page.nextCursor, filter };
  } catch (e) {
    if (e instanceof ApiError) return rejectWithValue(e.detail || e.problem.title);
    return rejectWithValue('Failed to load alerts');
  }
});

/**
 * Fetch the next page of the browse view using the stored `cursor`. No-op when
 * there is no more to load. Appends to `page.byId`/`page.ids` and advances
 * `cursor`/`hasMore`.
 */
export const loadMoreAlerts = createAsyncThunk<
  { items: Alert[]; nextCursor: string | null },
  void,
  { state: { alerts: AlertsState }; rejectValue: string }
>('alerts/pageMore', async (_arg, { getState, rejectWithValue }) => {
  const { page } = getState().alerts;
  if (!page.hasMore || !page.cursor) {
    return { items: [], nextCursor: page.cursor };
  }
  try {
    const res = await listAlerts({
      ...page.filter,
      limit: page.pageSize,
      cursor: page.cursor,
    });
    return { items: res.items, nextCursor: res.nextCursor };
  } catch (e) {
    if (e instanceof ApiError) return rejectWithValue(e.detail || e.problem.title);
    return rejectWithValue('Failed to load more alerts');
  }
});

/** Map a command error to a plain, specific message (never a generic one). */
function mapCommandError(
  err: unknown,
  current: Alert | undefined,
  action: 'claim' | 'release' | 'resolve',
): string {
  if (!(err instanceof ApiError)) return 'Unexpected error; please retry.';
  switch (err.code) {
    case 'ALERT_ALREADY_CLAIMED': {
      // The alert is claimed by somebody else; tell the operator who.
      // `claimedBy` may not be known yet — refresh will fill it in.
      const owner = current?.claimedBy ?? 'another operator';
      return `Already claimed by ${owner}`;
    }
    case 'INVALID_STATE':
      return action === 'claim'
        ? 'This alert is no longer open and cannot be claimed.'
        : 'This alert has changed state; please review it.';
    case 'NOT_ALERT_OWNER':
      return 'Only the owner or a supervisor can do this.';
    case 'VALIDATION_FAILED':
      return err.detail ?? 'Validation failed; check your input.';
    case 'NOT_FOUND':
      return 'This alert no longer exists.';
    case 'UNAUTHENTICATED':
      return 'Your session has expired; please sign in again.';
    default:
      return err.detail ?? err.problem.title;
  }
}

interface CommandResult {
  alert: Alert;
  /** When the command was a no-op idempotent repeat, we still keep the alert. */
  noop?: boolean;
}

export const claimAlertThunk = createAsyncThunk<
  CommandResult,
  string,
  { rejectValue: { id: string; message: string } }
>('alerts/claim', async (id, { rejectWithValue, getState, dispatch }) => {
  try {
    const alert = await claimApi(id);
    return { alert };
  } catch (e) {
    // On a conflict, refresh that alert so the UI reflects the real owner.
    void dispatch(refreshAlert(id));
    const current = (getState() as { alerts: AlertsState }).alerts.byId[id];
    return rejectWithValue({ id, message: mapCommandError(e, current, 'claim') });
  }
});

export const releaseAlertThunk = createAsyncThunk<
  CommandResult,
  string,
  { rejectValue: { id: string; message: string } }
>('alerts/release', async (id, { rejectWithValue, getState, dispatch }) => {
  try {
    const alert = await releaseApi(id);
    return { alert };
  } catch (e) {
    void dispatch(refreshAlert(id));
    const current = (getState() as { alerts: AlertsState }).alerts.byId[id];
    return rejectWithValue({ id, message: mapCommandError(e, current, 'release') });
  }
});

export const resolveAlertThunk = createAsyncThunk<
  CommandResult,
  { id: string; note: string },
  { rejectValue: { id: string; message: string } }
>('alerts/resolve', async ({ id, note }, { rejectWithValue, getState, dispatch }) => {
  try {
    const alert = await resolveApi(id, note);
    return { alert };
  } catch (e) {
    void dispatch(refreshAlert(id));
    const current = (getState() as { alerts: AlertsState }).alerts.byId[id];
    return rejectWithValue({ id, message: mapCommandError(e, current, 'resolve') });
  }
});

const alertsSlice = createSlice({
  name: 'alerts',
  initialState,
  reducers: {
    /**
     * Upsert from the stream/poller. The active set (byId/ids) only holds
     * OPEN + CLAIMED alerts: a RESOLVED alert delivered by the stream leaves
     * the active list immediately, so the dashboard "Active alerts" panel
     * never shows stale resolved rows and never abruptly drops them on the
     * next reconnect/reconcile. The paged browse view is kept in sync via
     * `syncPageAlert` (it stays under an "All"/"RESOLVED" filter).
     */
    upsertAlert(state, action: PayloadAction<Alert>) {
      const a = action.payload;
      if (isActiveAlert(a)) {
        state.byId[a.alertId] = a;
      } else {
        delete state.byId[a.alertId];
      }
      reindex(state);
      delete state.errors[a.alertId];
      syncPageAlert(state, a);
    },
    upsertManyAlerts(state, action: PayloadAction<Alert[]>) {
      for (const a of action.payload) {
        state.byId[a.alertId] = a;
        syncPageAlert(state, a);
      }
      reindex(state);
      state.status = 'ready';
    },
    /** Merge a fresh active snapshot into the set (used on reconnect). */
    replaceActiveAlerts(state, action: PayloadAction<Alert[]>) {
      mergeActive(state, action.payload);
    },
    /**
     * Remove a resolved alert from the active list. Fired by the live poller
     * when an alert leaves the OPEN/CLAIMED set (i.e. it was resolved). The
     * paged browse view is only pruned when it is filtered to an active status,
     * where a resolved alert no longer belongs — under "All" or "RESOLVED" the
     * row stays (the page is a server-ordered snapshot; reload to refresh), so
     * resolved alerts don't silently vanish from the management panel.
     */
    removeAlert(state, action: PayloadAction<string>) {
      delete state.byId[action.payload];
      reindex(state);
      const f = state.page.filter;
      if (f.status === 'OPEN' || f.status === 'CLAIMED') {
        removePageAlert(state, action.payload);
      }
    },
    clearAlertError(state, action: PayloadAction<string>) {
      delete state.errors[action.payload];
    },
    clearPending(state, action: PayloadAction<string>) {
      delete state.pending[action.payload];
    },
    /** Clear the paged browse error (e.g. after a dismissed banner). */
    clearAlertsPageError(state) {
      state.page.error = null;
    },
    /** Reset the paged browse view back to empty/idle (e.g. on sign-out). */
    resetAlertsPage(state) {
      state.page = {
        ...initialState.page,
        pageSize: state.page.pageSize,
      };
    },
  },
  extraReducers: (b) => {
    b.addCase(loadActiveAlerts.pending, (s) => {
      s.status = 'loading';
    })
      .addCase(loadActiveAlerts.fulfilled, (s, a) => mergeActive(s, a.payload))
      .addCase(loadActiveAlerts.rejected, (s) => {
        s.status = 'ready';
      })
      .addCase(refreshAlert.fulfilled, (s, a) => {
        if (a.payload) {
          // A conflict refresh that comes back RESOLVED leaves the active set.
          if (isActiveAlert(a.payload)) {
            s.byId[a.payload.alertId] = a.payload;
          } else {
            delete s.byId[a.payload.alertId];
          }
          reindex(s);
          syncPageAlert(s, a.payload);
        } else if (a.meta.arg) {
          // 404 — alert is gone.
          delete s.byId[a.meta.arg];
          reindex(s);
          removePageAlert(s, a.meta.arg);
        }
      })
      .addCase(claimAlertThunk.pending, (s, a) => {
        s.pending[a.meta.arg] = 'claim';
        delete s.errors[a.meta.arg];
      })
      .addCase(claimAlertThunk.fulfilled, (s, a) => {
        if (!a.payload) return;
        s.byId[a.payload.alert.alertId] = a.payload.alert;
        reindex(s);
        syncPageAlert(s, a.payload.alert);
        delete s.pending[a.meta.arg];
      })
      .addCase(claimAlertThunk.rejected, (s, a) => {
        delete s.pending[a.meta.arg];
        if (a.payload) s.errors[a.payload.id] = a.payload.message;
      })
      .addCase(releaseAlertThunk.pending, (s, a) => {
        s.pending[a.meta.arg] = 'release';
        delete s.errors[a.meta.arg];
      })
      .addCase(releaseAlertThunk.fulfilled, (s, a) => {
        if (!a.payload) return;
        s.byId[a.payload.alert.alertId] = a.payload.alert;
        reindex(s);
        syncPageAlert(s, a.payload.alert);
        delete s.pending[a.meta.arg];
      })
      .addCase(releaseAlertThunk.rejected, (s, a) => {
        delete s.pending[a.meta.arg];
        if (a.payload) s.errors[a.payload.id] = a.payload.message;
      })
      .addCase(resolveAlertThunk.pending, (s, a) => {
        s.pending[a.meta.arg.id] = 'resolve';
        delete s.errors[a.meta.arg.id];
      })
      .addCase(resolveAlertThunk.fulfilled, (s, a) => {
        if (!a.payload) return;
        // A resolved alert leaves the active list.
        delete s.byId[a.payload.alert.alertId];
        reindex(s);
        // In the paged view it stays (updated) under a RESOLVED/all filter, and
        // is dropped under an OPEN/CLAIMED filter.
        syncPageAlert(s, a.payload.alert);
        delete s.pending[a.meta.arg.id];
      })
      .addCase(resolveAlertThunk.rejected, (s, a) => {
        if (a.payload) {
          delete s.pending[a.payload.id];
          s.errors[a.payload.id] = a.payload.message;
        }
      })
      .addCase(loadAlertsPage.pending, (s, a) => {
        s.page.status = 'loading';
        s.page.error = null;
        s.page.filter = a.meta.arg;
      })
      .addCase(loadAlertsPage.fulfilled, (s, a) => {
        s.page.byId = {};
        for (const x of a.payload.items) s.page.byId[x.alertId] = x;
        reindexPage(s);
        s.page.cursor = a.payload.nextCursor;
        s.page.hasMore = a.payload.nextCursor != null;
        s.page.status = 'ready';
        s.page.error = null;
      })
      .addCase(loadAlertsPage.rejected, (s, a) => {
        s.page.status = 'ready';
        s.page.error = a.payload ?? 'Failed to load alerts';
      })
      .addCase(loadMoreAlerts.pending, (s) => {
        s.page.loadingMore = true;
      })
      .addCase(loadMoreAlerts.fulfilled, (s, a) => {
        for (const x of a.payload.items) s.page.byId[x.alertId] = x;
        reindexPage(s);
        s.page.cursor = a.payload.nextCursor;
        s.page.hasMore = a.payload.nextCursor != null;
        s.page.loadingMore = false;
      })
      .addCase(loadMoreAlerts.rejected, (s, a) => {
        s.page.loadingMore = false;
        s.page.error = a.payload ?? 'Failed to load more alerts';
      });
    // Silence unused import in type-only positions.
    void isProblemCode;
  },
});

export const {
  upsertAlert,
  upsertManyAlerts,
  replaceActiveAlerts,
  removeAlert,
  clearAlertError,
  clearPending,
  clearAlertsPageError,
  resetAlertsPage,
} = alertsSlice.actions;
export default alertsSlice.reducer;
