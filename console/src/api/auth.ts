import { http } from './client';
import type { LoginRequest, LoginResponse } from './types';

/** `POST /api/v1/auth/login` — public (no bearer). */
export function login(credentials: LoginRequest): Promise<LoginResponse> {
  return http.post<LoginResponse>('/api/v1/auth/login', credentials);
}
