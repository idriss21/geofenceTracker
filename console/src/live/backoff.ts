/**
 * Exponential backoff with full jitter, capped at 10 s.
 * Used by the viewport poller, alert feed and connection recovery so a 30 s
 * network loss recovers smoothly without a request storm.
 */
const CAP_MS = 10_000;
const BASE_MS = 500;

export function backoffDelay(attempt: number): number {
  const exp = Math.min(CAP_MS, BASE_MS * 2 ** attempt);
  // Full jitter: uniform in [0, exp].
  return Math.floor(Math.random() * exp);
}

/** A timer that schedules the next attempt with backoff and jitter. */
export class BackoffScheduler {
  private attempt = 0;
  private timer: ReturnType<typeof setTimeout> | null = null;

  /** Schedule `fn` after a backoff delay. Returns a cancel function. */
  schedule(fn: () => void): void {
    this.cancel();
    const delay = backoffDelay(this.attempt);
    this.timer = setTimeout(() => {
      this.timer = null;
      fn();
    }, delay);
  }

  /** Call after a successful attempt to reset the backoff counter. */
  success(): void {
    this.attempt = 0;
  }

  /** Call after a failed attempt to grow the next delay. */
  failure(): void {
    this.attempt = Math.min(this.attempt + 1, 12);
  }

  cancel(): void {
    if (this.timer !== null) {
      clearTimeout(this.timer);
      this.timer = null;
    }
  }

  get attemptCount(): number {
    return this.attempt;
  }
}
