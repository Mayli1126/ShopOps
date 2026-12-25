import { getRequestStoreId } from '@/auth/storeContext';
import { clearAccessToken, getAccessToken, setAccessToken } from '@/auth/tokenMemory';
import {
  ApiError,
  codeForHttpStatus,
  getErrorDescription,
  parseRetryAfter,
} from './errors';
import { newIdempotencyKey, newTraceId } from './ids';
import type { AuthTokens } from './types';

export interface SuccessEnvelope<T> {
  code: 'OK';
  message: string;
  data: T;
  trace_id: string;
  request_id: string;
}

export interface ErrorEnvelope {
  code?: string;
  message?: string;
  details?: Record<string, unknown>;
  trace_id?: string;
  request_id?: string;
}

export type HttpMethod = 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE';

export interface RequestOptions {
  method?: HttpMethod;
  body?: unknown;
  auth?: boolean;
  storeScoped?: boolean;
  traceId?: string;
  idempotencyKey?: string;
  timeoutMs?: number;
  signal?: AbortSignal;
  headers?: Record<string, string>;
  fetchImpl?: typeof fetch;
}

export type RefreshOutcome =
  | { status: 'ok'; accessToken: string }
  | { status: 'unauthorized' }
  | { status: 'error'; error: ApiError };

const WRITE_METHODS = new Set<HttpMethod>(['POST', 'PUT', 'PATCH', 'DELETE']);
const PUBLIC_AUTH_PATHS = new Set(['/api/auth/login', '/api/auth/register', '/api/auth/refresh']);
const NO_REFRESH_RETRY_PATHS = PUBLIC_AUTH_PATHS;
const DEFAULT_TIMEOUT_MS = 15000;

type SessionExpiredListener = () => void;
const sessionExpiredListeners = new Set<SessionExpiredListener>();

let refreshPromise: Promise<RefreshOutcome> | null = null;

export function onSessionExpired(listener: SessionExpiredListener): () => void {
  sessionExpiredListeners.add(listener);
  return () => sessionExpiredListeners.delete(listener);
}

function emitSessionExpired(): void {
  for (const listener of sessionExpiredListeners) {
    try {
      listener();
    } catch {
      // UI listeners must never break the request pipeline.
    }
  }
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function apiBaseUrl(): string {
  const configured = import.meta.env.VITE_API_BASE_URL;
  if (typeof configured !== 'string' || configured === '') return '';
  return configured.replace(/\/$/, '');
}

export function resolveRequestUrl(path: string): string {
  if (/^https?:\/\//i.test(path)) return path;
  return `${apiBaseUrl()}${path.startsWith('/') ? path : `/${path}`}`;
}

function buildHeaders(
  path: string,
  method: HttpMethod,
  options: RequestOptions,
  traceId: string,
  idempotencyKey?: string,
): Record<string, string> {
  const headers: Record<string, string> = {
    Accept: 'application/json',
    'X-Trace-Id': traceId,
    ...(options.headers ?? {}),
  };
  if (options.body !== undefined && !(options.body instanceof FormData)) {
    headers['Content-Type'] = 'application/json';
  }

  const withAuth = options.auth ?? !PUBLIC_AUTH_PATHS.has(path);
  if (withAuth) {
    const token = getAccessToken();
    if (token) headers.Authorization = `Bearer ${token}`;
  }

  const storeScoped =
    options.storeScoped ?? (path.startsWith('/api/ops/') || path.startsWith('/api/agent/'));
  if (storeScoped) {
    const storeId = getRequestStoreId();
    if (!storeId) {
      throw new ApiError({
        code: 'FORBIDDEN',
        userMessage: '请先选择店铺',
        httpStatus: 403,
        source: 'client',
        retryable: false,
      });
    }
    headers['X-Store-Id'] = storeId;
  }

  if (idempotencyKey) headers['Idempotency-Key'] = idempotencyKey;
  return headers;
}

async function parseResponseBody(response: Response): Promise<unknown> {
  const text = await response.text();
  if (text.trim() === '') return null;
  try {
    return JSON.parse(text) as unknown;
  } catch {
    throw new ApiError({
      code: 'INVALID_RESPONSE',
      userMessage: '服务响应格式异常，请稍后重试',
      httpStatus: response.status,
      source: 'invalid-response',
      retryable: response.status >= 500,
    });
  }
}

function errorFromHttp(response: Response, payload: unknown): ApiError {
  const body = isRecord(payload) ? (payload as ErrorEnvelope) : {};
  const rawCode = typeof body.code === 'string' && body.code.trim() !== ''
    ? body.code
    : codeForHttpStatus(response.status);
  const description = getErrorDescription(rawCode);
  const backendMessage = typeof body.message === 'string' ? body.message : undefined;
  return new ApiError({
    code: rawCode,
    message: backendMessage,
    userMessage: description ?? backendMessage,
    httpStatus: response.status,
    details: isRecord(body.details) ? body.details : {},
    traceId: typeof body.trace_id === 'string' ? body.trace_id : undefined,
    requestId: typeof body.request_id === 'string' ? body.request_id : undefined,
    retryAfterSeconds: parseRetryAfter(response.headers.get('Retry-After')),
    source: 'http',
    retryable:
      response.status >= 500 ||
      rawCode === 'REQUEST_IN_PROGRESS' ||
      rawCode === 'RATE_LIMITED',
  });
}

function normalizeEnvelope<T>(payload: unknown, fallbackTraceId: string): SuccessEnvelope<T> | null {
  if (!isRecord(payload) || payload.code !== 'OK' || !('data' in payload)) return null;
  return {
    code: 'OK',
    message: typeof payload.message === 'string' ? payload.message : 'success',
    data: payload.data as T,
    trace_id: typeof payload.trace_id === 'string' && payload.trace_id
      ? payload.trace_id
      : fallbackTraceId,
    request_id: typeof payload.request_id === 'string' ? payload.request_id : '',
  };
}

function asRefreshError(error: unknown): ApiError {
  if (error instanceof ApiError) return error;
  return new ApiError({
    code: 'NETWORK_ERROR',
    userMessage: '网络异常，请检查连接后重试',
    source: 'network',
    retryable: true,
  });
}

/**
 * D17: refresh token is an HttpOnly cookie (Path=/api/auth).
 * POST /api/auth/refresh has no body and no Authorization header.
 */
async function performRefresh(fetchImpl?: typeof fetch): Promise<RefreshOutcome> {
  const traceId = newTraceId();
  const headers: Record<string, string> = {
    Accept: 'application/json',
    'X-Trace-Id': traceId,
  };
  const fetchFn = fetchImpl ?? globalThis.fetch;
  try {
    if (!fetchFn) throw new Error('fetch unavailable');
    const response = await fetchFn(resolveRequestUrl('/api/auth/refresh'), {
      method: 'POST',
      credentials: 'include',
      headers,
    });
    let payload: unknown;
    try {
      payload = await parseResponseBody(response);
    } catch (error) {
      return { status: 'error', error: asRefreshError(error) };
    }
    if (!response.ok) {
      if (response.status === 401) {
        clearAccessToken();
        return { status: 'unauthorized' };
      }
      return { status: 'error', error: errorFromHttp(response, payload) };
    }
    const envelope = normalizeEnvelope<AuthTokens>(payload, traceId);
    if (
      !envelope ||
      !isRecord(envelope.data) ||
      typeof envelope.data.access_token !== 'string' ||
      !envelope.data.access_token
    ) {
      return {
        status: 'error',
        error: new ApiError({
          code: 'INVALID_RESPONSE',
          userMessage: '服务响应格式异常，请稍后重试',
          source: 'invalid-response',
          retryable: false,
        }),
      };
    }
    setAccessToken(envelope.data.access_token);
    return { status: 'ok', accessToken: envelope.data.access_token };
  } catch (error) {
    return { status: 'error', error: asRefreshError(error) };
  }
}

/** Single-flight Cookie refresh for concurrent 401/bootstrap calls. */
export async function refreshSession(fetchImpl?: typeof fetch): Promise<RefreshOutcome> {
  if (refreshPromise) return refreshPromise;
  refreshPromise = performRefresh(fetchImpl).finally(() => {
    refreshPromise = null;
  });
  return refreshPromise;
}

export async function refreshAccessToken(fetchImpl?: typeof fetch): Promise<string | null> {
  const outcome = await refreshSession(fetchImpl);
  return outcome.status === 'ok' ? outcome.accessToken : null;
}

async function requestInternal<T>(
  path: string,
  options: RequestOptions,
  retriedAuth: boolean,
  fixed?: { traceId: string; idempotencyKey?: string },
): Promise<SuccessEnvelope<T>> {
  const method = (options.method ?? 'GET') as HttpMethod;
  const isWrite = WRITE_METHODS.has(method);
  const traceId = fixed?.traceId ?? options.traceId ?? newTraceId();
  const idempotencyKey = isWrite && !path.startsWith('/api/auth/')
    ? (fixed?.idempotencyKey ?? options.idempotencyKey ?? newIdempotencyKey())
    : undefined;

  const headers = buildHeaders(path, method, options, traceId, idempotencyKey);
  const timeoutMs = options.timeoutMs ?? DEFAULT_TIMEOUT_MS;
  const controller = new AbortController();
  let timedOut = false;
  const timer = timeoutMs > 0
    ? setTimeout(() => {
        timedOut = true;
        controller.abort();
      }, timeoutMs)
    : undefined;

  const externalAbort = () => controller.abort();
  if (options.signal) {
    if (options.signal.aborted) controller.abort();
    else options.signal.addEventListener('abort', externalAbort, { once: true });
  }

  let response: Response;
  try {
    const fetchFn = options.fetchImpl ?? globalThis.fetch;
    if (!fetchFn) throw new TypeError('fetch unavailable');
    const body = options.body === undefined
      ? undefined
      : options.body instanceof FormData
        ? options.body
        : JSON.stringify(options.body);
    response = await fetchFn(resolveRequestUrl(path), {
      method,
      headers,
      body,
      signal: controller.signal,
      credentials: 'include',
    });
  } catch {
    if (timedOut) {
      throw new ApiError({
        code: 'REQUEST_TIMEOUT',
        userMessage: '请求超时，请检查网络后重试',
        source: 'timeout',
        retryable: true,
      });
    }
    if (options.signal?.aborted) {
      throw new ApiError({
        code: 'REQUEST_ABORTED',
        userMessage: '请求已取消',
        source: 'client',
        retryable: false,
      });
    }
    throw new ApiError({
      code: 'NETWORK_ERROR',
      userMessage: '网络异常，请检查连接后重试',
      source: 'network',
      retryable: true,
    });
  } finally {
    if (timer !== undefined) clearTimeout(timer);
    options.signal?.removeEventListener('abort', externalAbort);
  }

  let payload: unknown;
  try {
    payload = await parseResponseBody(response);
  } catch (error) {
    if (error instanceof ApiError) throw error;
    throw new ApiError({
      code: 'INVALID_RESPONSE',
      userMessage: '服务响应格式异常，请稍后重试',
      httpStatus: response.status,
      source: 'invalid-response',
      retryable: false,
    });
  }

  const envelope = response.ok ? normalizeEnvelope<T>(payload, traceId) : null;
  if (envelope) return envelope;

  const error = errorFromHttp(response, payload);
  const withAuth = options.auth ?? !PUBLIC_AUTH_PATHS.has(path);
  if (error.httpStatus === 401 && withAuth && !NO_REFRESH_RETRY_PATHS.has(path) && !retriedAuth) {
    const outcome = await refreshSession(options.fetchImpl);
    if (outcome.status === 'ok') {
      return requestInternal<T>(
        path,
        { ...options, headers: options.headers },
        true,
        { traceId, idempotencyKey },
      );
    }
    if (outcome.status === 'unauthorized') {
      emitSessionExpired();
      throw error;
    }
    throw outcome.error;
  }
  if (error.httpStatus === 401 && withAuth && !NO_REFRESH_RETRY_PATHS.has(path) && retriedAuth) {
    emitSessionExpired();
  }
  throw error;
}

export function apiRequest<T>(path: string, options: RequestOptions = {}): Promise<SuccessEnvelope<T>> {
  return requestInternal<T>(path, options, false);
}

export async function apiData<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const envelope = await apiRequest<T>(path, options);
  return envelope.data;
}
