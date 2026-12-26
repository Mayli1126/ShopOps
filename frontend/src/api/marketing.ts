import { apiData } from './client';
import type {
  Coupon,
  CouponStatus,
  CouponType,
  CouponScopeType,
  FlashSaleActivity,
  FlashSaleItem,
  FlashSaleItemInput,
  FlashSaleRecord,
  FlashSaleStatus,
  PageData,
  UserCoupon,
} from './types';

export interface MarketingRequestOptions {
  signal?: AbortSignal;
}

export interface PagedQuery {
  page?: number;
  page_size?: number;
  sort?: 'created_at' | '-created_at';
}

export interface MallStoreMarketingQuery extends PagedQuery {
  store_id: string;
}

export interface OpsStatusMarketingQuery extends PagedQuery {
  status?: FlashSaleStatus | CouponStatus;
}

export interface FlashSaleItemView extends FlashSaleItem {
  sku_code?: string | null;
  product_title?: string | null;
  spec_json?: Record<string, unknown> | null;
}

export interface FlashSaleActivityDetail extends FlashSaleActivity {
  items?: FlashSaleItemView[];
  records?: FlashSaleRecord[];
  records_summary?: Record<string, unknown>;
  stats?: Record<string, unknown>;
}

export interface CouponDetail extends Coupon {
  stats?: Record<string, unknown>;
  used_quantity?: number;
  locked_quantity?: number;
  used_amount_cents?: number;
}

export interface FlashSaleCreateInput {
  name: string;
  start_at: string;
  end_at: string;
  items: FlashSaleItemInput[];
}

export interface FlashSaleUpdateInput {
  name?: string;
  start_at?: string;
  end_at?: string;
  items?: FlashSaleItemInput[];
  expected_version?: number;
}

export interface CouponCreateInput {
  name: string;
  coupon_type: CouponType;
  threshold_cents: number;
  discount_amount_cents?: number;
  discount_rate_bps?: number;
  max_discount_cents?: number | null;
  scope_type: CouponScopeType;
  scope_ids_json?: string[];
  total_quantity: number;
  per_user_limit: number;
  claim_start_at: string;
  claim_end_at: string;
  use_start_at: string;
  use_end_at: string;
}

export interface CouponUpdateInput {
  name?: string;
  threshold_cents?: number;
  discount_amount_cents?: number;
  discount_rate_bps?: number;
  total_quantity?: number;
  per_user_limit?: number;
  claim_start_at?: string;
  claim_end_at?: string;
  use_start_at?: string;
  use_end_at?: string;
  expected_version?: number;
}

function positiveInt(value: number | undefined): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 1;
}

function withQuery(path: string, params: URLSearchParams): string {
  const suffix = params.toString();
  return suffix ? `${path}?${suffix}` : path;
}

function addPaging(params: URLSearchParams, query: PagedQuery): void {
  if (positiveInt(query.page)) params.set('page', String(query.page));
  if (positiveInt(query.page_size)) params.set('page_size', String(query.page_size));
  if (query.sort === 'created_at' || query.sort === '-created_at') params.set('sort', query.sort);
}

function buildMallStoreQuery(path: string, query: MallStoreMarketingQuery): string {
  const params = new URLSearchParams();
  if (query.store_id?.trim()) params.set('store_id', query.store_id.trim());
  addPaging(params, query);
  return withQuery(path, params);
}

function buildOpsStatusQuery(path: string, query: OpsStatusMarketingQuery): string {
  const params = new URLSearchParams();
  if (query.status) params.set('status', query.status);
  addPaging(params, query);
  return withQuery(path, params);
}

export function buildMallFlashSalesQuery(query: MallStoreMarketingQuery): string {
  return buildMallStoreQuery('/api/mall/flash-sales', query);
}

export function buildMallCouponsQuery(query: MallStoreMarketingQuery): string {
  return buildMallStoreQuery('/api/mall/coupons', query);
}

export function buildMyCouponsQuery(query: PagedQuery = {}): string {
  const params = new URLSearchParams();
  addPaging(params, query);
  return withQuery('/api/mall/my-coupons', params);
}

export function buildOpsFlashSalesQuery(query: OpsStatusMarketingQuery = {}): string {
  return buildOpsStatusQuery('/api/ops/flash-sales', query);
}

export function buildOpsCouponsQuery(query: OpsStatusMarketingQuery = {}): string {
  return buildOpsStatusQuery('/api/ops/coupons', query);
}

const PUBLIC_NO_STORE = { auth: false, storeScoped: false } as const;
const CONSUMER_NO_STORE = { storeScoped: false } as const;
const STORE_SCOPED = { storeScoped: true } as const;

export const mallMarketingApi = {
  listFlashSales(
    query: MallStoreMarketingQuery,
    options: MarketingRequestOptions = {},
  ): Promise<PageData<FlashSaleActivityDetail>> {
    return apiData<PageData<FlashSaleActivityDetail>>(buildMallFlashSalesQuery(query), {
      ...PUBLIC_NO_STORE,
      signal: options.signal,
    });
  },

  getFlashSale(
    activityId: string,
    options: MarketingRequestOptions = {},
  ): Promise<FlashSaleActivityDetail> {
    return apiData<FlashSaleActivityDetail>(
      `/api/mall/flash-sales/${encodeURIComponent(activityId)}`,
      {
        ...CONSUMER_NO_STORE,
        signal: options.signal,
      },
    );
  },

  grabFlashSaleItem(
    activityId: string,
    itemId: string,
    body: { quantity: number },
    idempotencyKey: string,
    options: MarketingRequestOptions = {},
  ): Promise<FlashSaleRecord> {
    return apiData<FlashSaleRecord>(
      `/api/mall/flash-sales/${encodeURIComponent(activityId)}/items/${encodeURIComponent(itemId)}/grab`,
      {
        ...CONSUMER_NO_STORE,
        method: 'POST',
        body,
        idempotencyKey,
        signal: options.signal,
      },
    );
  },

  getFlashSaleRecord(
    recordId: string,
    options: MarketingRequestOptions = {},
  ): Promise<FlashSaleRecord> {
    return apiData<FlashSaleRecord>(
      `/api/mall/flash-sales/records/${encodeURIComponent(recordId)}`,
      {
        ...CONSUMER_NO_STORE,
        signal: options.signal,
      },
    );
  },

  listCoupons(
    query: MallStoreMarketingQuery,
    options: MarketingRequestOptions = {},
  ): Promise<PageData<CouponDetail>> {
    return apiData<PageData<CouponDetail>>(buildMallCouponsQuery(query), {
      ...PUBLIC_NO_STORE,
      signal: options.signal,
    });
  },

  claimCoupon(
    couponId: string,
    idempotencyKey: string,
    options: MarketingRequestOptions = {},
  ): Promise<UserCoupon> {
    return apiData<UserCoupon>(
      `/api/mall/coupons/${encodeURIComponent(couponId)}/claim`,
      {
        ...CONSUMER_NO_STORE,
        method: 'POST',
        idempotencyKey,
        signal: options.signal,
      },
    );
  },

  listMyCoupons(
    query: PagedQuery = {},
    options: MarketingRequestOptions = {},
  ): Promise<PageData<UserCoupon>> {
    return apiData<PageData<UserCoupon>>(buildMyCouponsQuery(query), {
      ...CONSUMER_NO_STORE,
      signal: options.signal,
    });
  },
};

export const opsMarketingApi = {
  listFlashSales(
    query: OpsStatusMarketingQuery = {},
    options: MarketingRequestOptions = {},
  ): Promise<PageData<FlashSaleActivityDetail>> {
    return apiData<PageData<FlashSaleActivityDetail>>(buildOpsFlashSalesQuery(query), {
      ...STORE_SCOPED,
      signal: options.signal,
    });
  },

  createFlashSale(
    body: FlashSaleCreateInput,
    idempotencyKey: string | undefined,
    options: MarketingRequestOptions = {},
  ): Promise<FlashSaleActivity> {
    return apiData<FlashSaleActivity>('/api/ops/flash-sales', {
      ...STORE_SCOPED,
      method: 'POST',
      body,
      idempotencyKey,
      signal: options.signal,
    });
  },

  getFlashSale(
    id: string,
    options: MarketingRequestOptions = {},
  ): Promise<FlashSaleActivityDetail> {
    return apiData<FlashSaleActivityDetail>(
      `/api/ops/flash-sales/${encodeURIComponent(id)}`,
      {
        ...STORE_SCOPED,
        signal: options.signal,
      },
    );
  },

  updateFlashSale(
    id: string,
    body: FlashSaleUpdateInput,
    idempotencyKey: string | undefined,
    options: MarketingRequestOptions = {},
  ): Promise<FlashSaleActivity> {
    return apiData<FlashSaleActivity>(
      `/api/ops/flash-sales/${encodeURIComponent(id)}`,
      {
        ...STORE_SCOPED,
        method: 'PUT',
        body,
        idempotencyKey,
        signal: options.signal,
      },
    );
  },

  pauseFlashSale(
    id: string,
    idempotencyKey: string | undefined,
    options: MarketingRequestOptions = {},
  ): Promise<FlashSaleActivity> {
    return apiData<FlashSaleActivity>(
      `/api/ops/flash-sales/${encodeURIComponent(id)}/pause`,
      {
        ...STORE_SCOPED,
        method: 'POST',
        idempotencyKey,
        signal: options.signal,
      },
    );
  },

  resumeFlashSale(
    id: string,
    idempotencyKey: string | undefined,
    options: MarketingRequestOptions = {},
  ): Promise<FlashSaleActivity> {
    return apiData<FlashSaleActivity>(
      `/api/ops/flash-sales/${encodeURIComponent(id)}/resume`,
      {
        ...STORE_SCOPED,
        method: 'POST',
        idempotencyKey,
        signal: options.signal,
      },
    );
  },

  endFlashSale(
    id: string,
    idempotencyKey: string | undefined,
    options: MarketingRequestOptions = {},
  ): Promise<FlashSaleActivity> {
    return apiData<FlashSaleActivity>(
      `/api/ops/flash-sales/${encodeURIComponent(id)}/end`,
      {
        ...STORE_SCOPED,
        method: 'POST',
        idempotencyKey,
        signal: options.signal,
      },
    );
  },

  listCoupons(
    query: OpsStatusMarketingQuery = {},
    options: MarketingRequestOptions = {},
  ): Promise<PageData<CouponDetail>> {
    return apiData<PageData<CouponDetail>>(buildOpsCouponsQuery(query), {
      ...STORE_SCOPED,
      signal: options.signal,
    });
  },

  createCoupon(
    body: CouponCreateInput,
    idempotencyKey: string | undefined,
    options: MarketingRequestOptions = {},
  ): Promise<Coupon> {
    return apiData<Coupon>('/api/ops/coupons', {
      ...STORE_SCOPED,
      method: 'POST',
      body,
      idempotencyKey,
      signal: options.signal,
    });
  },

  getCoupon(id: string, options: MarketingRequestOptions = {}): Promise<CouponDetail> {
    return apiData<CouponDetail>(`/api/ops/coupons/${encodeURIComponent(id)}`, {
      ...STORE_SCOPED,
      signal: options.signal,
    });
  },

  updateCoupon(
    id: string,
    body: CouponUpdateInput,
    idempotencyKey: string | undefined,
    options: MarketingRequestOptions = {},
  ): Promise<Coupon> {
    return apiData<Coupon>(`/api/ops/coupons/${encodeURIComponent(id)}`, {
      ...STORE_SCOPED,
      method: 'PUT',
      body,
      idempotencyKey,
      signal: options.signal,
    });
  },

  pauseCoupon(
    id: string,
    idempotencyKey: string | undefined,
    options: MarketingRequestOptions = {},
  ): Promise<Coupon> {
    return apiData<Coupon>(`/api/ops/coupons/${encodeURIComponent(id)}/pause`, {
      ...STORE_SCOPED,
      method: 'POST',
      idempotencyKey,
      signal: options.signal,
    });
  },

  resumeCoupon(
    id: string,
    idempotencyKey: string | undefined,
    options: MarketingRequestOptions = {},
  ): Promise<Coupon> {
    return apiData<Coupon>(`/api/ops/coupons/${encodeURIComponent(id)}/resume`, {
      ...STORE_SCOPED,
      method: 'POST',
      idempotencyKey,
      signal: options.signal,
    });
  },

  endCoupon(
    id: string,
    idempotencyKey: string | undefined,
    options: MarketingRequestOptions = {},
  ): Promise<Coupon> {
    return apiData<Coupon>(`/api/ops/coupons/${encodeURIComponent(id)}/end`, {
      ...STORE_SCOPED,
      method: 'POST',
      idempotencyKey,
      signal: options.signal,
    });
  },
};
