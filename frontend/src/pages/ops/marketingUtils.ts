import { canWriteStoreBusiness } from '@/auth/access';
import type {
  Coupon,
  CouponScopeType,
  CouponStatus,
  CouponType,
  FlashSaleActivity,
  FlashSaleRecordStatus,
  FlashSaleStatus,
  FlashSaleItem,
  UserCouponStatus,
} from '@/api/types';
import type { StoreRole } from '@/types';
import { formatPriceCents } from '@/pages/consumer/consumerUtils';

export const FLASH_SALE_STATUS_LABELS: Record<FlashSaleStatus, string> = {
  DRAFT: '草稿',
  PENDING_REVIEW: '待审批',
  APPROVED: '已批准',
  REJECTED: '已拒绝',
  SCHEDULED: '已排期',
  ACTIVE: '抢购中',
  PAUSED: '已暂停',
  ENDED: '已结束',
};

export const FLASH_SALE_STATUS_COLORS: Record<FlashSaleStatus, string> = {
  DRAFT: 'default',
  PENDING_REVIEW: 'orange',
  APPROVED: 'blue',
  REJECTED: 'red',
  SCHEDULED: 'cyan',
  ACTIVE: 'green',
  PAUSED: 'gold',
  ENDED: 'default',
};

export const FLASH_SALE_RECORD_STATUS_LABELS: Record<FlashSaleRecordStatus, string> = {
  PENDING_ORDER: '排队建单中',
  ORDER_CREATED: '已生成订单',
  PAID: '已支付',
  FAILED: '抢购失败',
  EXPIRED: '已过期',
  CANCELLED: '已取消',
};

export const FLASH_SALE_RECORD_STATUS_COLORS: Record<FlashSaleRecordStatus, string> = {
  PENDING_ORDER: 'orange',
  ORDER_CREATED: 'blue',
  PAID: 'green',
  FAILED: 'red',
  EXPIRED: 'default',
  CANCELLED: 'default',
};

export const COUPON_STATUS_LABELS: Record<CouponStatus, string> = {
  DRAFT: '草稿',
  PENDING_REVIEW: '待审批',
  APPROVED: '已批准',
  REJECTED: '已拒绝',
  ACTIVE: '可领取',
  PAUSED: '已暂停',
  ENDED: '已结束',
};

export const COUPON_STATUS_COLORS: Record<CouponStatus, string> = {
  DRAFT: 'default',
  PENDING_REVIEW: 'orange',
  APPROVED: 'blue',
  REJECTED: 'red',
  ACTIVE: 'green',
  PAUSED: 'gold',
  ENDED: 'default',
};

export const COUPON_TYPE_LABELS: Record<CouponType, string> = {
  AMOUNT_OFF: '满减券',
  PERCENT_OFF: '折扣券',
};

export const COUPON_SCOPE_LABELS: Record<CouponScopeType, string> = {
  ALL_STORE_PRODUCTS: '全店商品',
  PRODUCT_LIST: '指定商品',
};

export const USER_COUPON_STATUS_LABELS: Record<UserCouponStatus, string> = {
  UNUSED: '未使用',
  LOCKED: '已锁定',
  USED: '已使用',
  EXPIRED: '已过期',
};

export const USER_COUPON_STATUS_COLORS: Record<UserCouponStatus, string> = {
  UNUSED: 'green',
  LOCKED: 'orange',
  USED: 'blue',
  EXPIRED: 'default',
};

export const FLASH_SALE_STATUSES = Object.keys(FLASH_SALE_STATUS_LABELS) as FlashSaleStatus[];
export const CONSUMER_FLASH_SALE_STATUSES: FlashSaleStatus[] = [
  'SCHEDULED',
  'ACTIVE',
  'PAUSED',
];
export const COUPON_STATUSES = Object.keys(COUPON_STATUS_LABELS) as CouponStatus[];
export const COUPON_TYPES = Object.keys(COUPON_TYPE_LABELS) as CouponType[];
export const COUPON_SCOPE_TYPES = Object.keys(COUPON_SCOPE_LABELS) as CouponScopeType[];
export const USER_COUPON_STATUSES = Object.keys(
  USER_COUPON_STATUS_LABELS,
) as UserCouponStatus[];

export function flashSaleStatusLabel(status: string): string {
  return FLASH_SALE_STATUS_LABELS[status as FlashSaleStatus] ?? status;
}

export function flashSaleStatusColor(status: string): string {
  return FLASH_SALE_STATUS_COLORS[status as FlashSaleStatus] ?? 'default';
}

export function flashSaleRecordStatusLabel(status: string): string {
  return FLASH_SALE_RECORD_STATUS_LABELS[status as FlashSaleRecordStatus] ?? status;
}

export function flashSaleRecordStatusColor(status: string): string {
  return FLASH_SALE_RECORD_STATUS_COLORS[status as FlashSaleRecordStatus] ?? 'default';
}

export function couponStatusLabel(status: string): string {
  return COUPON_STATUS_LABELS[status as CouponStatus] ?? status;
}

export function couponStatusColor(status: string): string {
  return COUPON_STATUS_COLORS[status as CouponStatus] ?? 'default';
}

export function couponTypeLabel(type: string): string {
  return COUPON_TYPE_LABELS[type as CouponType] ?? type;
}

export function couponScopeLabel(scope?: string | null): string {
  if (!scope) return '未设置';
  return COUPON_SCOPE_LABELS[scope as CouponScopeType] ?? scope;
}

export function userCouponStatusLabel(status: string): string {
  return USER_COUPON_STATUS_LABELS[status as UserCouponStatus] ?? status;
}

export function userCouponStatusColor(status: string): string {
  return USER_COUPON_STATUS_COLORS[status as UserCouponStatus] ?? 'default';
}

/** D16/D27: STORE_ADMIN/OPS write marketing; CS/APPROVER read-only; platform admin denied. */
export function canManageMarketing(
  storeRole: StoreRole | null,
  platformRole?: string | null,
): boolean {
  return canWriteStoreBusiness(storeRole, platformRole, ['OPS']);
}

export function canEditFlashSaleStatus(status: string): boolean {
  return status === 'DRAFT' || status === 'REJECTED';
}

export function canPublishFlashSaleStatus(status: string): boolean {
  return status === 'DRAFT';
}

export function canPauseFlashSaleStatus(status: string): boolean {
  return status === 'ACTIVE';
}

export function canResumeFlashSaleStatus(status: string): boolean {
  return status === 'PAUSED';
}

export function canEndFlashSaleStatus(status: string): boolean {
  return status === 'SCHEDULED' || status === 'ACTIVE' || status === 'PAUSED';
}

export function canIncreaseFlashSaleStockStatus(status: string): boolean {
  return status === 'SCHEDULED';
}

export function canEditCouponStatus(status: string): boolean {
  return status === 'DRAFT' || status === 'REJECTED';
}

export function canPublishCouponStatus(status: string): boolean {
  return status === 'DRAFT';
}

export function canPauseCouponStatus(status: string): boolean {
  return status === 'ACTIVE';
}

export function canResumeCouponStatus(status: string): boolean {
  return status === 'PAUSED';
}

export function canEndCouponStatus(status: string): boolean {
  return status === 'ACTIVE' || status === 'PAUSED';
}

export function canIncreaseCouponQuantityStatus(status: string): boolean {
  return status === 'ACTIVE' || status === 'PAUSED';
}

function validWindow(activity: Pick<FlashSaleActivity, 'start_at' | 'end_at'>, now: number): boolean {
  const start = Date.parse(activity.start_at);
  const end = Date.parse(activity.end_at);
  if (Number.isNaN(start) || Number.isNaN(end)) return false;
  return now >= start && now < end;
}

export function isFlashSaleGrabWindow(
  activity: Pick<FlashSaleActivity, 'status' | 'start_at' | 'end_at'>,
  now = Date.now(),
): boolean {
  return activity.status === 'ACTIVE' && validWindow(activity, now);
}

export function canGrabFlashSaleItem(
  activity: Pick<FlashSaleActivity, 'status' | 'start_at' | 'end_at'>,
  item: Pick<FlashSaleItem, 'remaining_stock' | 'sold_out_at'>,
  now = Date.now(),
): boolean {
  return (
    isFlashSaleGrabWindow(activity, now) &&
    item.remaining_stock > 0 &&
    !item.sold_out_at
  );
}

export function flashSaleGrabBlockReason(
  activity: Pick<FlashSaleActivity, 'status' | 'start_at' | 'end_at'>,
  item: Pick<FlashSaleItem, 'remaining_stock' | 'sold_out_at'>,
  now = Date.now(),
): string | null {
  if (canGrabFlashSaleItem(activity, item, now)) return null;
  if (item.remaining_stock <= 0 || item.sold_out_at) return '已售罄';
  if (activity.status !== 'ACTIVE') {
    if (activity.status === 'SCHEDULED') return '活动尚未开始';
    if (activity.status === 'PAUSED') return '活动已暂停';
    if (activity.status === 'ENDED') return '活动已结束';
    return `当前状态不可抢购（${flashSaleStatusLabel(activity.status)}）`;
  }
  const start = Date.parse(activity.start_at);
  const end = Date.parse(activity.end_at);
  if (!Number.isNaN(start) && now < start) return '活动尚未开始';
  if (!Number.isNaN(end) && now >= end) return '活动已结束';
  return '当前不可抢购';
}

export function couponThresholdText(thresholdCents?: number | null): string {
  if (thresholdCents == null) return '—';
  if (thresholdCents <= 0) return '无门槛';
  return `满 ${formatPriceCents(thresholdCents)} 可用`;
}

export function couponBenefitText(
  coupon: Pick<
    Coupon,
    'coupon_type' | 'discount_amount_cents' | 'discount_rate_bps' | 'max_discount_cents'
  >,
): string {
  if (coupon.coupon_type === 'AMOUNT_OFF') {
    return coupon.discount_amount_cents == null
      ? '减（未配置）'
      : `减 ${formatPriceCents(coupon.discount_amount_cents)}`;
  }
  const rate = coupon.discount_rate_bps;
  const rateText = rate == null ? '折扣率（未配置）' : `折扣率 ${rate} bps`;
  const maxText =
    coupon.max_discount_cents == null
      ? ''
      : `，最高减 ${formatPriceCents(coupon.max_discount_cents)}`;
  return `${rateText}${maxText}`;
}

export function couponRemainingQuantity(
  coupon: Pick<Coupon, 'total_quantity' | 'claimed_quantity'>,
): number {
  const total = Number.isFinite(coupon.total_quantity) ? coupon.total_quantity : 0;
  const claimed = Number.isFinite(coupon.claimed_quantity) ? coupon.claimed_quantity : 0;
  return Math.max(0, total - claimed);
}

export const DEFAULT_MARKETING_PAGE = 1;
export const DEFAULT_MARKETING_PAGE_SIZE = 20;
export const DEFAULT_MARKETING_SORT: 'created_at' | '-created_at' = '-created_at';

export const MARKETING_SORT_OPTIONS = [
  { value: '-created_at', label: '最新创建' },
  { value: 'created_at', label: '最早创建' },
] as const;

function parsePositiveInt(value: string | null, fallback: number, max?: number): number {
  if (!value || !/^\d+$/.test(value)) return fallback;
  const parsed = Number(value);
  if (!Number.isSafeInteger(parsed) || parsed < 1) return fallback;
  if (max !== undefined && parsed > max) return max;
  return parsed;
}

function parseSort(value: string | null): 'created_at' | '-created_at' {
  return value === 'created_at' || value === '-created_at' ? value : DEFAULT_MARKETING_SORT;
}

export interface StoreMarketingUrlState {
  storeId: string;
  page: number;
  pageSize: number;
  sort: 'created_at' | '-created_at';
}

export function parseStoreMarketingParams(searchParams: URLSearchParams): StoreMarketingUrlState {
  return {
    storeId: (searchParams.get('store_id') ?? '').trim(),
    page: parsePositiveInt(searchParams.get('page'), DEFAULT_MARKETING_PAGE),
    pageSize: parsePositiveInt(
      searchParams.get('page_size'),
      DEFAULT_MARKETING_PAGE_SIZE,
      100,
    ),
    sort: parseSort(searchParams.get('sort')),
  };
}

export function buildStoreMarketingParams(state: StoreMarketingUrlState): URLSearchParams {
  const params = new URLSearchParams();
  if (state.storeId) params.set('store_id', state.storeId);
  if (state.page > DEFAULT_MARKETING_PAGE) params.set('page', String(state.page));
  if (state.pageSize !== DEFAULT_MARKETING_PAGE_SIZE) {
    params.set('page_size', String(state.pageSize));
  }
  if (state.sort !== DEFAULT_MARKETING_SORT) params.set('sort', state.sort);
  return params;
}

export interface PagedMarketingUrlState {
  page: number;
  pageSize: number;
  sort: 'created_at' | '-created_at';
}

export function parsePagedMarketingParams(searchParams: URLSearchParams): PagedMarketingUrlState {
  return {
    page: parsePositiveInt(searchParams.get('page'), DEFAULT_MARKETING_PAGE),
    pageSize: parsePositiveInt(
      searchParams.get('page_size'),
      DEFAULT_MARKETING_PAGE_SIZE,
      100,
    ),
    sort: parseSort(searchParams.get('sort')),
  };
}

export function buildPagedMarketingParams(state: PagedMarketingUrlState): URLSearchParams {
  const params = new URLSearchParams();
  if (state.page > DEFAULT_MARKETING_PAGE) params.set('page', String(state.page));
  if (state.pageSize !== DEFAULT_MARKETING_PAGE_SIZE) {
    params.set('page_size', String(state.pageSize));
  }
  if (state.sort !== DEFAULT_MARKETING_SORT) params.set('sort', state.sort);
  return params;
}

export interface OpsFlashSalesUrlState extends PagedMarketingUrlState {
  status: FlashSaleStatus | '';
}

export function parseOpsFlashSalesParams(searchParams: URLSearchParams): OpsFlashSalesUrlState {
  const status = searchParams.get('status') ?? '';
  return {
    ...parsePagedMarketingParams(searchParams),
    status: (FLASH_SALE_STATUSES as string[]).includes(status)
      ? (status as FlashSaleStatus)
      : '',
  };
}

export function buildOpsFlashSalesParams(state: OpsFlashSalesUrlState): URLSearchParams {
  const params = new URLSearchParams();
  if (state.status) params.set('status', state.status);
  if (state.page > DEFAULT_MARKETING_PAGE) params.set('page', String(state.page));
  if (state.pageSize !== DEFAULT_MARKETING_PAGE_SIZE) {
    params.set('page_size', String(state.pageSize));
  }
  if (state.sort !== DEFAULT_MARKETING_SORT) params.set('sort', state.sort);
  return params;
}

export interface OpsCouponsUrlState extends PagedMarketingUrlState {
  status: CouponStatus | '';
}

export function parseOpsCouponsParams(searchParams: URLSearchParams): OpsCouponsUrlState {
  const status = searchParams.get('status') ?? '';
  return {
    ...parsePagedMarketingParams(searchParams),
    status: (COUPON_STATUSES as string[]).includes(status)
      ? (status as CouponStatus)
      : '',
  };
}

export function buildOpsCouponsParams(state: OpsCouponsUrlState): URLSearchParams {
  const params = new URLSearchParams();
  if (state.status) params.set('status', state.status);
  if (state.page > DEFAULT_MARKETING_PAGE) params.set('page', String(state.page));
  if (state.pageSize !== DEFAULT_MARKETING_PAGE_SIZE) {
    params.set('page_size', String(state.pageSize));
  }
  if (state.sort !== DEFAULT_MARKETING_SORT) params.set('sort', state.sort);
  return params;
}
