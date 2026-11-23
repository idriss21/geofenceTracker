import { describe, it, expect, vi } from 'vitest';
import { backoffDelay, BackoffScheduler } from '../backoff';

describe('backoffDelay', () => {
  it('never exceeds the 10s cap', () => {
    for (let i = 0; i < 50; i++) {
      expect(backoffDelay(i)).toBeLessThanOrEqual(10_000);
      expect(backoffDelay(i)).toBeGreaterThanOrEqual(0);
    }
  });
});

describe('BackoffScheduler', () => {
  it('schedules and runs the callback', () => {
    vi.useFakeTimers();
    const s = new BackoffScheduler();
    const fn = vi.fn();
    s.schedule(fn);
    vi.runAllTimers();
    expect(fn).toHaveBeenCalledTimes(1);
    s.cancel();
    vi.useRealTimers();
  });

  it('cancel prevents the callback', () => {
    vi.useFakeTimers();
    const s = new BackoffScheduler();
    const fn = vi.fn();
    s.schedule(fn);
    s.cancel();
    vi.runAllTimers();
    expect(fn).not.toHaveBeenCalled();
    vi.useRealTimers();
  });

  it('resets the attempt counter on success', () => {
    const s = new BackoffScheduler();
    s.failure();
    s.failure();
    expect(s.attemptCount).toBe(2);
    s.success();
    expect(s.attemptCount).toBe(0);
  });
});
