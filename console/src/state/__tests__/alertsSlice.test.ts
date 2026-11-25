import { describe, it, expect, beforeEach, vi } from 'vitest';
import { configureStore } from '@reduxjs/toolkit';
import alertsReducer, {
  loadAlertsPage,
  loadMoreAlerts,
  upsertAlert,
  replaceActiveAlerts,
  removeAlert,
  clearAlertsPageError,
} from '../alertsSlice';
import type { Alert, AlertPage, AlertStatus } from '../../api/types';

// `vi.mock` is hoisted above imports, so the factory must not reference
// module-scope bindings directly. `vi.hoisted` lifts the mock fn safely.
const { listAlertsMock } = vi.hoisted(() => ({ listAlertsMock: vi.fn() }));
vi.mock('../../api/alerts', () => ({
  listAlerts: (q: unknown) => listAlertsMock(q),
  claimAlert: vi.fn(),
  releaseAlert: vi.fn(),
  resolveAlert: vi.fn(),
  getAlert: vi.fn(),
}));

function makeAlert(
  id: string,
  status: AlertStatus = 'OPEN',
  openedAt = `2026-01-01T00:00:0${id.slice(-1)}Z`,
): Alert {
  return {
    alertId: id,
    assetId: 'A1',
    zoneId: 'Z1',
    status,
    openedAt,
    triggerReportId: 'R1',
    triggerObservedAt: openedAt,
    claimedBy: null,
    claimedAt: null,
    resolvedBy: null,
    resolvedAt: null,
    resolutionNote: null,
  };
}

function page(items: Alert[], nextCursor: string | null): AlertPage {
  return { items, nextCursor };
}

function setup() {
  return configureStore({ reducer: { alerts: alertsReducer } });
}

beforeEach(() => {
  listAlertsMock.mockReset();
});

describe('alertsSlice paged browse', () => {
  it('loadAlertsPage loads page one and stores the cursor', async () => {
    listAlertsMock.mockResolvedValueOnce(page([makeAlert('A-1'), makeAlert('A-2')], 'cur1'));
    const store = setup();

    await store.dispatch(loadAlertsPage({}));

    const p = store.getState().alerts.page;
    expect(p.ids).toEqual(['A-1', 'A-2']);
    expect(p.cursor).toBe('cur1');
    expect(p.hasMore).toBe(true);
    expect(p.status).toBe('ready');
    expect(listAlertsMock).toHaveBeenCalledWith({ limit: 50 });
  });

  it('loadMoreAlerts appends the next page and advances the cursor', async () => {
    listAlertsMock.mockResolvedValueOnce(page([makeAlert('A-1')], 'cur1'));
    const store = setup();
    await store.dispatch(loadAlertsPage({}));

    listAlertsMock.mockResolvedValueOnce(page([makeAlert('A-2')], null));
    await store.dispatch(loadMoreAlerts());

    const p = store.getState().alerts.page;
    expect(p.ids).toEqual(['A-1', 'A-2']);
    expect(p.hasMore).toBe(false);
    expect(p.cursor).toBeNull();
    expect(listAlertsMock).toHaveBeenLastCalledWith(
      expect.objectContaining({ cursor: 'cur1', limit: 50 }),
    );
  });

  it('loadMoreAlerts is a no-op when there is no more to load', async () => {
    listAlertsMock.mockResolvedValueOnce(page([makeAlert('A-1')], null));
    const store = setup();
    await store.dispatch(loadAlertsPage({}));

    const calls = listAlertsMock.mock.calls.length;
    await store.dispatch(loadMoreAlerts());

    expect(listAlertsMock.mock.calls.length).toBe(calls);
    expect(store.getState().alerts.page.ids).toEqual(['A-1']);
  });

  it('changing the filter reloads from page one', async () => {
    listAlertsMock.mockResolvedValueOnce(page([makeAlert('A-1')], 'cur1'));
    const store = setup();
    await store.dispatch(loadAlertsPage({ status: 'OPEN' }));
    expect(store.getState().alerts.page.filter).toEqual({ status: 'OPEN' });

    listAlertsMock.mockResolvedValueOnce(page([makeAlert('A-9', 'RESOLVED')], null));
    await store.dispatch(loadAlertsPage({ status: 'RESOLVED' }));

    const p = store.getState().alerts.page;
    expect(p.ids).toEqual(['A-9']);
    expect(p.filter).toEqual({ status: 'RESOLVED' });
    expect(p.cursor).toBeNull();
    expect(listAlertsMock).toHaveBeenLastCalledWith(
      expect.objectContaining({ status: 'RESOLVED', limit: 50 }),
    );
  });

  it('upsertAlert keeps the page in sync with its filter', async () => {
    // Filter = OPEN: a transition to CLAIMED no longer matches -> dropped.
    listAlertsMock.mockResolvedValueOnce(page([makeAlert('A-1', 'OPEN')], null));
    const store = setup();
    await store.dispatch(loadAlertsPage({ status: 'OPEN' }));

    store.dispatch(upsertAlert(makeAlert('A-1', 'CLAIMED')));
    expect(store.getState().alerts.page.ids).toEqual([]);

    // No filter: the same row is updated in place instead of removed.
    listAlertsMock.mockResolvedValueOnce(page([makeAlert('A-2', 'OPEN')], null));
    await store.dispatch(loadAlertsPage({}));
    store.dispatch(upsertAlert(makeAlert('A-2', 'CLAIMED')));
    expect(store.getState().alerts.page.byId['A-2'].status).toBe('CLAIMED');
  });

  it('removeAlert keeps the row under All/RESOLVED but drops it under OPEN/CLAIMED', async () => {
    // No filter (All): a resolved alert still matches, so the page keeps it.
    listAlertsMock.mockResolvedValueOnce(page([makeAlert('A-1'), makeAlert('A-2')], null));
    const store = setup();
    await store.dispatch(loadAlertsPage({}));
    store.dispatch(removeAlert('A-1'));
    expect(store.getState().alerts.page.ids).toEqual(['A-1', 'A-2']);

    // status=OPEN: a resolved alert no longer matches -> dropped from the page.
    listAlertsMock.mockResolvedValueOnce(page([makeAlert('A-1', 'OPEN')], null));
    await store.dispatch(loadAlertsPage({ status: 'OPEN' }));
    store.dispatch(removeAlert('A-1'));
    expect(store.getState().alerts.page.ids).toEqual([]);
  });

  it('upsertAlert removes a resolved alert from the active set immediately', () => {
    const store = setup();
    // Stream delivers an open alert -> enters the active set.
    store.dispatch(upsertAlert(makeAlert('A-1', 'OPEN')));
    expect(store.getState().alerts.ids).toEqual(['A-1']);

    // Resolve arrives over the stream -> leaves the active set right away
    // (no lingering "resolved" row in the Active alerts panel).
    store.dispatch(upsertAlert(makeAlert('A-1', 'RESOLVED')));
    expect(store.getState().alerts.byId['A-1']).toBeUndefined();
    expect(store.getState().alerts.ids).toEqual([]);
  });

  it('replaceActiveAlerts keeps stream-delivered active alerts the snapshot missed', () => {
    const store = setup();
    // Stream delivers a brand-new active alert...
    store.dispatch(upsertAlert(makeAlert('A-1', 'OPEN')));
    // ...then a reconnect reconcile snapshot arrives that missed it (the alert
    // was opened while the snapshot HTTP was in flight). The live row is kept.
    store.dispatch(replaceActiveAlerts([makeAlert('A-2', 'CLAIMED')]));
    const s = store.getState().alerts;
    expect(s.ids).toEqual(['A-1', 'A-2']);
  });

  it('a failed load sets page.error and clearAlertsPageError clears it', async () => {
    listAlertsMock.mockRejectedValueOnce(new Error('boom'));
    const store = setup();
    await store.dispatch(loadAlertsPage({}));

    expect(store.getState().alerts.page.error).toBe('Failed to load alerts');
    store.dispatch(clearAlertsPageError());
    expect(store.getState().alerts.page.error).toBeNull();
  });
});
