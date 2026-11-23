/**
 * Root component of the operator console.
 *
 * Decides which screen to show:
 *   - NOT signed in  -> the login form only.
 *   - signed in      -> the full operator console (map + alerts + asset
 *                        detail + legend + zone membership table).
 *
 * While signed in it also starts the live alert feed and stops it on sign-out.
 *
 * Notes for newcomers:
 *   - `useAppSelector` reads a piece of state from the Redux store.
 *   - `useAppDispatch` sends actions to update that state.
 *   - `useEffect` with a return function runs the setup when `token` changes
 *     and runs the returned cleanup (stopping the feed) when it changes again
 *     or the component unmounts.
 */
import { useEffect } from 'react';
import { useAppDispatch, useAppSelector } from './state/store';
import { store } from './state/store';
import { clearAuth } from './state/authSlice';
import { loadActiveAlerts } from './state/alertsSlice';
import { LoginForm } from './components/LoginForm';
import { ConnectionBadge } from './components/ConnectionBadge';
import { MapView } from './map/MapView';
import { AlertPanel } from './components/AlertPanel';
import { AssetDetail } from './components/AssetDetail';
import { Legend } from './components/Legend';
import { ZoneMembershipTable } from './components/ZoneMembershipTable';
import { LiveAnnouncer } from './components/LiveAnnouncer';
import { AlertFeed } from './live/alertFeed';
import { announcer } from './a11y/announcer';

export function App(): JSX.Element {
  const dispatch = useAppDispatch();
  const token = useAppSelector((s) => s.auth.token);
  const user = useAppSelector((s) => s.auth.user);
  const truncated = useAppSelector((s) => s.ui.truncatedViewport);

  // Start the alert feed while signed in; stop on sign-out.
  // Live positions bypass React (see src/live/positionStore.ts) for speed.
  useEffect(() => {
    if (!token) return;
    void dispatch(loadActiveAlerts());
    const feed = new AlertFeed(dispatch, () => store_token());
    feed.start();
    return () => feed.stop();
  }, [token, dispatch]);

  // Not signed in: show the login screen only.
  if (!token || !user) {
    return (
      <main className="login-screen">
        <LoginForm />
      </main>
    );
  }

  // Signed in: show the operator console.
  return (
    <div className="console">
      <header className="console-header">
        <div className="brand">
          <span className="brand-mark" aria-hidden="true">▣</span>
          <h1 className="brand-title">Zone Watch</h1>
        </div>
        <div className="header-right">
          <ConnectionBadge />
          <span className="user-chip" aria-label={`Signed in as ${user.username}, role ${user.role}`}>
            <span className="user-name">{user.username}</span>
            <span className="user-role">{user.role.toLowerCase()}</span>
          </span>
          <button
            type="button"
            className="link-btn"
            onClick={() => {
              announcer.flush();
              dispatch(clearAuth());
            }}
          >
            Sign out
          </button>
        </div>
      </header>

      {/* Shown when the viewport is too zoomed-out to display every asset. */}
      {truncated && (
        <p className="banner banner-warn" role="status">
          This view is incomplete — zoom in to see the remaining assets.
        </p>
      )}

      <main className="console-main">
        <div className="map-column">
          <MapView />
          <Legend />
        </div>
        <div className="side-column">
          <AlertPanel />
          <AssetDetail />
          <ZoneMembershipTable />
        </div>
      </main>

      <LiveAnnouncer />
    </div>
  );
}

/** Reads the token directly from the store for the live feed (outside React). */
function store_token(): string | null {
  return store.getState().auth.token;
}
