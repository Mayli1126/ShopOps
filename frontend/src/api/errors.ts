import {
  ERROR_CATALOG,
  ERROR_CODES,
  type ErrorCode,
} from './generated/errorCatalog';

export type ApiErrorSource =
  | 'http'
  | 'network'
  | 'timeout'
  | 'client'
  | 'invalid-response';

export interface ApiErrorInit {
  code: string;
  message?: string;
  userMessage?: string;
  httpStatus?: number;
  details?: Record<string, unknown>;
  traceId?: string;
  requestId?: string;
  retryAfterSeconds?: number;
  source?: ApiErrorSource;
  retryable?: boolean;
}

export function isKnownErrorCode(code: string): code is ErrorCode {
  return (ERROR_CODES as readonly string[]).includes(code);
}

export function getErrorDescription(code: string): string | undefined {
  return isKnownErrorCode(code) ? ERROR_CATALOG[code].description : undefined;
}

export function getErrorHttpStatus(code: string): number | undefined {
  return isKnownErrorCode(code) ? ERROR_CATALOG[code].httpStatus : undefined;
}

export class ApiError extends Error {
  readonly code: string;
  readonly httpStatus?: number;
  readonly userMessage: string;
  readonly details: Record<string, unknown>;
  readonly traceId?: string;
  readonly requestId?: string;
  readonly retryAfterSeconds?: number;
  readonly source: ApiErrorSource;
  readonly retryable: boolean;

  constructor(init: ApiErrorInit) {
    super(init.message ?? init.userMessage ?? init.code);
    this.name = 'ApiError';
    this.code = init.code;
    this.httpStatus = init.httpStatus;
    this.userMessage =
      init.userMessage ?? getErrorDescription(init.code) ?? init.message ?? '请求失败，请稍后重试';
    this.details = init.details ?? {};
    this.traceId = init.traceId;
    this.requestId = init.requestId;
    this.retryAfterSeconds = init.retryAfterSeconds;
    this.source = init.source ?? 'http';
    this.retryable =
      init.retryable ??
      (this.source === 'network' ||
        this.source === 'timeout' ||
        (init.httpStatus !== undefined && init.httpStatus >= 500));
  }
}

export function isApiError(error: unknown): error is ApiError {
  return error instanceof ApiError;
}

export function errorMessage(error: unknown): string {
  if (isApiError(error)) return error.userMessage;
  if (error instanceof Error && error.message) return error.message;
  return '操作失败，请稍后重试';
}

export function codeForHttpStatus(status: number): string {
  if (status === 400) return 'VALIDATION_ERROR';
  if (status === 401) return 'UNAUTHORIZED';
  if (status === 403) return 'FORBIDDEN';
  if (status === 404) return 'NOT_FOUND';
  if (status === 409) return 'STATE_CONFLICT';
  if (status === 422) return 'VALIDATION_ERROR';
  if (status === 429) return 'RATE_LIMITED';
  if (status === 501) return 'NOT_IMPLEMENTED';
  if (status === 503) return 'INTERNAL_ERROR';
  return 'INTERNAL_ERROR';
}

export function parseRetryAfter(value: string | null): number | undefined {
  if (!value) return undefined;
  const seconds = Number(value);
  if (Number.isFinite(seconds) && seconds >= 0) return Math.ceil(seconds);
  const timestamp = Date.parse(value);
  if (Number.isNaN(timestamp)) return undefined;
  return Math.max(0, Math.ceil((timestamp - Date.now()) / 1000));
}
