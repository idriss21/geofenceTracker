/**
 * The single Redux store for the whole app.
 *
 * Redux keeps the app's shared state in ONE place, so any component can read
 * or update it without passing props down through every level. The state is
 * split into "slices" — one file per concern:
 *
 *   - auth        : the signed-in operator + token (kept in memory only).
 *   - alerts      : active alerts (the single source of truth).
 *   - connection  : live / reconnecting / offline status.
 *   - ui          : UI selections, zones, dialog open/close state.
 *
 * `configureStore` combines those slices into one store. We also export two
 * typed hooks (`useAppDispatch` to send actions, `useAppSelector` to read
 * state) so components get full TypeScript auto-complete and type safety.
 */
import { configureStore } from '@reduxjs/toolkit';
import { useDispatch, useSelector, type TypedUseSelectorHook } from 'react-redux';
import authReducer from './authSlice';
import alertsReducer from './alertsSlice';
import connectionReducer from './connectionSlice';
import uiReducer from './uiSlice';

export const store = configureStore({
  reducer: {
    auth: authReducer,
    alerts: alertsReducer,
    connection: connectionReducer,
    ui: uiReducer,
  },
  middleware: (getDefaultMiddleware) =>
    getDefaultMiddleware({ serializableCheck: { warnAfter: 128 } }),
});

// These types describe the whole state and the dispatch function. They are
// used to type the hooks below so every component gets auto-complete.
export type RootState = ReturnType<typeof store.getState>;
export type AppDispatch = typeof store.dispatch;

// Typed versions of the Redux hooks. Use these (not the plain ones) in
// components, e.g.:
//   const token = useAppSelector((s) => s.auth.token);
//   const dispatch = useAppDispatch();
export const useAppDispatch: () => AppDispatch = useDispatch;
export const useAppSelector: TypedUseSelectorHook<RootState> = useSelector;
