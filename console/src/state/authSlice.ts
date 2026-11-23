import { createSlice, createAsyncThunk, type PayloadAction } from '@reduxjs/toolkit';
import { login as loginApi } from '../api/auth';
import type { LoginRequest, User } from '../api/types';
import { ApiError } from '../api/client';

/**
 * Session lives in memory only. The token is never persisted to localStorage
 * or any other storage: a page reload always returns to sign-in, which is the
 * safe default for an air-gapped operator console.
 */
export interface AuthState {
  token: string | null;
  user: User | null;
  /** Epoch ms at which the token expires. */
  expiresAt: number | null;
  status: 'idle' | 'loading' | 'authenticated' | 'unauthenticated';
  error: string | null;
}

const initialState: AuthState = {
  token: null,
  user: null,
  expiresAt: null,
  status: 'idle',
  error: null,
};

export const loginThunk = createAsyncThunk<
  { token: string; user: User; expiresAt: number },
  LoginRequest,
  { rejectValue: string }
>('auth/login', async (creds, { rejectWithValue }) => {
  try {
    const res = await loginApi(creds);
    return {
      token: res.accessToken,
      user: res.user,
      expiresAt: Date.now() + res.expiresInSec * 1000,
    };
  } catch (e) {
    if (e instanceof ApiError) return rejectWithValue(e.detail || e.problem.title);
    return rejectWithValue('Sign-in failed');
  }
});

const authSlice = createSlice({
  name: 'auth',
  initialState,
  reducers: {
    /** Force sign-out (token expired, 401, or user action). Token is dropped. */
    clearAuth(state) {
      state.token = null;
      state.user = null;
      state.expiresAt = null;
      state.status = 'unauthenticated';
      state.error = null;
    },
    setAuthError(state, action: PayloadAction<string>) {
      state.error = action.payload;
    },
  },
  extraReducers: (b) => {
    b.addCase(loginThunk.pending, (s) => {
      s.error = null;
      s.status = 'loading';
    })
      .addCase(loginThunk.fulfilled, (s, a) => {
        s.token = a.payload.token;
        s.user = a.payload.user;
        s.expiresAt = a.payload.expiresAt;
        s.status = 'authenticated';
        s.error = null;
      })
      .addCase(loginThunk.rejected, (s, a) => {
        s.token = null;
        s.user = null;
        s.expiresAt = null;
        s.status = 'unauthenticated';
        s.error = a.payload ?? 'Sign-in failed';
      });
  },
});

export const { clearAuth, setAuthError } = authSlice.actions;
export default authSlice.reducer;
