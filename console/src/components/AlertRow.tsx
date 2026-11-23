import { useAppDispatch, useAppSelector } from '../state/store';
import {
  claimAlertThunk,
  releaseAlertThunk,
  clearAlertError,
} from '../state/alertsSlice';
import { openResolveDialog } from '../state/uiSlice';
import type { Alert } from '../api/types';
import type { Role } from '../api/types';

interface AlertRowProps {
  alert: Alert;
  /** Zone name for display (looked up from the loaded zones). */
  zoneName: string;
}

/**
 * One alert row. Status is shown by label + icon (not colour alone). Actions:
 * Claim when OPEN; Release and Resolve when CLAIMED and the current user is the
 * owner or a SUPERVISOR. We wait for the server answer (no optimistic update).
 */
export function AlertRow({ alert, zoneName }: AlertRowProps): JSX.Element {
  const dispatch = useAppDispatch();
  const user = useAppSelector((s) => s.auth.user);
  const pending = useAppSelector((s) => s.alerts.pending[alert.alertId]);
  const errorMsg = useAppSelector((s) => s.alerts.errors[alert.alertId]);

  const role: Role | undefined = user?.role;
  const isOwner = alert.claimedBy != null && alert.claimedBy === user?.username;
  const canManage = alert.status === 'CLAIMED' && (isOwner || role === 'SUPERVISOR');

  const statusLabel = alert.status.toLowerCase();
  const statusGlyph = alert.status === 'OPEN' ? '○' : alert.status === 'CLAIMED' ? '◐' : '✓';

  const onClaim = (): void => {
    void dispatch(claimAlertThunk(alert.alertId));
  };
  const onRelease = (): void => {
    void dispatch(releaseAlertThunk(alert.alertId));
  };
  const onResolve = (): void => {
    dispatch(openResolveDialog(alert.alertId));
  };

  return (
    <li className="alert-row" aria-label={`Alert ${alert.alertId} ${statusLabel}`}>
      <div className="alert-status" aria-hidden="true">
        <span className={`status-glyph status-${statusLabel}`}>{statusGlyph}</span>
      </div>
      <div className="alert-main">
        <div className="alert-headline">
          <span className="alert-asset">{alert.assetId}</span>
          <span className="alert-zone">
            {alert.zoneId}
            {zoneName ? ` · ${zoneName}` : ''}
          </span>
        </div>
        <div className="alert-meta">
          <span className={`status-tag status-${statusLabel}`}>{statusLabel}</span>
          {alert.claimedBy && <span className="alert-owner">Owner: {alert.claimedBy}</span>}
          <time className="alert-time" dateTime={alert.openedAt}>
            {formatTime(alert.openedAt)}
          </time>
        </div>
        {errorMsg && (
          <p className="alert-error" role="alert">
            {errorMsg}{' '}
            <button
              type="button"
              className="link-btn"
              onClick={() => dispatch(clearAlertError(alert.alertId))}
            >
              Dismiss
            </button>
          </p>
        )}
      </div>
      <div className="alert-actions">
        {alert.status === 'OPEN' && (
          <button
            type="button"
            className="primary"
            disabled={Boolean(pending)}
            onClick={onClaim}
            aria-busy={pending === 'claim'}
          >
            {pending === 'claim' ? 'Claiming…' : 'Claim'}
          </button>
        )}
        {canManage && (
          <>
            <button
              type="button"
              disabled={Boolean(pending)}
              onClick={onRelease}
              aria-busy={pending === 'release'}
            >
              {pending === 'release' ? 'Releasing…' : 'Release'}
            </button>
            <button
              type="button"
              className="primary"
              disabled={Boolean(pending)}
              onClick={onResolve}
            >
              Resolve
            </button>
          </>
        )}
      </div>
    </li>
  );
}

function formatTime(iso: string): string {
  try {
    return new Date(iso).toLocaleTimeString(undefined, { hour12: false });
  } catch {
    return iso;
  }
}
