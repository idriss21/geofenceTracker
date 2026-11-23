import { useEffect, useRef } from 'react';
import { useAppSelector } from '../state/store';
import { announcer } from '../a11y/announcer';

/**
 * Watches the alert list and announces *grouped* new alerts to the polite
 * `aria-live` region managed by `announcer` (at most every 5 s). A single new
 * alert is still grouped — we never announce each alert individually.
 */
export function LiveAnnouncer(): JSX.Element {
  const ids = useAppSelector((s) => s.alerts.ids);
  const prevIds = useRef<Set<string>>(new Set());
  const firstRun = useRef(true);

  useEffect(() => {
    if (firstRun.current) {
      firstRun.current = false;
      prevIds.current = new Set(ids);
      return;
    }
    const current = new Set(ids);
    let newCount = 0;
    for (const id of current) {
      if (!prevIds.current.has(id)) newCount++;
    }
    prevIds.current = current;
    if (newCount > 0) announcer.recordNewAlerts(newCount);
  }, [ids]);

  // The visible region is created lazily by `announcer`; this component only
  // drives it. Render nothing visible.
  return <></>;
}
