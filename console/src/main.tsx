/**
 * Entry point of the application.
 *
 * This file runs ONCE when the page first loads. It does three things, in
 * order:
 *
 *   1. Connects the API client to the Redux store so every backend request
 *      automatically includes the sign-in token (kept in memory only).
 *   2. Starts a tiny background timer that signs the user out a few seconds
 *      before their token expires.
 *   3. Renders the root <App /> React component into the <div id="root"> in
 *      index.html, wrapped in the Redux store so any component can read
 *      shared state.
 *
 * If you are new to React/Redux: `Provider` makes the Redux store available
 * to every component below it. `StrictMode` is a React helper that surfaces
 * common bugs in development (it does not affect production).
 */
import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { Provider } from 'react-redux';
import { store } from './state/store';
import { configureClient } from './api/client';
import { clearAuth } from './state/authSlice';
import { App } from './App';
import './styles.css';

// 1) Wire the API client to the in-memory token (read) and to a 401 handler
//    that returns the operator to sign-in. The token never leaves memory.
configureClient({
  token: () => store.getState().auth.token,
  onUnauthorized: () => store.dispatch(clearAuth()),
});

// 2) Watch `expiresAt`: sign out a little before the token expires so we never
//    send an expired token. Runs once per second; cheap.
setInterval(() => {
  const { expiresAt } = store.getState().auth;
  if (expiresAt !== null && Date.now() > expiresAt - 5000) {
    store.dispatch(clearAuth());
  }
}, 1000);

// 3) Mount the React app. `#root` is the <div id="root"> in index.html.
const root = document.getElementById('root');
if (!root) throw new Error('Missing #root element');

createRoot(root).render(
  <StrictMode>
    <Provider store={store}>
      <App />
    </Provider>
  </StrictMode>,
);
