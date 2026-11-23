/**
 * Grouped polite `aria-live` announcements. New alerts are counted and
 * announced at most every 5 s as "N new alerts" so a screen-reader user is not
 * flooded with one announcement per alert.
 */
const GROUP_INTERVAL_MS = 5000;

interface LiveRegion {
  el: HTMLElement;
}

let region: LiveRegion | null = null;

function ensureRegion(): LiveRegion {
  if (region) return region;
  const el = document.createElement('div');
  el.setAttribute('aria-live', 'polite');
  el.setAttribute('aria-atomic', 'true');
  el.className = 'sr-only';
  document.body.appendChild(el);
  region = { el };
  return region;
}

/** A small queue of pending new-alert counts to be grouped. */
class AnnouncementQueue {
  private pendingNewAlerts = 0;
  private pendingMessages: string[] = [];
  private timer: ReturnType<typeof setTimeout> | null = null;

  /** Record that N new alerts arrived. */
  recordNewAlerts(n: number): void {
    if (n <= 0) return;
    this.pendingNewAlerts += n;
    this.schedule();
  }

  /** Enqueue a one-off message (e.g. "Alert claimed by op01"). */
  message(msg: string): void {
    this.pendingMessages.push(msg);
    this.schedule();
  }

  private schedule(): void {
    if (this.timer !== null) return;
    this.timer = setTimeout(() => this.flush(), GROUP_INTERVAL_MS);
  }

  /** Flush immediately (e.g. on sign-out). */
  flush(): void {
    if (this.timer !== null) {
      clearTimeout(this.timer);
      this.timer = null;
    }
    const parts: string[] = [];
    if (this.pendingNewAlerts > 0) {
      parts.push(
        this.pendingNewAlerts === 1 ? '1 new alert' : `${this.pendingNewAlerts} new alerts`,
      );
      this.pendingNewAlerts = 0;
    }
    parts.push(...this.pendingMessages);
    this.pendingMessages = [];
    if (parts.length === 0) return;
    const r = ensureRegion();
    // Toggle content so screen readers re-announce identical strings.
    r.el.textContent = '';
    r.el.textContent = parts.join('. ');
  }
}

export const announcer = new AnnouncementQueue();
