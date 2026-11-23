import { useState } from 'react';
import { useAppDispatch, useAppSelector } from '../state/store';
import { loginThunk } from '../state/authSlice';

/**
 * Sign-in form for the seeded OPERATOR / SUPERVISOR accounts. The token is kept
 * in memory only. Validation is client-side length checks; the server is the
 * authority.
 */
export function LoginForm(): JSX.Element {
  const dispatch = useAppDispatch();
  const error = useAppSelector((s) => s.auth.error);
  const status = useAppSelector((s) => s.auth.status);
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [touched, setTouched] = useState(false);

  const usernameError = touched && username.trim().length === 0 ? 'Username is required' : '';
  const passwordError = touched && password.length === 0 ? 'Password is required' : '';
  const canSubmit = username.trim().length > 0 && password.length > 0 && status !== 'loading';

  const onSubmit = (e: React.FormEvent): void => {
    e.preventDefault();
    setTouched(true);
    if (username.trim().length === 0 || password.length === 0) return;
    void dispatch(loginThunk({ username: username.trim(), password }));
  };

  return (
    <div className="login-card">
      <h1 className="login-title">Zone Watch</h1>
      <p className="login-subtitle">Operator console — sign in</p>
      <form onSubmit={onSubmit} noValidate aria-describedby={error ? 'login-error' : undefined}>
        <div className="field">
          <label htmlFor="username">Username</label>
          <input
            id="username"
            name="username"
            type="text"
            autoComplete="username"
            value={username}
            onChange={(e) => setUsername(e.target.value)}
            aria-invalid={Boolean(usernameError)}
            aria-describedby={usernameError ? 'username-error' : undefined}
            required
          />
          {usernameError && (
            <span id="username-error" className="field-error" role="alert">
              {usernameError}
            </span>
          )}
        </div>
        <div className="field">
          <label htmlFor="password">Password</label>
          <input
            id="password"
            name="password"
            type="password"
            autoComplete="current-password"
            value={password}
            onChange={(e) => setPassword(e.target.value)}
            aria-invalid={Boolean(passwordError)}
            aria-describedby={passwordError ? 'password-error' : undefined}
            required
          />
          {passwordError && (
            <span id="password-error" className="field-error" role="alert">
              {passwordError}
            </span>
          )}
        </div>
        <button type="submit" className="primary" disabled={!canSubmit}>
          {status === 'loading' ? 'Signing in…' : 'Sign in'}
        </button>
        {error && (
          <p id="login-error" className="login-error" role="alert">
            {error}
          </p>
        )}
      </form>
    </div>
  );
}
