import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { resetAuthStoreForTests, useAuthStore } from './authStore';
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

describe('authStore (D17 cookie session)', () => {
  let fetchMock: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    resetAuthStoreForTests();
    fetchMock = vi.fn();
    vi.stubGlobal('fetch', fetchMock);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    resetAuthStoreForTests();
  });

  it('logs in with access token in memory only and hydrates user/store context', async () => {
    const accessToken = 'access-secret-token';
    const calls: Array<{ url: string; init?: RequestInit }> = [];
    fetchMock.mockImplementation(async (input: string | URL | Request, init?: RequestInit) => {
      const url = String(input);
      calls.push({ url, init });
      if (url === '/api/auth/login') {
        return ok({ access_token: accessToken, token_type: 'Bearer', expires_in: 900 });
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
    expect(calls[0].init?.credentials).toBe('include');
    expect(calls[1].init?.credentials).toBe('include');
    expect((calls[1].init?.headers as Record<string, string>).Authorization).toBe(
      `Bearer ${accessToken}`,
    );

    const state = useAuthStore.getState();
    expect(state.status).toBe('authenticated');
    expect(state.stores).toHaveLength(2);
    expect(state.selectedStoreId).toBe('store-1');
    expect(getRequestStoreId()).toBe('store-1');
    expect(getAccessToken()).toBe(accessToken);

    const storageDump = JSON.stringify(window.localStorage) + JSON.stringify(window.sessionStorage);
    expect(storageDump).not.toContain(accessToken);
    expect(window.localStorage.getItem('shopops:selectedStoreId')).toBe('store-1');
  });

  it('rejects invalid or missing store roles instead of defaulting to OPS', async () => {
    fetchMock.mockImplementation(async (input: string | URL | Request) => {
      if (String(input) === '/api/auth/login') {
        return ok({ access_token: 'access-token', token_type: 'Bearer', expires_in: 900 });
      }
      return ok({
        user: { id: 'u-1', username: 'operator' },
        stores: [
          { store_id: 'store-valid', name: '合法', role: 'CS' },
          { store_id: 'store-unknown', name: '非法', role: 'OWNER' },
          { store_id: 'store-missing', name: '缺角色' },
        ],
      });
    });

    await useAuthStore.getState().login('operator', 'password');
    expect(useAuthStore.getState().stores).toEqual([
      { storeId: 'store-valid', name: '合法', role: 'CS' },
    ]);
    expect(useAuthStore.getState().stores.some((store) => store.role === 'OPS')).toBe(false);
  });

  it('does not leave partial auth state when /auth/me fails after login', async () => {
    fetchMock.mockImplementation(async (input: string | URL | Request) => {
      if (String(input) === '/api/auth/login') {
        return ok({ access_token: 'access-token', token_type: 'Bearer', expires_in: 900 });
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
    expect(useAuthStore.getState().status).toBe('unknown');
  });

  it('registers without creating a fake logged-in session', async () => {
    fetchMock.mockResolvedValueOnce(
      ok({ user: { id: 'u-new', username: 'new-user' }, stores: [] }),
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

  it('bootstrap refreshes via HttpOnly cookie (empty body) then hydrates /me', async () => {
    const calls: Array<{ url: string; init?: RequestInit }> = [];
    fetchMock.mockImplementation(async (input: string | URL | Request, init?: RequestInit) => {
      const url = String(input);
      calls.push({ url, init });
      if (url === '/api/auth/refresh') {
        return ok({ access_token: 'restored-access', token_type: 'Bearer', expires_in: 900 });
      }
      if (url === '/api/auth/me') {
        return ok({
          user: { id: 'u-1', username: 'operator' },
          stores: [{ store_id: 'store-1', name: 'A', role: 'OPS' }],
        });
      }
      throw new Error(`unexpected ${url}`);
    });

    await useAuthStore.getState().bootstrap();

    expect(calls.map((call) => call.url)).toEqual(['/api/auth/refresh', '/api/auth/me']);
    const refresh = calls[0].init;
    expect(refresh?.method).toBe('POST');
    expect(refresh?.credentials).toBe('include');
    expect(refresh?.body).toBeUndefined();
    expect((refresh?.headers as Record<string, string>).Authorization).toBeUndefined();
    expect(useAuthStore.getState().status).toBe('authenticated');
    expect(getAccessToken()).toBe('restored-access');
    expect(getRequestStoreId()).toBe('store-1');
  });

  it('bootstrap stays anonymous when refresh cookie is absent/expired (401)', async () => {
    fetchMock.mockResolvedValueOnce(
      jsonResponse(
        { code: 'UNAUTHORIZED', message: 'unauthorized', details: {}, trace_id: 't', request_id: 'r' },
        401,
      ),
    );
    await useAuthStore.getState().bootstrap();
    expect(useAuthStore.getState().status).toBe('anonymous');
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(fetchMock.mock.calls[0][0]).toBe('/api/auth/refresh');
  });

  it('bootstrap surfaces transient refresh failure with retry instead of logging out', async () => {
    fetchMock.mockRejectedValueOnce(new TypeError('network down'));
    await useAuthStore.getState().bootstrap();
    expect(useAuthStore.getState().status).toBe('error');
    expect(useAuthStore.getState().bootstrapError).toBeTruthy();
  });

  it('refreshMe updates roles/stores and switches selection when current store disappears', async () => {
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
    fetchMock.mockResolvedValueOnce(
      ok({
        user: { id: 'u-1', username: 'operator' },
        stores: [{ store_id: 'store-2', name: 'B', role: 'STORE_ADMIN' }],
      }),
    );

    await useAuthStore.getState().refreshMe();
    expect(useAuthStore.getState().selectedStoreId).toBe('store-2');
    expect(useAuthStore.getState().stores[0].role).toBe('STORE_ADMIN');
    expect(useAuthStore.getState().storeEpoch).toBe(3);
    expect(getRequestStoreId()).toBe('store-2');
  });

  it('switches store, validates membership, and increments epoch', () => {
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

  it('logs out locally and warns when server logout fails (cookie cannot be cleared by JS)', async () => {
    useAuthStore.setState({
      status: 'authenticated',
      user: { id: 'u-1', username: 'operator' },
      stores: [{ storeId: 'store-1', name: 'A', role: 'OPS' }],
      selectedStoreId: 'store-1',
    });
    fetchMock.mockRejectedValueOnce(new Error('network down'));

    await useAuthStore.getState().logout();

    expect(useAuthStore.getState().status).toBe('anonymous');
    expect(useAuthStore.getState().user).toBeNull();
    expect(getRequestStoreId()).toBeNull();
    expect(getAccessToken()).toBeNull();
    expect(useAuthStore.getState().logoutWarning).toContain('服务端会话可能尚未撤销');
    const storageDump = JSON.stringify(window.localStorage) + JSON.stringify(window.sessionStorage);
    expect(storageDump).not.toContain('refresh');
    expect(storageDump).not.toContain('access');
  });

  it('logout calls backend with credentials include to clear refresh cookie', async () => {
    useAuthStore.setState({
      status: 'authenticated',
      user: { id: 'u-1', username: 'operator' },
      stores: [{ storeId: 'store-1', name: 'A', role: 'OPS' }],
      selectedStoreId: 'store-1',
    });
    fetchMock.mockResolvedValueOnce(ok({}));
    await useAuthStore.getState().logout();
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/auth/logout');
    expect(init.method).toBe('POST');
    expect(init.credentials).toBe('include');
    expect(useAuthStore.getState().status).toBe('anonymous');
    expect(useAuthStore.getState().logoutWarning).toBeNull();
  });
});
