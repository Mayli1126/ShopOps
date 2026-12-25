import { apiData } from './client';
import type {
  InspectionRequest,
  PageData,
  Refund,
  RefundReasonCode,
  RefundType,
  ReturnOrder,
} from './types';

export interface RefundRequestOptions {
  signal?: AbortSignal;
}

export interface RefundCreateInput {
  refund_type: Extract<RefundType, 'REFUND_ONLY' | 'RETURN_REFUND'>;
  items: Array<{ order_item_id: string }>;
  reason_code: RefundReasonCode;
  reason_text?: string;
}

export interface OpsRefundListQuery {
  from?: string;
  to?: string;
  status?: Refund['status'];
  refund_type?: RefundType;
  page?: number;
  page_size?: number;
  sort?: 'created_at' | '-created_at';
}

function positiveInt(value: number | undefined): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 1;
}

export function buildOpsRefundsQuery(query: OpsRefundListQuery = {}): string {
  const params = new URLSearchParams();
  if (query.from?.trim()) params.set('from', query.from.trim());
  if (query.to?.trim()) params.set('to', query.to.trim());
  if (query.status) params.set('status', query.status);
  if (query.refund_type) params.set('refund_type', query.refund_type);
  if (positiveInt(query.page)) params.set('page', String(query.page));
  if (positiveInt(query.page_size)) params.set('page_size', String(query.page_size));
  if (query.sort === 'created_at' || query.sort === '-created_at') params.set('sort', query.sort);
  const suffix = params.toString();
  return suffix ? `/api/ops/refunds?${suffix}` : '/api/ops/refunds';
}

const NO_STORE_SCOPE = { storeScoped: false } as const;
const STORE_SCOPED = { storeScoped: true } as const;

export const refundsApi = {
  createRefundRequest(
    orderId: string,
    body: RefundCreateInput,
    idempotencyKey: string,
    options: RefundRequestOptions = {},
  ): Promise<Refund> {
    return apiData<Refund>(`/api/mall/orders/${encodeURIComponent(orderId)}/refund-requests`, {
      ...NO_STORE_SCOPE,
      method: 'POST',
      body,
      idempotencyKey,
      signal: options.signal,
    });
  },

  getRefund(refundId: string, options: RefundRequestOptions = {}): Promise<Refund> {
    return apiData<Refund>(`/api/mall/refunds/${encodeURIComponent(refundId)}`, {
      ...NO_STORE_SCOPE,
      signal: options.signal,
    });
  },

  cancelRefund(
    refundId: string,
    idempotencyKey: string,
    options: RefundRequestOptions = {},
  ): Promise<Refund> {
    return apiData<Refund>(`/api/mall/refunds/${encodeURIComponent(refundId)}/cancel`, {
      ...NO_STORE_SCOPE,
      method: 'POST',
      idempotencyKey,
      signal: options.signal,
    });
  },

  submitReturnShipment(
    refundId: string,
    body: { tracking_no: string },
    idempotencyKey: string,
    options: RefundRequestOptions = {},
  ): Promise<ReturnOrder> {
    return apiData<ReturnOrder>(
      `/api/mall/refunds/${encodeURIComponent(refundId)}/return-shipment`,
      {
        ...NO_STORE_SCOPE,
        method: 'POST',
        body,
        idempotencyKey,
        signal: options.signal,
      },
    );
  },

  listOpsRefunds(
    query: OpsRefundListQuery = {},
    options: RefundRequestOptions = {},
  ): Promise<PageData<Refund>> {
    return apiData<PageData<Refund>>(buildOpsRefundsQuery(query), {
      ...STORE_SCOPED,
      signal: options.signal,
    });
  },

  getOpsRefund(id: string, options: RefundRequestOptions = {}): Promise<Refund> {
    return apiData<Refund>(`/api/ops/refunds/${encodeURIComponent(id)}`, {
      ...STORE_SCOPED,
      signal: options.signal,
    });
  },

  receiveOpsReturn(
    id: string,
    idempotencyKey: string,
    options: RefundRequestOptions = {},
  ): Promise<ReturnOrder> {
    return apiData<ReturnOrder>(`/api/ops/refunds/${encodeURIComponent(id)}/return-received`, {
      ...STORE_SCOPED,
      method: 'POST',
      idempotencyKey,
      signal: options.signal,
    });
  },

  inspectOpsReturn(
    id: string,
    body: InspectionRequest,
    idempotencyKey: string,
    options: RefundRequestOptions = {},
  ): Promise<Refund> {
    return apiData<Refund>(`/api/ops/refunds/${encodeURIComponent(id)}/inspection`, {
      ...STORE_SCOPED,
      method: 'POST',
      body,
      idempotencyKey,
      signal: options.signal,
    });
  },

  manualCloseOpsRefund(
    id: string,
    body: { reason: string },
    idempotencyKey: string,
    options: RefundRequestOptions = {},
  ): Promise<Refund> {
    return apiData<Refund>(`/api/ops/refunds/${encodeURIComponent(id)}/manual-close`, {
      ...STORE_SCOPED,
      method: 'POST',
      body,
      idempotencyKey,
      signal: options.signal,
    });
  },
};

