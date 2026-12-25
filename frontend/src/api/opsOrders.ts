import { apiData } from './client';
import type {
  Logistics,
  MockLogisticsEventCode,
  MockLogisticsEventRequest,
  MockLogisticsEventResponse,
  Order,
  OrderStatus,
  PageData,
} from './types';

export interface OpsOrderListQuery {
  from?: string;
  to?: string;
  status?: OrderStatus;
  risk_level?: 'LOW' | 'MEDIUM' | 'HIGH';
  page?: number;
  page_size?: number;
  sort?: 'created_at' | '-created_at';
}

export interface OpsOrdersRequestOptions {
  signal?: AbortSignal;
}

function positiveInt(value: number | undefined): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 1;
}

export function buildOpsOrdersQuery(query: OpsOrderListQuery = {}): string {
  const params = new URLSearchParams();
  if (query.from?.trim()) params.set('from', query.from.trim());
  if (query.to?.trim()) params.set('to', query.to.trim());
  if (query.status) params.set('status', query.status);
  if (query.risk_level) params.set('risk_level', query.risk_level);
  if (positiveInt(query.page)) params.set('page', String(query.page));
  if (positiveInt(query.page_size)) params.set('page_size', String(query.page_size));
  if (query.sort === 'created_at' || query.sort === '-created_at') params.set('sort', query.sort);
  const suffix = params.toString();
  return suffix ? `/api/ops/orders?${suffix}` : '/api/ops/orders';
}

const STORE_SCOPED = { storeScoped: true } as const;

export const opsOrdersApi = {
  list(
    query: OpsOrderListQuery = {},
    options: OpsOrdersRequestOptions = {},
  ): Promise<PageData<Order>> {
    return apiData<PageData<Order>>(buildOpsOrdersQuery(query), {
      ...STORE_SCOPED,
      signal: options.signal,
    });
  },

  get(id: string, options: OpsOrdersRequestOptions = {}): Promise<Order> {
    return apiData<Order>(`/api/ops/orders/${encodeURIComponent(id)}`, {
      ...STORE_SCOPED,
      signal: options.signal,
    });
  },

  ship(
    id: string,
    body: { carrier?: string },
    idempotencyKey: string,
    options: OpsOrdersRequestOptions = {},
  ): Promise<Logistics> {
    return apiData<Logistics>(`/api/ops/orders/${encodeURIComponent(id)}/ship`, {
      ...STORE_SCOPED,
      method: 'POST',
      body,
      idempotencyKey,
      signal: options.signal,
    });
  },

  getLogistics(id: string, options: OpsOrdersRequestOptions = {}): Promise<Logistics> {
    return apiData<Logistics>(`/api/ops/orders/${encodeURIComponent(id)}/logistics`, {
      ...STORE_SCOPED,
      signal: options.signal,
    });
  },

  triggerMockLogisticsEvent(
    id: string,
    body: { event_code: MockLogisticsEventCode; description?: string },
    idempotencyKey: string,
    options: OpsOrdersRequestOptions = {},
  ): Promise<MockLogisticsEventResponse> {
    const payload: MockLogisticsEventRequest = {
      event_code: body.event_code,
      ...(body.description?.trim() ? { description: body.description.trim() } : {}),
    };
    return apiData<MockLogisticsEventResponse>(
      `/api/ops/orders/${encodeURIComponent(id)}/logistics/mock-event`,
      {
        ...STORE_SCOPED,
        method: 'POST',
        body: payload,
        idempotencyKey,
        signal: options.signal,
      },
    );
  },
};
