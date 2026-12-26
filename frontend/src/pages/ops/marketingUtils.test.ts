import { describe, expect, it } from 'vitest';
import type { Coupon, FlashSaleActivity, FlashSaleItem } from '@/api/types';
import {
  buildOpsCouponsParams,
  buildOpsFlashSalesParams,
  buildPagedMarketingParams,
  buildStoreMarketingParams,
  canEditCouponStatus,
  canEditFlashSaleStatus,
  canEndCouponStatus,
  canEndFlashSaleStatus,
  canGrabFlashSaleItem,
  canIncreaseCouponQuantityStatus,
  canIncreaseFlashSaleStockStatus,
  canManageMarketing,
  canPauseCouponStatus,
  canPauseFlashSaleStatus,
  canPublishCouponStatus,
  canPublishFlashSaleStatus,
  canResumeCouponStatus,
  canResumeFlashSaleStatus,
  couponBenefitText,
  couponRemainingQuantity,
  couponScopeLabel,
  couponStatusLabel,
  couponThresholdText,
  couponTypeLabel,
  flashSaleGrabBlockReason,
  flashSaleRecordStatusLabel,
  flashSaleStatusLabel,
  userCouponStatusColor,
  userCouponStatusLabel,
  parseOpsCouponsParams,
  parseOpsFlashSalesParams,
  parsePagedMarketingParams,
  parseStoreMarketingParams,
} from './marketingUtils';

const NOW = Date.parse('2026-06-01T00:00:00Z');

function activity(patch: Partial<FlashSaleActivity> = {}): FlashSaleActivity {
  return {
    id: 'activity-1',
    store_id: 'store-1',
    name: '秒杀',
    status: 'ACTIVE',
    start_at: '2026-05-01T00:00:00Z',
    end_at: '2026-07-01T00:00:00Z',
    ...patch,
  };
}

function item(patch: Partial<FlashSaleItem> = {}): FlashSaleItem {
  return {
    id: 'item-1',
    activity_id: 'activity-1',
    sku_id: 'sku-1',
    sale_price_cents: 999,
    activity_stock: 10,
    remaining_stock: 5,
    per_user_limit: 2,
    allow_coupon: false,
    ...patch,
  };
}

function coupon(patch: Partial<Coupon> = {}): Coupon {
  return {
    id: 'coupon-1',
    store_id: 'store-1',
    name: '券',
    coupon_type: 'AMOUNT_OFF',
    threshold_cents: 1000,
    discount_amount_cents: 200,
    total_quantity: 100,
    claimed_quantity: 30,
    per_user_limit: 1,
    status: 'ACTIVE',
    ...patch,
  };
}

describe('marketing utilities (D27)', () => {
  it('maps labels and permissions/state matrix', () => {
    expect(flashSaleStatusLabel('SCHEDULED')).toBe('已排期');
    expect(flashSaleStatusLabel('UNKNOWN')).toBe('UNKNOWN');
    expect(flashSaleRecordStatusLabel('ORDER_CREATED')).toBe('已生成订单');
    expect(couponStatusLabel('ACTIVE')).toBe('可领取');
    expect(couponTypeLabel('PERCENT_OFF')).toBe('折扣券');
    expect(couponScopeLabel('PRODUCT_LIST')).toBe('指定商品');
    expect(userCouponStatusLabel('LOCKED')).toBe('已锁定');
    expect(userCouponStatusColor('USED')).toBe('blue');

    expect(canManageMarketing('STORE_ADMIN')).toBe(true);
    expect(canManageMarketing('OPS')).toBe(true);
    expect(canManageMarketing('CS')).toBe(false);
    expect(canManageMarketing('APPROVER')).toBe(false);
    expect(canManageMarketing('STORE_ADMIN', 'PLATFORM_ADMIN')).toBe(false);

    expect(canEditFlashSaleStatus('DRAFT')).toBe(true);
    expect(canEditFlashSaleStatus('REJECTED')).toBe(true);
    expect(canEditFlashSaleStatus('ACTIVE')).toBe(false);
    expect(canPublishFlashSaleStatus('DRAFT')).toBe(true);
    expect(canPublishFlashSaleStatus('REJECTED')).toBe(false);
    expect(canPauseFlashSaleStatus('ACTIVE')).toBe(true);
    expect(canPauseFlashSaleStatus('PAUSED')).toBe(false);
    expect(canResumeFlashSaleStatus('PAUSED')).toBe(true);
    expect(canResumeFlashSaleStatus('SCHEDULED')).toBe(false);
    expect(canEndFlashSaleStatus('SCHEDULED')).toBe(true);
    expect(canEndFlashSaleStatus('ACTIVE')).toBe(true);
    expect(canEndFlashSaleStatus('PAUSED')).toBe(true);
    expect(canEndFlashSaleStatus('ENDED')).toBe(false);
    expect(canIncreaseFlashSaleStockStatus('SCHEDULED')).toBe(true);
    expect(canIncreaseFlashSaleStockStatus('ACTIVE')).toBe(false);

    expect(canEditCouponStatus('DRAFT')).toBe(true);
    expect(canEditCouponStatus('REJECTED')).toBe(true);
    expect(canEditCouponStatus('ACTIVE')).toBe(false);
    expect(canPublishCouponStatus('DRAFT')).toBe(true);
    expect(canPublishCouponStatus('REJECTED')).toBe(false);
    expect(canPauseCouponStatus('ACTIVE')).toBe(true);
    expect(canResumeCouponStatus('PAUSED')).toBe(true);
    expect(canEndCouponStatus('ACTIVE')).toBe(true);
    expect(canEndCouponStatus('PAUSED')).toBe(true);
    expect(canEndCouponStatus('ENDED')).toBe(false);
    expect(canIncreaseCouponQuantityStatus('ACTIVE')).toBe(true);
    expect(canIncreaseCouponQuantityStatus('PAUSED')).toBe(true);
    expect(canIncreaseCouponQuantityStatus('DRAFT')).toBe(false);
  });

  it('enforces flash-sale grab window/stock/limit visibility rules', () => {
    expect(canGrabFlashSaleItem(activity(), item(), NOW)).toBe(true);
    expect(canGrabFlashSaleItem(activity({ status: 'SCHEDULED' }), item(), NOW)).toBe(false);
    expect(canGrabFlashSaleItem(activity({ status: 'PAUSED' }), item(), NOW)).toBe(false);
    expect(canGrabFlashSaleItem(activity({ start_at: '2026-07-01T00:00:00Z', end_at: '2026-08-01T00:00:00Z' }), item(), NOW)).toBe(false);
    expect(canGrabFlashSaleItem(activity({ start_at: '2026-04-01T00:00:00Z', end_at: '2026-05-01T00:00:00Z' }), item(), NOW)).toBe(false);
    expect(canGrabFlashSaleItem(activity(), item({ remaining_stock: 0 }), NOW)).toBe(false);
    expect(canGrabFlashSaleItem(activity(), item({ sold_out_at: '2026-05-02T00:00:00Z' }), NOW)).toBe(false);

    expect(flashSaleGrabBlockReason(activity(), item(), NOW)).toBeNull();
    expect(flashSaleGrabBlockReason(activity(), item({ remaining_stock: 0 }), NOW)).toBe('已售罄');
    expect(flashSaleGrabBlockReason(activity({ status: 'SCHEDULED' }), item(), NOW)).toBe('活动尚未开始');
    expect(flashSaleGrabBlockReason(activity({ status: 'PAUSED' }), item(), NOW)).toBe('活动已暂停');
    expect(flashSaleGrabBlockReason(activity({ status: 'ENDED' }), item(), NOW)).toBe('活动已结束');
    expect(
      flashSaleGrabBlockReason(
        activity({ start_at: '2026-07-01T00:00:00Z', end_at: '2026-08-01T00:00:00Z' }),
        item(),
        NOW,
      ),
    ).toBe('活动尚未开始');
  });

  it('formats coupon benefit/threshold/remaining', () => {
    expect(couponThresholdText(0)).toBe('无门槛');
    expect(couponThresholdText(1000)).toBe('满 ¥10.00 可用');
    expect(couponThresholdText(null)).toBe('—');
    expect(couponBenefitText(coupon())).toBe('减 ¥2.00');
    expect(
      couponBenefitText(
        coupon({
          coupon_type: 'PERCENT_OFF',
          discount_rate_bps: 9000,
          max_discount_cents: 500,
        }),
      ),
    ).toBe('折扣率 9000 bps，最高减 ¥5.00');
    expect(couponRemainingQuantity(coupon())).toBe(70);
    expect(couponRemainingQuantity({ total_quantity: 10, claimed_quantity: 20 })).toBe(0);
  });

  it('parses/builds marketing URL states with defaults and whitelist', () => {
    const store = parseStoreMarketingParams(
      new URLSearchParams('store_id=store-1&page=2&page_size=50&sort=created_at'),
    );
    expect(store).toEqual({
      storeId: 'store-1',
      page: 2,
      pageSize: 50,
      sort: 'created_at',
    });
    expect(buildStoreMarketingParams(store).toString()).toBe(
      'store_id=store-1&page=2&page_size=50&sort=created_at',
    );
    expect(
      parseStoreMarketingParams(new URLSearchParams('page=0&page_size=999&sort=bad')),
    ).toEqual({ storeId: '', page: 1, pageSize: 100, sort: '-created_at' });

    const paged = parsePagedMarketingParams(new URLSearchParams('page=2&sort=created_at'));
    expect(paged).toEqual({ page: 2, pageSize: 20, sort: 'created_at' });
    expect(buildPagedMarketingParams(paged).toString()).toBe('page=2&sort=created_at');

    const flash = parseOpsFlashSalesParams(
      new URLSearchParams('status=ACTIVE&page=2&page_size=20&sort=created_at'),
    );
    expect(flash).toEqual({
      status: 'ACTIVE',
      page: 2,
      pageSize: 20,
      sort: 'created_at',
    });
    expect(buildOpsFlashSalesParams(flash).toString()).toBe(
      'status=ACTIVE&page=2&sort=created_at',
    );
    expect(parseOpsFlashSalesParams(new URLSearchParams('status=BAD')).status).toBe('');

    const coupons = parseOpsCouponsParams(
      new URLSearchParams('status=PAUSED&page=2&sort=created_at'),
    );
    expect(coupons).toEqual({ status: 'PAUSED', page: 2, pageSize: 20, sort: 'created_at' });
    expect(buildOpsCouponsParams(coupons).toString()).toBe('status=PAUSED&page=2&sort=created_at');
    expect(parseOpsCouponsParams(new URLSearchParams('status=BAD')).status).toBe('');
  });
});
