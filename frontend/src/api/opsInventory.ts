import { apiData } from './client';
import type {
  Inventory,
  InventoryAlert,
  InventoryAlertStatus,
  InventoryAlertType,
  InventoryPolicy,
  PageData,
  PurchaseOrder,
  PurchaseOrderStatus,
} from './types';

export interface OpsInventoryRequestOptions {
  signal?: AbortSignal;
}

export interface OpsInventoryListQuery {
  sku_id?: string;
  status?: InventoryAlertType;
  page?: number;
  page_size?: number;
  sort?: 'created_at' | '-created_at';
}

export interface OpsInventoryAlertsQuery {
  status?: InventoryAlertStatus;
  alert_type?: InventoryAlertType;
  sku_id?: string;
  page?: number;
  page_size?: number;
  sort?: 'created_at' | '-created_at';
}

export interface OpsInventoryPoliciesQuery {
  sku_id?: string;
  page?: number;
  page_size?: number;
}

export interface OpsPurchaseOrdersQuery {
  status?: PurchaseOrderStatus;
  sku_id?: string;
  page?: number;
  page_size?: number;
  sort?: 'created_at' | '-created_at';
}

export interface InventoryPolicyUpdateInput {
  safety_stock: number;
  lead_time_days: number;
  safety_cover_days: number;
  near_stockout_days: number;
  slow_moving_days: number;
  slow_moving_min_available: number;
  expected_version?: number;
}

export interface PurchaseOrderReceiptInput {
  quantity: number;
  note?: string;
}

export interface AlertCloseInput {
  reason: string;
}

function positiveInt(value: number | undefined): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 1;
}

function withQuery(path: string, params: URLSearchParams): string {
  const suffix = params.toString();
  return suffix ? `${path}?${suffix}` : path;
}

export function buildOpsInventoryQuery(query: OpsInventoryListQuery = {}): string {
  const params = new URLSearchParams();
  if (query.sku_id?.trim()) params.set('sku_id', query.sku_id.trim());
  if (query.status) params.set('status', query.status);
  if (positiveInt(query.page)) params.set('page', String(query.page));
  if (positiveInt(query.page_size)) params.set('page_size', String(query.page_size));
  if (query.sort === 'created_at' || query.sort === '-created_at') params.set('sort', query.sort);
  return withQuery('/api/ops/inventory', params);
}

export function buildOpsInventoryAlertsQuery(query: OpsInventoryAlertsQuery = {}): string {
  const params = new URLSearchParams();
  if (query.status) params.set('status', query.status);
  if (query.alert_type) params.set('alert_type', query.alert_type);
  if (query.sku_id?.trim()) params.set('sku_id', query.sku_id.trim());
  if (positiveInt(query.page)) params.set('page', String(query.page));
  if (positiveInt(query.page_size)) params.set('page_size', String(query.page_size));
  if (query.sort === 'created_at' || query.sort === '-created_at') params.set('sort', query.sort);
  return withQuery('/api/ops/inventory/alerts', params);
}

export function buildOpsInventoryPoliciesQuery(query: OpsInventoryPoliciesQuery = {}): string {
  const params = new URLSearchParams();
  if (query.sku_id?.trim()) params.set('sku_id', query.sku_id.trim());
  if (positiveInt(query.page)) params.set('page', String(query.page));
  if (positiveInt(query.page_size)) params.set('page_size', String(query.page_size));
  return withQuery('/api/ops/inventory/policies', params);
}

export function buildOpsPurchaseOrdersQuery(query: OpsPurchaseOrdersQuery = {}): string {
  const params = new URLSearchParams();
  if (query.status) params.set('status', query.status);
  if (query.sku_id?.trim()) params.set('sku_id', query.sku_id.trim());
  if (positiveInt(query.page)) params.set('page', String(query.page));
  if (positiveInt(query.page_size)) params.set('page_size', String(query.page_size));
  if (query.sort === 'created_at' || query.sort === '-created_at') params.set('sort', query.sort);
  return withQuery('/api/ops/purchase-orders', params);
}

const STORE_SCOPED = { storeScoped: true } as const;

export const opsInventoryApi = {
  listInventory(
    query: OpsInventoryListQuery = {},
    options: OpsInventoryRequestOptions = {},
  ): Promise<PageData<Inventory>> {
    return apiData<PageData<Inventory>>(buildOpsInventoryQuery(query), {
      ...STORE_SCOPED,
      signal: options.signal,
    });
  },

  getInventory(skuId: string, options: OpsInventoryRequestOptions = {}): Promise<Inventory> {
    return apiData<Inventory>(`/api/ops/inventory/${encodeURIComponent(skuId)}`, {
      ...STORE_SCOPED,
      signal: options.signal,
    });
  },

  listAlerts(
    query: OpsInventoryAlertsQuery = {},
    options: OpsInventoryRequestOptions = {},
  ): Promise<PageData<InventoryAlert>> {
    return apiData<PageData<InventoryAlert>>(buildOpsInventoryAlertsQuery(query), {
      ...STORE_SCOPED,
      signal: options.signal,
    });
  },

  ackAlert(
    id: string,
    idempotencyKey: string | undefined,
    options: OpsInventoryRequestOptions = {},
  ): Promise<InventoryAlert> {
    return apiData<InventoryAlert>(
      `/api/ops/inventory/alerts/${encodeURIComponent(id)}/ack`,
      {
        ...STORE_SCOPED,
        method: 'POST',
        idempotencyKey,
        signal: options.signal,
      },
    );
  },

  closeAlert(
    id: string,
    body: AlertCloseInput,
    idempotencyKey: string | undefined,
    options: OpsInventoryRequestOptions = {},
  ): Promise<InventoryAlert> {
    return apiData<InventoryAlert>(
      `/api/ops/inventory/alerts/${encodeURIComponent(id)}/close`,
      {
        ...STORE_SCOPED,
        method: 'POST',
        body,
        idempotencyKey,
        signal: options.signal,
      },
    );
  },

  listPolicies(
    query: OpsInventoryPoliciesQuery = {},
    options: OpsInventoryRequestOptions = {},
  ): Promise<PageData<InventoryPolicy>> {
    return apiData<PageData<InventoryPolicy>>(buildOpsInventoryPoliciesQuery(query), {
      ...STORE_SCOPED,
      signal: options.signal,
    });
  },

  updatePolicy(
    skuId: string,
    body: InventoryPolicyUpdateInput,
    idempotencyKey: string | undefined,
    options: OpsInventoryRequestOptions = {},
  ): Promise<InventoryPolicy> {
    return apiData<InventoryPolicy>(
      `/api/ops/inventory/policies/${encodeURIComponent(skuId)}`,
      {
        ...STORE_SCOPED,
        method: 'PUT',
        body,
        idempotencyKey,
        signal: options.signal,
      },
    );
  },

  listPurchaseOrders(
    query: OpsPurchaseOrdersQuery = {},
    options: OpsInventoryRequestOptions = {},
  ): Promise<PageData<PurchaseOrder>> {
    return apiData<PageData<PurchaseOrder>>(buildOpsPurchaseOrdersQuery(query), {
      ...STORE_SCOPED,
      signal: options.signal,
    });
  },

  receivePurchaseOrder(
    id: string,
    body: PurchaseOrderReceiptInput,
    idempotencyKey: string,
    options: OpsInventoryRequestOptions = {},
  ): Promise<PurchaseOrder> {
    return apiData<PurchaseOrder>(
      `/api/ops/purchase-orders/${encodeURIComponent(id)}/receipts`,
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
