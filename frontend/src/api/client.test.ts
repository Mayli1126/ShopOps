import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { apiData, onSessionExpired, resolveRequestUrl } from './client';
import { ApiError } from './errors';
import { clearRequestStoreId, setRequestStoreId } from '@/auth/storeContext';
import { clearAccessToken, getAccessToken, setAccessToken } from '@/auth/tokenMemory';

function jsonResponse(body: unknown, status = 200, headers: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json', ...headers },
  });
}

function ok<T>(data: T): Response {
  return jsonResponse({
    code: 'OK',
    message: 'success',
    data,
    trace_id: 'server-trace',
    request_id: 'server-request',
  });
}

function errorResponse(code: string, status: number, extra: Record<string, unknown> = {}): Response {
  return jsonResponse(
    {
      code,
      message: code,
      details: {},
      trace_id: 'server-trace',
      request_id: 'server-request',
      ...extra,
    },
    status,
  );
}

describe('api client (D17 cookie refresh)', () => {
  let fetchMock: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    clearAccessToken();
    clearRequestStoreId();
    fetchMock = vi.fn();
    vi.stubGlobal('fetch', fetchMock);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    clearAccessToken();
    clearRequestStoreId();
  });

  it('parses success envelope and injects auth, store, trace, idempotency and credentials include', async () => {
    setAccessToken('access-1');
    setRequestStoreId('store-1');
    fetchMock.mockResolvedValueOnce(ok({ id: 'product-1' }));

    const result = await apiData<{ id: string }>('/api/ops/products', {
      method: 'POST',
      body: { name: 'demo' },
    });

    expect(result).toEqual({ id: 'product-1' });
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/ops/products');
    expect(init.credentials).toBe('include');
    expect(init.method).toBe('POST');
    const headers = init.headers as Record<string, string>;
    expect(headers.Authorization).toBe('Bearer access-1');
    expect(headers['X-Store-Id']).toBe('store-1');
    expect(headers['X-Trace-Id']).toMatch(/^[0-9a-f-]{36}$/);
    expect(headers['X-Trace-Id'][14]).toBe('7');
    expect(headers['Idempotency-Key']).toMatch(/^[0-9a-f-]{36}$/);
    expect(headers['Idempotency-Key'][14]).toBe('7');
    expect(JSON.parse(String(init.body))).toEqual({ name: 'demo' });
  });

  it('does not add idempotency key to GET requests', async () => {
    setRequestStoreId('store-1');
    fetchMock.mockResolvedValueOnce(ok([]));
    await apiData('/api/ops/products');
    const [, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect((init.headers as Record<string, string>)['Idempotency-Key']).toBeUndefined();
  });

  it('maps error envelope code to readable catalog message and retry metadata', async () => {
    setRequestStoreId('store-1');
    fetchMock.mockResolvedValueOnce(
      errorResponse('INVENTORY_INSUFFICIENT', 409, {
        trace_id: 'trace-409',
        request_id: 'req-409',
      }),
    );

    await expect(apiData('/api/ops/products', { method: 'POST' })).rejects.toMatchObject({
      code: 'INVENTORY_INSUFFICIENT',
      httpStatus: 409,
      traceId: 'trace-409',
      requestId: 'req-409',
      source: 'http',
    });
  });

  it('uses catalog description for known codes and rate-limit Retry-After', async () => {
    setRequestStoreId('store-1');
    fetchMock.mockResolvedValueOnce(errorResponse('RATE_LIMITED', 429, { message: 'slow down' }));

    await expect(apiData('/api/ops/products')).rejects.toMatchObject({
      code: 'RATE_LIMITED',
      userMessage: '请求过于频繁，触发限流',
      httpStatus: 429,
    });

    fetchMock.mockResolvedValueOnce(
      jsonResponse(
        { code: 'REQUEST_IN_PROGRESS', message: 'processing', details: {}, trace_id: 't', request_id: 'r' },
        409,
        { 'Retry-After': '7' },
      ),
    );
    await expect(apiData('/api/ops/products', { method: 'POST' })).rejects.toMatchObject({
      code: 'REQUEST_IN_PROGRESS',
      retryAfterSeconds: 7,
      retryable: true,
    });
  });

  it('refreshes via cookie (no body/auth header) on 401 and retries with same trace/key', async () => {
    setAccessToken('access-old');
    setRequestStoreId('store-1');

    const calls: Array<{ url: string; init: RequestInit }> = [];
    fetchMock.mockImplementation(async (input: string | URL | Request, init?: RequestInit) => {
      const url = String(input);
      calls.push({ url, init: init ?? {} });
      if (url === '/api/ops/products' && calls.filter((call) => call.url === url).length === 1) {
        return errorResponse('UNAUTHORIZED', 401);
      }
      if (url === '/api/auth/refresh') {
        return ok({
          access_token: 'access-new',
          token_type: 'Bearer',
          expires_in: 900,
        });
      }
      return ok({ id: 'saved' });
    });

    const result = await apiData<{ id: string }>('/api/ops/products', {
      method: 'POST',
      body: { name: 'x' },
    });

    expect(result).toEqual({ id: 'saved' });
    expect(calls.map((call) => call.url)).toEqual([
      '/api/ops/products',
      '/api/auth/refresh',
      '/api/ops/products',
    ]);
    const refreshInit = calls[1].init;
    expect(refreshInit.method).toBe('POST');
    expect(refreshInit.credentials).toBe('include');
    expect(refreshInit.body).toBeUndefined();
    const refreshHeaders = refreshInit.headers as Record<string, string>;
    expect(refreshHeaders.Authorization).toBeUndefined();
    expect(refreshHeaders['Content-Type']).toBeUndefined();

    const firstHeaders = calls[0].init.headers as Record<string, string>;
    const retryHeaders = calls[2].init.headers as Record<string, string>;
    expect(retryHeaders.Authorization).toBe('Bearer access-new');
    expect(retryHeaders['Idempotency-Key']).toBe(firstHeaders['Idempotency-Key']);
    expect(retryHeaders['X-Trace-Id']).toBe(firstHeaders['X-Trace-Id']);
    expect(getAccessToken()).toBe('access-new');
  });

  it('shares a single cookie refresh call for concurrent 401 responses', async () => {
    setAccessToken('access-old');
    setRequestStoreId('store-1');

    let refreshCalls = 0;
    const firstAttempts = new Set<string>();
    fetchMock.mockImplementation(async (input: string | URL | Request) => {
      const url = String(input);
      if (url === '/api/auth/refresh') {
        refreshCalls += 1;
        return ok({ access_token: 'access-new', token_type: 'Bearer', expires_in: 900 });
      }
      if (!firstAttempts.has(url)) {
        firstAttempts.add(url);
        return errorResponse('UNAUTHORIZED', 401);
      }
      return ok({ url });
    });

    const [a, b] = await Promise.all([
      apiData<{ url: string }>('/api/ops/products'),
      apiData<{ url: string }>('/api/ops/inventory'),
    ]);
    expect(a.url).toBe('/api/ops/products');
    expect(b.url).toBe('/api/ops/inventory');
    expect(refreshCalls).toBe(1);
  });

  it('emits session expired when cookie refresh returns 401', async () => {
    setAccessToken('access-old');
    setRequestStoreId('store-1');
    const listener = vi.fn();
    const unsubscribe = onSessionExpired(listener);
    fetchMock.mockImplementation(async (input: string | URL | Request) => {
      if (String(input) === '/api/auth/refresh') return errorResponse('UNAUTHORIZED', 401);
      return errorResponse('UNAUTHORIZED', 401);
    });

    await expect(apiData('/api/ops/products')).rejects.toBeInstanceOf(ApiError);
    expect(listener).toHaveBeenCalledTimes(1);
    expect(getAccessToken()).toBeNull();
    unsubscribe();
  });

  it('does not emit session expired on transient refresh failure', async () => {
    setAccessToken('access-old');
    setRequestStoreId('store-1');
    const listener = vi.fn();
    const unsubscribe = onSessionExpired(listener);
    fetchMock.mockImplementation(async (input: string | URL | Request) => {
      if (String(input) === '/api/auth/refresh') return errorResponse('INTERNAL_ERROR', 500);
      return errorResponse('UNAUTHORIZED', 401);
    });

    await expect(apiData('/api/ops/products')).rejects.toMatchObject({
      code: 'INTERNAL_ERROR',
      httpStatus: 500,
    });
    expect(listener).not.toHaveBeenCalled();
    unsubscribe();
  });

  it('maps network errors and timeouts to client errors', async () => {
    setRequestStoreId('store-1');
    fetchMock.mockRejectedValueOnce(new TypeError('network down'));
    await expect(apiData('/api/ops/products')).rejects.toMatchObject({
      code: 'NETWORK_ERROR',
      source: 'network',
      retryable: true,
    });

    fetchMock.mockImplementationOnce(
      (_input: string | URL | Request, init?: RequestInit) =>
        new Promise((_resolve, reject) => {
          init?.signal?.addEventListener('abort', () => reject(new DOMException('aborted', 'AbortError')));
        }),
    );
    await expect(apiData('/api/ops/products', { timeoutMs: 5 })).rejects.toMatchObject({
      code: 'REQUEST_TIMEOUT',
      source: 'timeout',
      retryable: true,
    });
  });

  it('rejects store-scoped requests without store context and skips store header for public routes', async () => {
    fetchMock.mockResolvedValueOnce(ok({}));
    await expect(apiData('/api/ops/products')).rejects.toMatchObject({
      code: 'FORBIDDEN',
      source: 'client',
    });
    expect(fetchMock).not.toHaveBeenCalled();

    fetchMock.mockResolvedValueOnce(ok({}));
    await apiData('/api/auth/login', { method: 'POST', body: {} });
    const [, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect((init.headers as Record<string, string>)['X-Store-Id']).toBeUndefined();
    expect(init.credentials).toBe('include');
  });

  it('supports resolving a configured base URL', () => {
    expect(resolveRequestUrl('/api/auth/me')).toBe('/api/auth/me');
  });
});
