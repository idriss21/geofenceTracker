import { useEffect, useMemo, useRef, useState } from 'react';
import { useAppDispatch, useAppSelector } from '../state/store';
import { loadActiveAlerts } from '../state/alertsSlice';
import { AlertRow } from './AlertRow';
import { ResolveDialog } from './ResolveDialog';

const VIRTUALIZE_THRESHOLD = 200;
const PAGE_SIZE = 60;

/**
 * Alert panel: loads OPEN + CLAIMED alerts (paged through nextCursor until
 * null), keeps them fresh, and renders the list. When the list is longer than
 * ~200 rows we render a windowed slice (a lightweight virtual list — no extra
 * dependency) so 500-alert updates cost only a few ms.
 */
export function AlertPanel(): JSX.Element {
  const dispatch = useAppDispatch();
  const ids = useAppSelector((s) => s.alerts.ids);
  const byId = useAppSelector((s) => s.alerts.byId);
  const loadStatus = useAppSelector((s) => s.alerts.status);
  const zones = useAppSelector((s) => s.ui.zones);
  const [visibleCount, setVisibleCount] = useState(PAGE_SIZE);
  const scrollerRef = useRef<HTMLUListElement>(null);

  useEffect(() => {
    void dispatch(loadActiveAlerts());
  }, [dispatch]);

  const zoneNameById = useMemo(() => {
    const m = new Map<string, string>();
    for (const z of zones) m.set(z.properties.zoneId, z.properties.name);
    return m;
  }, [zones]);

  // Reset window when the list shrinks.
  useEffect(() => {
    if (ids.length < visibleCount) setVisibleCount(PAGE_SIZE);
  }, [ids.length, visibleCount]);

  const onScroll = (): void => {
    const el = scrollerRef.current;
    if (!el) return;
    if (el.scrollTop + el.clientHeight >= el.scrollHeight - 200) {
      setVisibleCount((c) => Math.min(c + PAGE_SIZE, ids.length));
    }
  };

  const virtualize = ids.length > VIRTUALIZE_THRESHOLD;
  const shownIds = virtualize ? ids.slice(0, visibleCount) : ids;

  return (
    <section className="alert-panel" aria-label="Active alerts">
      <header className="panel-header">
        <h2>Alerts</h2>
        <span className="panel-count" aria-live="polite">
          {ids.length} active
        </span>
      </header>

      {loadStatus === 'loading' && ids.length === 0 && (
        <p className="empty-state" role="status">
          Loading alerts…
        </p>
      )}

      {ids.length === 0 && loadStatus !== 'loading' && (
        <p className="empty-state">No active alerts.</p>
      )}

      {ids.length > 0 && (
        <ul className="alert-list" ref={scrollerRef} onScroll={onScroll} role="list">
          {shownIds.map((id) => {
            const alert = byId[id];
            if (!alert) return null;
            return (
              <AlertRow
                key={id}
                alert={alert}
                zoneName={zoneNameById.get(alert.zoneId) ?? ''}
              />
            );
          })}
          {virtualize && visibleCount < ids.length && (
            <li className="load-more" aria-hidden="true">
              Showing {visibleCount} of {ids.length}. Scroll for more.
            </li>
          )}
        </ul>
      )}

      <ResolveDialog />
    </section>
  );
}
