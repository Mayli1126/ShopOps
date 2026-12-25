import { apiData } from './client';
import type {
  ApprovalDecisionResponse,
  ApprovalEvent,
  ApprovalMode,
  ApprovalRequest,
  ApprovalStatus,
  ApprovalBizType,
  PageData,
} from './types';

export interface ApprovalListQuery {
  status?: ApprovalStatus;
  mode?: ApprovalMode;
  biz_type?: ApprovalBizType;
  page?: number;
  page_size?: number;
  sort?: 'created_at' | '-created_at';
}

export interface ApprovalEventQuery {
  page?: number;
  page_size?: number;
}

export interface ApprovalRequestOptions {
  signal?: AbortSignal;
}

function positiveInt(value: number | undefined): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 1;
}

export function buildApprovalListQuery(query: ApprovalListQuery = {}): string {
  const params = new URLSearchParams();
  if (query.status) params.set('status', query.status);
  if (query.mode) params.set('mode', query.mode);
  if (query.biz_type) params.set('biz_type', query.biz_type);
  if (positiveInt(query.page)) params.set('page', String(query.page));
  if (positiveInt(query.page_size)) params.set('page_size', String(query.page_size));
  if (query.sort === 'created_at' || query.sort === '-created_at') params.set('sort', query.sort);
  const suffix = params.toString();
  return suffix ? `/api/ops/approvals?${suffix}` : '/api/ops/approvals';
}

export function buildApprovalEventsQuery(id: string, query: ApprovalEventQuery = {}): string {
  const params = new URLSearchParams();
  if (positiveInt(query.page)) params.set('page', String(query.page));
  if (positiveInt(query.page_size)) params.set('page_size', String(query.page_size));
  const suffix = params.toString();
  const path = `/api/ops/approvals/${encodeURIComponent(id)}/events`;
  return suffix ? `${path}?${suffix}` : path;
}

const STORE_SCOPED = { storeScoped: true } as const;

export const approvalsApi = {
  listApprovals(
    query: ApprovalListQuery = {},
    options: ApprovalRequestOptions = {},
  ): Promise<PageData<ApprovalRequest>> {
    return apiData<PageData<ApprovalRequest>>(buildApprovalListQuery(query), {
      ...STORE_SCOPED,
      signal: options.signal,
    });
  },

  getApproval(id: string, options: ApprovalRequestOptions = {}): Promise<ApprovalRequest> {
    return apiData<ApprovalRequest>(`/api/ops/approvals/${encodeURIComponent(id)}`, {
      ...STORE_SCOPED,
      signal: options.signal,
    });
  },

  listApprovalEvents(
    id: string,
    query: ApprovalEventQuery = {},
    options: ApprovalRequestOptions = {},
  ): Promise<PageData<ApprovalEvent>> {
    return apiData<PageData<ApprovalEvent>>(buildApprovalEventsQuery(id, query), {
      ...STORE_SCOPED,
      signal: options.signal,
    });
  },

  approve(
    id: string,
    body: { comment?: string },
    idempotencyKey: string,
    options: ApprovalRequestOptions = {},
  ): Promise<ApprovalDecisionResponse> {
    return apiData<ApprovalDecisionResponse>(
      `/api/ops/approvals/${encodeURIComponent(id)}/approve`,
      {
        ...STORE_SCOPED,
        method: 'POST',
        body,
        idempotencyKey,
        signal: options.signal,
      },
    );
  },

  confirm(
    id: string,
    body: { comment?: string },
    idempotencyKey: string,
    options: ApprovalRequestOptions = {},
  ): Promise<ApprovalDecisionResponse> {
    return apiData<ApprovalDecisionResponse>(
      `/api/ops/approvals/${encodeURIComponent(id)}/confirm`,
      {
        ...STORE_SCOPED,
        method: 'POST',
        body,
        idempotencyKey,
        signal: options.signal,
      },
    );
  },

  reject(
    id: string,
    body: { reason: string },
    idempotencyKey: string,
    options: ApprovalRequestOptions = {},
  ): Promise<ApprovalDecisionResponse> {
    return apiData<ApprovalDecisionResponse>(
      `/api/ops/approvals/${encodeURIComponent(id)}/reject`,
      {
        ...STORE_SCOPED,
        method: 'POST',
        body,
        idempotencyKey,
        signal: options.signal,
      },
    );
  },

  requestRevision(
    id: string,
    body: { reason: string },
    idempotencyKey: string,
    options: ApprovalRequestOptions = {},
  ): Promise<ApprovalDecisionResponse> {
    return apiData<ApprovalDecisionResponse>(
      `/api/ops/approvals/${encodeURIComponent(id)}/request-revision`,
      {
        ...STORE_SCOPED,
        method: 'POST',
        body,
        idempotencyKey,
        signal: options.signal,
      },
    );
  },

  cancel(
    id: string,
    body: { reason?: string },
    idempotencyKey: string,
    options: ApprovalRequestOptions = {},
  ): Promise<ApprovalDecisionResponse> {
    return apiData<ApprovalDecisionResponse>(
      `/api/ops/approvals/${encodeURIComponent(id)}/cancel`,
      {
        ...STORE_SCOPED,
        method: 'POST',
        body,
        idempotencyKey,
        signal: options.signal,
      },
    );
  },
};
