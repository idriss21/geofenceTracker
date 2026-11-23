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
export interface AlertsState {
  byId: Record<string, Alert>;
  /** Ordered ids (oldest first by openedAt). */
  ids: string[];
  status: 'idle' | 'loading' | 'ready';
  /** Per-alert in-flight command, keyed by alertId. */
  pending: Record<string, 'claim' | 'release' | 'resolve' | undefined>;
  /** Per-alert human-readable error message (mapped from problem codes). */
  errors: Record<string, string>;
}

const initialState: AlertsState = {
  byId: {},
  ids: [],
  status: 'idle',
  pending: {},
  errors: {},
};

function compareAlert(a: Alert, b: Alert): number {
  if (a.openedAt === b.openedAt) return a.alertId < b.alertId ? -1 : 1;
  return a.openedAt < b.openedAt ? -1 : 1;
}

function reindex(state: AlertsState): void {
  state.ids = Object.values(state.byId).sort(compareAlert).map((a) => a.alertId);
}

/** Replace the whole active set (used by the initial load and reconnect). */
function setActive(state: AlertsState, alerts: Alert[]): void {
  state.byId = {};
  for (const a of alerts) state.byId[a.alertId] = a;
  reindex(state);
  state.status = 'ready';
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
    /** Upsert from the stream/poller. */
    upsertAlert(state, action: PayloadAction<Alert>) {
      state.byId[action.payload.alertId] = action.payload;
      reindex(state);
      delete state.errors[action.payload.alertId];
    },
    upsertManyAlerts(state, action: PayloadAction<Alert[]>) {
      for (const a of action.payload) state.byId[a.alertId] = a;
      reindex(state);
      state.status = 'ready';
    },
    /** Replace the active set (used on reconnect). */
    replaceActiveAlerts(state, action: PayloadAction<Alert[]>) {
      setActive(state, action.payload);
    },
    /** Remove a resolved alert from the active list. */
    removeAlert(state, action: PayloadAction<string>) {
      delete state.byId[action.payload];
      reindex(state);
    },
    clearAlertError(state, action: PayloadAction<string>) {
      delete state.errors[action.payload];
    },
    clearPending(state, action: PayloadAction<string>) {
      delete state.pending[action.payload];
    },
  },
  extraReducers: (b) => {
    b.addCase(loadActiveAlerts.pending, (s) => {
      s.status = 'loading';
    })
      .addCase(loadActiveAlerts.fulfilled, (s, a) => setActive(s, a.payload))
      .addCase(loadActiveAlerts.rejected, (s) => {
        s.status = 'ready';
      })
      .addCase(refreshAlert.fulfilled, (s, a) => {
        if (a.payload) {
          s.byId[a.payload.alertId] = a.payload;
          reindex(s);
        } else if (a.meta.arg) {
          // 404 — alert is gone.
          delete s.byId[a.meta.arg];
          reindex(s);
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
        delete s.pending[a.meta.arg.id];
      })
      .addCase(resolveAlertThunk.rejected, (s, a) => {
        if (a.payload) {
          delete s.pending[a.payload.id];
          s.errors[a.payload.id] = a.payload.message;
        }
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
} = alertsSlice.actions;
export default alertsSlice.reducer;
