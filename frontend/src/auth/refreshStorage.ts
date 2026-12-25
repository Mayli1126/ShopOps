export type RefreshStorageMode = 'memory' | 'cookie';

export interface RefreshTokenStorage {
  readonly mode: RefreshStorageMode;
  load(): Promise<string | null>;
  save(token: string): Promise<void>;
  clear(): Promise<void>;
}

/**
 * T04 default: keep the opaque refresh token only in memory.
 * No localStorage/sessionStorage persistence is allowed for refresh tokens.
 */
export class MemoryRefreshTokenStorage implements RefreshTokenStorage {
  readonly mode = 'memory' as const;
  private token: string | null = null;

  async load(): Promise<string | null> {
    return this.token;
  }

  async save(token: string): Promise<void> {
    this.token = token;
  }

  async clear(): Promise<void> {
    this.token = null;
  }
}

/**
 * Adapter placeholder for T06 HttpOnly Cookie mode.
 * JavaScript must not read the refresh token; the browser sends the cookie
 * with same-origin /api/auth/refresh requests.
 */
export class CookieRefreshTokenStorage implements RefreshTokenStorage {
  readonly mode = 'cookie' as const;

  async load(): Promise<string | null> {
    return null;
  }

  async save(): Promise<void> {
    return undefined;
  }

  async clear(): Promise<void> {
    return undefined;
  }
}

let storage: RefreshTokenStorage | null = null;

export function getRefreshTokenStorage(): RefreshTokenStorage {
  if (storage === null) {
    const configured = import.meta.env.VITE_AUTH_REFRESH_MODE;
    storage = configured === 'cookie'
      ? new CookieRefreshTokenStorage()
      : new MemoryRefreshTokenStorage();
  }
  return storage;
}

export function setRefreshTokenStorageForTests(next: RefreshTokenStorage | null): void {
  storage = next;
}
