import { useEffect, useRef, useState } from 'react';
import { useAppDispatch, useAppSelector } from '../state/store';
import { resolveAlertThunk, clearAlertError } from '../state/alertsSlice';
import { closeResolveDialog } from '../state/uiSlice';
import { trapFocus } from '../a11y/focus';

const MIN_NOTE = 1;
const MAX_NOTE = 500;

/**
 * Focus-trapped resolve dialog. The note is required (1..500 chars) with a
 * visible counter. Escape closes the dialog and returns focus. We wait for the
 * server answer; nothing is updated optimistically.
 */
export function ResolveDialog(): JSX.Element | null {
  const dispatch = useAppDispatch();
  const alertId = useAppSelector((s) => s.ui.resolveDialogFor);
  const alert = useAppSelector((s) => (alertId ? s.alerts.byId[alertId] : undefined));
  const pending = useAppSelector((s) => (alertId ? s.alerts.pending[alertId] : undefined));
  const errorMsg = useAppSelector((s) => (alertId ? s.alerts.errors[alertId] : undefined));
  const [note, setNote] = useState('');
  const panelRef = useRef<HTMLDivElement>(null);

  // Reset the note whenever a different alert opens.
  useEffect(() => {
    if (alertId) {
      setNote('');
      if (alertId) dispatch(clearAlertError(alertId));
    }
  }, [alertId, dispatch]);

  // Trap focus and handle Escape while open; restore focus on close.
  useEffect(() => {
    if (!alertId || !panelRef.current) return;
    const release = trapFocus(panelRef.current);
    const onKeydown = (e: KeyboardEvent): void => {
      if (e.key === 'Escape') {
        e.preventDefault();
        dispatch(closeResolveDialog());
      }
    };
    document.addEventListener('keydown', onKeydown);
    return () => {
      release();
      document.removeEventListener('keydown', onKeydown);
    };
  }, [alertId, dispatch]);

  if (!alertId || !alert) return null;

  const trimmed = note.trim();
  const valid = trimmed.length >= MIN_NOTE && trimmed.length <= MAX_NOTE;
  const remaining = MAX_NOTE - note.length;

  const onSubmit = async (e: React.FormEvent): Promise<void> => {
    e.preventDefault();
    if (!valid || pending) return;
    const result = await dispatch(resolveAlertThunk({ id: alertId, note: trimmed }));
    if (resolveAlertThunk.fulfilled.match(result)) {
      dispatch(closeResolveDialog());
    }
  };

  const onCancel = (): void => {
    dispatch(closeResolveDialog());
  };

  return (
    <div
      className="dialog-overlay"
      role="presentation"
      onClick={(e) => {
        if (e.target === e.currentTarget) onCancel();
      }}
    >
      <div
        ref={panelRef}
        className="dialog-panel"
        role="dialog"
        aria-modal="true"
        aria-labelledby="resolve-title"
        aria-describedby="resolve-desc"
      >
        <h2 id="resolve-title">Resolve alert {alert.alertId}</h2>
        <p id="resolve-desc" className="dialog-desc">
          Asset {alert.assetId} · Zone {alert.zoneId}
        </p>
        <form onSubmit={onSubmit}>
          <div className="field">
            <label htmlFor="resolve-note">
              Resolution note <span className="req" aria-hidden="true">*</span>
              <span className="counter" aria-live="polite">
                {note.length}/{MAX_NOTE}
              </span>
            </label>
            <textarea
              id="resolve-note"
              value={note}
              onChange={(e) => setNote(e.target.value.slice(0, MAX_NOTE))}
              rows={4}
              required
              minLength={MIN_NOTE}
              maxLength={MAX_NOTE}
              aria-required="true"
              aria-invalid={Boolean(errorMsg) || (note.length > 0 && !valid)}
              disabled={pending === 'resolve'}
              placeholder="Describe what you found and what you did (1 to 500 characters)."
            />
            <div className="note-hint">
              {remaining <= 50 ? `${remaining} characters remaining` : 'Required, 1 to 500 characters.'}
            </div>
          </div>
          {errorMsg && (
            <p className="alert-error" role="alert">
              {errorMsg}
            </p>
          )}
          <div className="dialog-actions">
            <button type="button" onClick={onCancel} disabled={pending === 'resolve'}>
              Cancel
            </button>
            <button
              type="submit"
              className="primary"
              disabled={!valid || pending === 'resolve'}
              aria-busy={pending === 'resolve'}
            >
              {pending === 'resolve' ? 'Resolving…' : 'Resolve'}
            </button>
          </div>
        </form>
      </div>
    </div>
  );
}
