import { apiData } from './client';
import type {
  AnomalyAction,
  AnomalyPriority,
  AnomalyTicket,
  AnomalyTicketStatus,
  AnomalyType,
  OperationAccepted,
  PageData,
  Severity,
} from './types';

export interface AnomalyRequestOptions {
  signal?: AbortSignal;
}

export type AnomalyDirectActionType =
  | 'EXPEDITE_WAREHOUSE'
  | 'CONTACT_CUSTOMER'
  | 'MARK_ORDER_RISK';

export interface AnomalyListQuery {
  from?: string;
  to?: string;
  status?: AnomalyTicketStatus;
  anomaly_type?: AnomalyType;
  risk_level?: Severity;
  priority?: AnomalyPriority;
  page?: number;
  page_size?: number;
  sort?: 'created_at' | '-created_at';
}

export interface AnomalyScanInput {
  scope?: 'ORDER' | 'PRODUCT' | 'STORE';
}

export interface AnomalyActionInput {
  action_type: AnomalyDirectActionType;
  params: Record<string, unknown>;
}

function positiveInt(value: number | undefined): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 1;
}

export function buildAnomalyListQuery(query: AnomalyListQuery = {}): string {
  const params = new URLSearchParams();
  if (query.from?.trim()) params.set('from', query.from.trim());
  if (query.to?.trim()) params.set('to', query.to.trim());
  if (query.status) params.set('status', query.status);
  if (query.anomaly_type) params.set('anomaly_type', query.anomaly_type);
  if (query.risk_level) params.set('risk_level', query.risk_level);
  if (query.priority) params.set('priority', query.priority);
  if (positiveInt(query.page)) params.set('page', String(query.page));
  if (positiveInt(query.page_size)) params.set('page_size', String(query.page_size));
  if (query.sort === 'created_at' || query.sort === '-created_at') params.set('sort', query.sort);
  const suffix = params.toString();
  return suffix ? `/api/ops/order-anomalies?${suffix}` : '/api/ops/order-anomalies';
}

const STORE_SCOPED = { storeScoped: true } as const;

export const opsAnomaliesApi = {
  list(
    query: AnomalyListQuery = {},
    options: AnomalyRequestOptions = {},
  ): Promise<PageData<AnomalyTicket>> {
    return apiData<PageData<AnomalyTicket>>(buildAnomalyListQuery(query), {
      ...STORE_SCOPED,
      signal: options.signal,
    });
  },

  get(id: string, options: AnomalyRequestOptions = {}): Promise<AnomalyTicket> {
    return apiData<AnomalyTicket>(`/api/ops/order-anomalies/${encodeURIComponent(id)}`, {
      ...STORE_SCOPED,
      signal: options.signal,
    });
  },

  scan(
    body: AnomalyScanInput,
    idempotencyKey: string | undefined,
    options: AnomalyRequestOptions = {},
  ): Promise<OperationAccepted> {
    return apiData<OperationAccepted>('/api/ops/order-anomalies/scan', {
      ...STORE_SCOPED,
      method: 'POST',
      body,
      idempotencyKey,
      signal: options.signal,
    });
  },

  ack(
    id: string,
    idempotencyKey: string | undefined,
    options: AnomalyRequestOptions = {},
  ): Promise<AnomalyTicket> {
    return apiData<AnomalyTicket>(
      `/api/ops/order-anomalies/${encodeURIComponent(id)}/ack`,
      {
        ...STORE_SCOPED,
        method: 'POST',
        idempotencyKey,
        signal: options.signal,
      },
    );
  },

  manualTakeover(
    id: string,
    body: { reason: string },
    idempotencyKey: string | undefined,
    options: AnomalyRequestOptions = {},
  ): Promise<AnomalyTicket> {
    return apiData<AnomalyTicket>(
      `/api/ops/order-anomalies/${encodeURIComponent(id)}/manual-takeover`,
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
    options: AnomalyRequestOptions = {},
  ): Promise<AnomalyTicket> {
    return apiData<AnomalyTicket>(
      `/api/ops/order-anomalies/${encodeURIComponent(id)}/close`,
      {
        ...STORE_SCOPED,
        method: 'POST',
        body,
        idempotencyKey,
        signal: options.signal,
      },
    );
  },

  savePlan(
    id: string,
    body: { plan_json: Record<string, unknown> },
    idempotencyKey: string | undefined,
    options: AnomalyRequestOptions = {},
  ): Promise<AnomalyTicket> {
    return apiData<AnomalyTicket>(
      `/api/ops/order-anomalies/${encodeURIComponent(id)}/plan`,
      {
        ...STORE_SCOPED,
        method: 'POST',
        body,
        idempotencyKey,
        signal: options.signal,
      },
    );
  },

  executeAction(
    id: string,
    body: AnomalyActionInput,
    idempotencyKey: string | undefined,
    options: AnomalyRequestOptions = {},
  ): Promise<AnomalyAction> {
    return apiData<AnomalyAction>(
      `/api/ops/order-anomalies/${encodeURIComponent(id)}/actions`,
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
