import { apiData } from './client';
import type { AuthTokens, MeResult } from './types';

export interface LoginRequest {
  username: string;
  password: string;
}

export interface RegisterRequest {
  username: string;
  password: string;
  nickname?: string;
}

export const authApi = {
  login(body: LoginRequest): Promise<AuthTokens> {
    return apiData<AuthTokens>('/api/auth/login', {
      method: 'POST',
      auth: false,
      body,
    });
  },

  register(body: RegisterRequest): Promise<MeResult> {
    return apiData<MeResult>('/api/auth/register', {
      method: 'POST',
      auth: false,
      body,
    });
  },

  me(): Promise<MeResult> {
    return apiData<MeResult>('/api/auth/me');
  },

  logout(): Promise<unknown> {
    return apiData<unknown>('/api/auth/logout', { method: 'POST' });
  },
};
