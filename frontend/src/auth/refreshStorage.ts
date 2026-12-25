export type RefreshStorageMode = 'memory' | 'cookie';

export interface RefreshTokenStorage {
  readonly mode: RefreshStorageMode;
  load(): Promise<string | null>;
  save(token: string): Promise<void>;
  clear(): Promise<void>;
}

/**
 * Test-only substitute for isolated unit tests. It is not a runtime default.
 * D17 production path is CookieRefreshTokenStorage (HttpOnly cookie).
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
 * D17 adapter: refresh token lives in an HttpOnly SameSite=Lax cookie
 * (name: shopops_refresh_token, Path=/api/auth), managed by the browser and backend.
 * JavaScript must never read or write the cookie value.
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
  if (storage === null) storage = new CookieRefreshTokenStorage();
  return storage;
}

export function setRefreshTokenStorageForTests(next: RefreshTokenStorage | null): void {
  storage = next;
}
