import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  resetAuthStoreForTests,
  useAuthStore,
} from './authStore';
import {
  MemoryRefreshTokenStorage,
  setRefreshTokenStorageForTests,
} from './refreshStorage';
import { getRequestStoreId } from './storeContext';
import { getAccessToken } from './tokenMemory';

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

function ok<T>(data: T): Response {
  return jsonResponse({
    code: 'OK',
    message: 'success',
    data,
    trace_id: 't',
    request_id: 'r',
  });
}

describe('authStore', () => {
  let storage: MemoryRefreshTokenStorage;
  let fetchMock: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    storage = new MemoryRefreshTokenStorage();
    setRefreshTokenStorageForTests(storage);
    resetAuthStoreForTests();
    fetchMock = vi.fn();
    vi.stubGlobal('fetch', fetchMock);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    setRefreshTokenStorageForTests(null);
    resetAuthStoreForTests();
  });

  it('logs in, hydrates user/store context, and keeps access/refresh tokens out of web storage', async () => {
    const accessToken = 'access-secret-token';
    const refreshToken = 'refresh-secret-token';
    const calls: Array<{ url: string; init?: RequestInit }> = [];
    fetchMock.mockImplementation(async (input: string | URL | Request, init?: RequestInit) => {
      const url = String(input);
      calls.push({ url, init });
      if (url === '/api/auth/login') {
        return ok({
          access_token: accessToken,
          refresh_token: refreshToken,
          token_type: 'Bearer',
          expires_in: 900,
        });
      }
      if (url === '/api/auth/me') {
        return ok({
          user: { id: 'u-1', username: 'operator', nickname: '运营', platform_role: 'NONE' },
          stores: [
            { store_id: 'store-1', name: '演示店铺 A', role: 'OPS' },
            { store_id: 'store-2', name: '演示店铺 B', role: 'STORE_ADMIN' },
          ],
        });
      }
      throw new Error(`unexpected ${url}`);
    });

    await useAuthStore.getState().login('operator', 'password');

    expect(calls.map((call) => call.url)).toEqual(['/api/auth/login', '/api/auth/me']);
    expect(calls[0].init?.method).toBe('POST');
    expect((calls[1].init?.headers as Record<string, string>).Authorization).toBe(
      `Bearer ${accessToken}`,
    );

    const state = useAuthStore.getState();
    expect(state.status).toBe('authenticated');
    expect(state.user?.username).toBe('operator');
    expect(state.stores).toHaveLength(2);
    expect(state.selectedStoreId).toBe('store-1');
    expect(getRequestStoreId()).toBe('store-1');
    expect(getAccessToken()).toBe(accessToken);
    expect(await storage.load()).toBe(refreshToken);

    const storageDump = JSON.stringify(window.localStorage) + JSON.stringify(window.sessionStorage);
    expect(storageDump).not.toContain(accessToken);
    expect(storageDump).not.toContain(refreshToken);
    expect(window.localStorage.getItem('shopops:selectedStoreId')).toBe('store-1');
  });

  it('does not leave partial auth state when /auth/me fails after login', async () => {
    fetchMock.mockImplementation(async (input: string | URL | Request) => {
      if (String(input) === '/api/auth/login') {
        return ok({
          access_token: 'access-token',
          refresh_token: 'refresh-token',
          token_type: 'Bearer',
          expires_in: 900,
        });
      }
      return jsonResponse(
        { code: 'INTERNAL_ERROR', message: 'me failed', details: {}, trace_id: 't', request_id: 'r' },
        500,
      );
    });

    await expect(useAuthStore.getState().login('operator', 'wrong')).rejects.toMatchObject({
      code: 'INTERNAL_ERROR',
    });
    expect(getAccessToken()).toBeNull();
    expect(await storage.load()).toBeNull();
    expect(useAuthStore.getState().status).toBe('unknown');
  });

  it('registers without creating a fake logged-in session', async () => {
    fetchMock.mockResolvedValueOnce(
      ok({
        user: { id: 'u-new', username: 'new-user' },
        stores: [],
      }),
    );
    useAuthStore.setState({ status: 'anonymous' });

    const result = await useAuthStore.getState().register({
      username: 'new-user',
      password: 'password',
      nickname: '新用户',
    });
    expect(result.user.username).toBe('new-user');
    expect(useAuthStore.getState().status).toBe('anonymous');
    expect(getAccessToken()).toBeNull();
  });

  it('switches store, validates membership, and clears store-scoped epoch', () => {
    useAuthStore.setState({
      status: 'authenticated',
      user: { id: 'u-1', username: 'operator' },
      stores: [
        { storeId: 'store-1', name: 'A', role: 'OPS' },
        { storeId: 'store-2', name: 'B', role: 'CS' },
      ],
      selectedStoreId: 'store-1',
      storeEpoch: 2,
    });
    useAuthStore.getState().selectStore('store-2');
    expect(useAuthStore.getState().selectedStoreId).toBe('store-2');
    expect(useAuthStore.getState().storeEpoch).toBe(3);
    expect(getRequestStoreId()).toBe('store-2');

    useAuthStore.getState().selectStore('store-not-member');
    expect(useAuthStore.getState().selectedStoreId).toBe('store-2');
    expect(useAuthStore.getState().storeEpoch).toBe(3);
  });

  it('logs out locally even if logout request fails', async () => {
    useAuthStore.setState({
      status: 'authenticated',
      user: { id: 'u-1', username: 'operator' },
      stores: [{ storeId: 'store-1', name: 'A', role: 'OPS' }],
      selectedStoreId: 'store-1',
    });
    await storage.save('refresh-token');
    fetchMock.mockRejectedValueOnce(new Error('network down'));

    await useAuthStore.getState().logout();

    expect(useAuthStore.getState().status).toBe('anonymous');
    expect(useAuthStore.getState().user).toBeNull();
    expect(getRequestStoreId()).toBeNull();
    expect(getAccessToken()).toBeNull();
    expect(await storage.load()).toBeNull();
  });

  it('bootstrap without refresh token stays anonymous without network call', async () => {
    await useAuthStore.getState().bootstrap();
    expect(useAuthStore.getState().status).toBe('anonymous');
    expect(fetchMock).not.toHaveBeenCalled();
  });
});
