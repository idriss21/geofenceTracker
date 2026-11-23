import { useAppSelector } from '../state/store';
import type { ConnectionState } from '../state/connectionSlice';

const LABELS: Record<ConnectionState, string> = {
  live: 'Live',
  reconnecting: 'Reconnecting…',
  offline: 'Offline',
};

/**
 * Visible connection state. Colour is never used alone: each state also has a
 * distinct glyph (● ◐ ✕) and a text label.
 */
export function ConnectionBadge(): JSX.Element {
  const state = useAppSelector((s) => s.connection.state);
  const glyph = state === 'live' ? '●' : state === 'reconnecting' ? '◐' : '✕';
  return (
    <span
      className={`badge badge-${state}`}
      role="status"
      aria-label={`Connection ${LABELS[state]}`}
      title={`Connection ${LABELS[state]}`}
    >
      <span aria-hidden="true" className="badge-glyph">{glyph}</span>
      <span className="badge-text">{LABELS[state]}</span>
    </span>
  );
}
