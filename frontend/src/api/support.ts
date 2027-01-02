import { apiData } from './client';
import type {
  PageData,
  SupportIntent,
  SupportMessage,
  SupportPriority,
  SupportTicket,
  SupportTicketStatus,
} from './types';

export interface SupportRequestOptions {
  signal?: AbortSignal;
}

export interface SupportListQuery {
  page?: number;
  page_size?: number;
  sort?: 'created_at' | '-created_at';
}

export interface OpsSupportListQuery extends SupportListQuery {
  status?: SupportTicketStatus;
  priority?: SupportPriority;
  intent?: SupportIntent;
}

export interface SupportTicketCreateInput {
  order_id?: string;
  intent?: SupportIntent;
  content: string;
}

export interface SupportMessageCreateInput {
  content: string;
  citations?: Record<string, unknown>[];
}

function positiveInt(value: number | undefined): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 1;
}

function withQuery(path: string, params: URLSearchParams): string {
  const suffix = params.toString();
  return suffix ? `${path}?${suffix}` : path;
}

function addPaging(params: URLSearchParams, query: SupportListQuery): void {
  if (positiveInt(query.page)) params.set('page', String(query.page));
  if (positiveInt(query.page_size)) params.set('page_size', String(query.page_size));
  if (query.sort === 'created_at' || query.sort === '-created_at') params.set('sort', query.sort);
}

export function buildSupportTicketsQuery(query: SupportListQuery = {}): string {
  const params = new URLSearchParams();
  addPaging(params, query);
  return withQuery('/api/mall/support/tickets', params);
}

export function buildOpsSupportTicketsQuery(query: OpsSupportListQuery = {}): string {
  const params = new URLSearchParams();
  if (query.status) params.set('status', query.status);
  if (query.priority) params.set('priority', query.priority);
  if (query.intent) params.set('intent', query.intent);
  addPaging(params, query);
  return withQuery('/api/ops/support/tickets', params);
}

const NO_STORE_SCOPE = { storeScoped: false } as const;
const STORE_SCOPED = { storeScoped: true } as const;

export const consumerSupportApi = {
  list(
    query: SupportListQuery = {},
    options: SupportRequestOptions = {},
  ): Promise<PageData<SupportTicket>> {
    return apiData<PageData<SupportTicket>>(buildSupportTicketsQuery(query), {
      ...NO_STORE_SCOPE,
      signal: options.signal,
    });
  },

  create(
    body: SupportTicketCreateInput,
    idempotencyKey: string | undefined,
    options: SupportRequestOptions & { storeId?: string } = {},
  ): Promise<SupportTicket> {
    return apiData<SupportTicket>('/api/mall/support/tickets', {
      ...NO_STORE_SCOPE,
      method: 'POST',
      body,
      idempotencyKey,
      headers: options.storeId ? { 'X-Store-Id': options.storeId } : undefined,
      signal: options.signal,
    });
  },

  get(id: string, options: SupportRequestOptions = {}): Promise<SupportTicket> {
    return apiData<SupportTicket>(`/api/mall/support/tickets/${encodeURIComponent(id)}`, {
      ...NO_STORE_SCOPE,
      signal: options.signal,
    });
  },

  addMessage(
    id: string,
    body: { content: string },
    idempotencyKey: string,
    options: SupportRequestOptions = {},
  ): Promise<SupportMessage> {
    return apiData<SupportMessage>(
      `/api/mall/support/tickets/${encodeURIComponent(id)}/messages`,
      {
        ...NO_STORE_SCOPE,
        method: 'POST',
        body,
        idempotencyKey,
        signal: options.signal,
      },
    );
  },
};

export const opsSupportApi = {
  list(
    query: OpsSupportListQuery = {},
    options: SupportRequestOptions = {},
  ): Promise<PageData<SupportTicket>> {
    return apiData<PageData<SupportTicket>>(buildOpsSupportTicketsQuery(query), {
      ...STORE_SCOPED,
      signal: options.signal,
    });
  },

  get(id: string, options: SupportRequestOptions = {}): Promise<SupportTicket> {
    return apiData<SupportTicket>(`/api/ops/support/tickets/${encodeURIComponent(id)}`, {
      ...STORE_SCOPED,
      signal: options.signal,
    });
  },

  sendMessage(
    id: string,
    body: SupportMessageCreateInput,
    idempotencyKey: string,
    options: SupportRequestOptions = {},
  ): Promise<SupportMessage> {
    return apiData<SupportMessage>(
      `/api/ops/support/tickets/${encodeURIComponent(id)}/messages`,
      {
        ...STORE_SCOPED,
        method: 'POST',
        body,
        idempotencyKey,
        signal: options.signal,
      },
    );
  },

  assign(
    id: string,
    body: { assignee_id: string },
    idempotencyKey: string | undefined,
    options: SupportRequestOptions = {},
  ): Promise<SupportTicket> {
    return apiData<SupportTicket>(
      `/api/ops/support/tickets/${encodeURIComponent(id)}/assign`,
      {
        ...STORE_SCOPED,
        method: 'POST',
        body,
        idempotencyKey,
        signal: options.signal,
      },
    );
  },

  transfer(
    id: string,
    body: { reason: string },
    idempotencyKey: string | undefined,
    options: SupportRequestOptions = {},
  ): Promise<SupportTicket> {
    return apiData<SupportTicket>(
      `/api/ops/support/tickets/${encodeURIComponent(id)}/transfer`,
      {
        ...STORE_SCOPED,
        method: 'POST',
        body,
        idempotencyKey,
        signal: options.signal,
      },
    );
  },

  resolve(
    id: string,
    body: { reason?: string },
    idempotencyKey: string | undefined,
    options: SupportRequestOptions = {},
  ): Promise<SupportTicket> {
    return apiData<SupportTicket>(
      `/api/ops/support/tickets/${encodeURIComponent(id)}/resolve`,
      {
        ...STORE_SCOPED,
        method: 'POST',
        body,
        idempotencyKey,
        signal: options.signal,
      },
    );
  },

  close(
    id: string,
    body: { reason: string },
    idempotencyKey: string | undefined,
    options: SupportRequestOptions = {},
  ): Promise<SupportTicket> {
    return apiData<SupportTicket>(
      `/api/ops/support/tickets/${encodeURIComponent(id)}/close`,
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
