import { canWriteStoreBusiness } from '@/auth/access';
import type {
  InventoryAlertStatus,
  InventoryAlertType,
  InventoryPolicy,
  PurchaseOrder,
  PurchaseOrderStatus,
} from '@/api/types';
import type { StoreRole } from '@/types';

export const INVENTORY_ALERT_TYPE_LABELS: Record<InventoryAlertType, string> = {
  OUT_OF_STOCK: '缺货',
  LOW_STOCK: '低库存',
  STOCKOUT_SOON: '即将缺货',
  SLOW_MOVING: '滞销',
  INVENTORY_INCONSISTENT: '库存不一致',
};

export const INVENTORY_ALERT_TYPE_COLORS: Record<InventoryAlertType, string> = {
  OUT_OF_STOCK: 'red',
  LOW_STOCK: 'orange',
  STOCKOUT_SOON: 'gold',
  SLOW_MOVING: 'blue',
  INVENTORY_INCONSISTENT: 'red',
};

export const INVENTORY_ALERT_TYPES = Object.keys(
  INVENTORY_ALERT_TYPE_LABELS,
) as InventoryAlertType[];

export const INVENTORY_ALERT_STATUS_LABELS: Record<InventoryAlertStatus, string> = {
  OPEN: '待处理',
  ACKNOWLEDGED: '已确认',
  CLOSED: '已关闭',
};

export const INVENTORY_ALERT_STATUS_COLORS: Record<InventoryAlertStatus, string> = {
  OPEN: 'red',
  ACKNOWLEDGED: 'orange',
  CLOSED: 'default',
};

export const INVENTORY_ALERT_STATUSES = Object.keys(
  INVENTORY_ALERT_STATUS_LABELS,
) as InventoryAlertStatus[];

export const PURCHASE_ORDER_STATUS_LABELS: Record<PurchaseOrderStatus, string> = {
  ORDERED: '已下单',
  PARTIALLY_RECEIVED: '部分到货',
  RECEIVED: '已收货',
  CANCELLED: '已取消',
};

export const PURCHASE_ORDER_STATUS_COLORS: Record<PurchaseOrderStatus, string> = {
  ORDERED: 'blue',
  PARTIALLY_RECEIVED: 'gold',
  RECEIVED: 'green',
  CANCELLED: 'default',
};

export const PURCHASE_ORDER_STATUSES = Object.keys(
  PURCHASE_ORDER_STATUS_LABELS,
) as PurchaseOrderStatus[];

export const ALERT_CLOSE_REASON_MAX_LENGTH = 255;
export const PURCHASE_RECEIPT_NOTE_MAX_LENGTH = 512;

export const DEFAULT_INVENTORY_POLICY: Pick<
  InventoryPolicy,
  | 'safety_stock'
  | 'lead_time_days'
  | 'safety_cover_days'
  | 'near_stockout_days'
  | 'slow_moving_days'
  | 'slow_moving_min_available'
> = {
  safety_stock: 10,
  lead_time_days: 7,
  safety_cover_days: 3,
  near_stockout_days: 3,
  slow_moving_days: 30,
  slow_moving_min_available: 20,
};

export function inventoryAlertTypeLabel(type: string): string {
  return INVENTORY_ALERT_TYPE_LABELS[type as InventoryAlertType] ?? type;
}

export function inventoryAlertTypeColor(type: string): string {
  return INVENTORY_ALERT_TYPE_COLORS[type as InventoryAlertType] ?? 'default';
}

export function inventoryAlertStatusLabel(status: string): string {
  return INVENTORY_ALERT_STATUS_LABELS[status as InventoryAlertStatus] ?? status;
}

export function inventoryAlertStatusColor(status: string): string {
  return INVENTORY_ALERT_STATUS_COLORS[status as InventoryAlertStatus] ?? 'default';
}

export function purchaseOrderStatusLabel(status: string): string {
  return PURCHASE_ORDER_STATUS_LABELS[status as PurchaseOrderStatus] ?? status;
}

export function purchaseOrderStatusColor(status: string): string {
  return PURCHASE_ORDER_STATUS_COLORS[status as PurchaseOrderStatus] ?? 'default';
}

export function canManageInventory(
  storeRole: StoreRole | null,
  platformRole?: string | null,
): boolean {
  return canWriteStoreBusiness(storeRole, platformRole, ['OPS']);
}

/** D25 alert transition guard: OPEN -> ACKNOWLEDGED. */
export function canAckAlert(status: InventoryAlertStatus | string): boolean {
  return status === 'OPEN';
}

/** D25 alert transition guard: OPEN/ACKNOWLEDGED -> CLOSED. */
export function canCloseAlert(status: InventoryAlertStatus | string): boolean {
  return status === 'OPEN' || status === 'ACKNOWLEDGED';
}

export function remainingReceiptQuantity(order: Pick<PurchaseOrder, 'quantity' | 'received_quantity'>): number {
  const remaining = (order.quantity ?? 0) - (order.received_quantity ?? 0);
  return Number.isFinite(remaining) ? Math.max(0, remaining) : 0;
}

export function canReceivePurchaseOrder(
  order: Pick<PurchaseOrder, 'status' | 'quantity' | 'received_quantity'>,
): boolean {
  return (
    (order.status === 'ORDERED' || order.status === 'PARTIALLY_RECEIVED') &&
    remainingReceiptQuantity(order) > 0
  );
}

export function formatAlertEvidence(evidence: Record<string, unknown>): string {
  try {
    return JSON.stringify(evidence, null, 2);
  } catch {
    return String(evidence);
  }
}

export function parseNonNegativeInt(raw: string): number | null {
  const trimmed = raw.trim();
  if (!/^\d+$/.test(trimmed)) return null;
  const parsed = Number(trimmed);
  return Number.isSafeInteger(parsed) && parsed >= 0 ? parsed : null;
}

export function parseSignedInt(raw: string): number | null {
  const trimmed = raw.trim();
  if (!/^-?\d+$/.test(trimmed)) return null;
  const parsed = Number(trimmed);
  return Number.isSafeInteger(parsed) ? parsed : null;
}

export function parsePositiveInt(raw: string): number | null {
  const parsed = parseNonNegativeInt(raw);
  return parsed !== null && parsed >= 1 ? parsed : null;
}

export const DEFAULT_OPS_INVENTORY_PAGE = 1;
export const DEFAULT_OPS_INVENTORY_PAGE_SIZE = 20;
export const DEFAULT_OPS_INVENTORY_SORT: 'created_at' | '-created_at' = '-created_at';

export const OPS_INVENTORY_SORT_OPTIONS = [
  { value: '-created_at', label: '最新创建' },
  { value: 'created_at', label: '最早创建' },
] as const;

function parsePositiveIntParam(value: string | null, fallback: number, max?: number): number {
  if (!value || !/^\d+$/.test(value)) return fallback;
  const parsed = Number(value);
  if (!Number.isSafeInteger(parsed) || parsed < 1) return fallback;
  if (max !== undefined && parsed > max) return max;
  return parsed;
}

function parseSort(value: string | null): 'created_at' | '-created_at' {
  return value === 'created_at' || value === '-created_at' ? value : DEFAULT_OPS_INVENTORY_SORT;
}

export interface OpsInventoryUrlState {
  alertType: InventoryAlertType | '';
  skuId: string;
  page: number;
  pageSize: number;
  sort: 'created_at' | '-created_at';
}

export function parseOpsInventoryParams(searchParams: URLSearchParams): OpsInventoryUrlState {
  const status = searchParams.get('status') ?? '';
  return {
    alertType: (INVENTORY_ALERT_TYPES as string[]).includes(status)
      ? (status as InventoryAlertType)
      : '',
    skuId: (searchParams.get('sku_id') ?? '').trim(),
    page: parsePositiveIntParam(searchParams.get('page'), DEFAULT_OPS_INVENTORY_PAGE),
    pageSize: parsePositiveIntParam(
      searchParams.get('page_size'),
      DEFAULT_OPS_INVENTORY_PAGE_SIZE,
      100,
    ),
    sort: parseSort(searchParams.get('sort')),
  };
}

export function buildOpsInventoryParams(state: OpsInventoryUrlState): URLSearchParams {
  const params = new URLSearchParams();
  if (state.alertType) params.set('status', state.alertType);
  if (state.skuId) params.set('sku_id', state.skuId);
  if (state.page > DEFAULT_OPS_INVENTORY_PAGE) params.set('page', String(state.page));
  if (state.pageSize !== DEFAULT_OPS_INVENTORY_PAGE_SIZE) {
    params.set('page_size', String(state.pageSize));
  }
  if (state.sort !== DEFAULT_OPS_INVENTORY_SORT) params.set('sort', state.sort);
  return params;
}

export interface OpsInventoryAlertsUrlState {
  status: InventoryAlertStatus | '';
  alertType: InventoryAlertType | '';
  skuId: string;
  page: number;
  pageSize: number;
  sort: 'created_at' | '-created_at';
}

export function parseOpsInventoryAlertsParams(
  searchParams: URLSearchParams,
): OpsInventoryAlertsUrlState {
  const status = searchParams.get('status') ?? '';
  const alertType = searchParams.get('alert_type') ?? '';
  return {
    status: (INVENTORY_ALERT_STATUSES as string[]).includes(status)
      ? (status as InventoryAlertStatus)
      : '',
    alertType: (INVENTORY_ALERT_TYPES as string[]).includes(alertType)
      ? (alertType as InventoryAlertType)
      : '',
    skuId: (searchParams.get('sku_id') ?? '').trim(),
    page: parsePositiveIntParam(searchParams.get('page'), DEFAULT_OPS_INVENTORY_PAGE),
    pageSize: parsePositiveIntParam(
      searchParams.get('page_size'),
      DEFAULT_OPS_INVENTORY_PAGE_SIZE,
      100,
    ),
    sort: parseSort(searchParams.get('sort')),
  };
}

export function buildOpsInventoryAlertsParams(
  state: OpsInventoryAlertsUrlState,
): URLSearchParams {
  const params = new URLSearchParams();
  if (state.status) params.set('status', state.status);
  if (state.alertType) params.set('alert_type', state.alertType);
  if (state.skuId) params.set('sku_id', state.skuId);
  if (state.page > DEFAULT_OPS_INVENTORY_PAGE) params.set('page', String(state.page));
  if (state.pageSize !== DEFAULT_OPS_INVENTORY_PAGE_SIZE) {
    params.set('page_size', String(state.pageSize));
  }
  if (state.sort !== DEFAULT_OPS_INVENTORY_SORT) params.set('sort', state.sort);
  return params;
}

export interface OpsPurchaseOrdersUrlState {
  status: PurchaseOrderStatus | '';
  skuId: string;
  page: number;
  pageSize: number;
  sort: 'created_at' | '-created_at';
}

export function parseOpsPurchaseOrdersParams(
  searchParams: URLSearchParams,
): OpsPurchaseOrdersUrlState {
  const status = searchParams.get('status') ?? '';
  return {
    status: (PURCHASE_ORDER_STATUSES as string[]).includes(status)
      ? (status as PurchaseOrderStatus)
      : '',
    skuId: (searchParams.get('sku_id') ?? '').trim(),
    page: parsePositiveIntParam(searchParams.get('page'), DEFAULT_OPS_INVENTORY_PAGE),
    pageSize: parsePositiveIntParam(
      searchParams.get('page_size'),
      DEFAULT_OPS_INVENTORY_PAGE_SIZE,
      100,
    ),
    sort: parseSort(searchParams.get('sort')),
  };
}

export function buildOpsPurchaseOrdersParams(
  state: OpsPurchaseOrdersUrlState,
): URLSearchParams {
  const params = new URLSearchParams();
  if (state.status) params.set('status', state.status);
  if (state.skuId) params.set('sku_id', state.skuId);
  if (state.page > DEFAULT_OPS_INVENTORY_PAGE) params.set('page', String(state.page));
  if (state.pageSize !== DEFAULT_OPS_INVENTORY_PAGE_SIZE) {
    params.set('page_size', String(state.pageSize));
  }
  if (state.sort !== DEFAULT_OPS_INVENTORY_SORT) params.set('sort', state.sort);
  return params;
}
