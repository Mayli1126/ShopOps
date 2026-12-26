import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  buildMallCouponsQuery,
  buildMallFlashSalesQuery,
  buildMyCouponsQuery,
  buildOpsCouponsQuery,
  buildOpsFlashSalesQuery,
  mallMarketingApi,
  opsMarketingApi,
} from './marketing';
import { clearAccessToken, setAccessToken } from '@/auth/tokenMemory';
import { clearRequestStoreId, setRequestStoreId } from '@/auth/storeContext';

function ok<T>(data: T, status = 200): Response {
  return new Response(
    JSON.stringify({ code: 'OK', message: 'success', data, trace_id: 't', request_id: 'r' }),
    { status, headers: { 'Content-Type': 'application/json' } },
  );
}

const flashSale = {
  id: 'activity-1',
  store_id: 'store-1',
  name: '秒杀活动',
  status: 'ACTIVE',
  start_at: '2026-01-01T00:00:00Z',
  end_at: '2999-01-01T00:00:00Z',
  version: 2,
};
const record = {
  id: 'record-1',
  activity_id: 'activity-1',
  activity_item_id: 'item-1',
  quantity: 1,
  status: 'PENDING_ORDER',
};
const coupon = {
  id: 'coupon-1',
  store_id: 'store-1',
  name: '满减券',
  coupon_type: 'AMOUNT_OFF',
  status: 'ACTIVE',
  total_quantity: 100,
  claimed_quantity: 10,
  version: 2,
};
const userCoupon = { id: 'uc-1', coupon_id: 'coupon-1', status: 'UNUSED' };
const page = <T,>(item: T) => ({ items: [item], total: 1, page: 1, page_size: 20 });
const flashInput = {
  sku_id: 'sku-1',
  sale_price_cents: 999,
  activity_stock: 10,
  per_user_limit: 2,
  allow_coupon: true,
};

describe('marketing API (D27)', () => {
  let fetchMock: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    clearAccessToken();
    clearRequestStoreId();
    setAccessToken('token-1');
    setRequestStoreId('store-1');
    fetchMock = vi.fn();
    vi.stubGlobal('fetch', fetchMock);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    clearAccessToken();
    clearRequestStoreId();
  });

  it('builds consumer and ops marketing queries with store/status/paging/sort whitelist', () => {
    expect(
      buildMallFlashSalesQuery({ store_id: ' store-1 ', page: 2, page_size: 50, sort: 'created_at' }),
    ).toBe('/api/mall/flash-sales?store_id=store-1&page=2&page_size=50&sort=created_at');
    expect(buildMallFlashSalesQuery({ store_id: 'store-1', sort: 'bad' as never, page: 0 })).toBe(
      '/api/mall/flash-sales?store_id=store-1',
    );
    expect(buildMallCouponsQuery({ store_id: 'store-1', page: 1 })).toBe(
      '/api/mall/coupons?store_id=store-1&page=1',
    );
    expect(buildMyCouponsQuery({ page: 1, page_size: 20, sort: '-created_at' })).toBe(
      '/api/mall/my-coupons?page=1&page_size=20&sort=-created_at',
    );
    expect(
      buildOpsFlashSalesQuery({ status: 'ACTIVE', page: 1, sort: 'bad' as never }),
    ).toBe('/api/ops/flash-sales?status=ACTIVE&page=1');
    expect(buildOpsCouponsQuery({ status: 'PAUSED', page: 2 })).toBe(
      '/api/ops/coupons?status=PAUSED&page=2',
    );
  });

  it('calls consumer flash-sale endpoints with public list and auth for detail/grab/record', async () => {
    fetchMock.mockResolvedValueOnce(ok(page(flashSale)));
    await mallMarketingApi.listFlashSales({ store_id: 'store-1', page: 1 });
    let [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/mall/flash-sales?store_id=store-1&page=1');
    let headers = init.headers as Record<string, string>;
    expect(headers.Authorization).toBeUndefined();
    expect(headers['X-Store-Id']).toBeUndefined();

    fetchMock.mockResolvedValueOnce(ok(flashSale));
    await mallMarketingApi.getFlashSale('activity-1');
    [url, init] = fetchMock.mock.calls[1] as [string, RequestInit];
    expect(url).toBe('/api/mall/flash-sales/activity-1');
    headers = init.headers as Record<string, string>;
    expect(headers.Authorization).toBe('Bearer token-1');
    expect(headers['X-Store-Id']).toBeUndefined();

    fetchMock.mockResolvedValueOnce(ok(record, 202));
    await mallMarketingApi.grabFlashSaleItem(
      'activity-1',
      'item-1',
      { quantity: 2 },
      'idem-grab-1',
    );
    [url, init] = fetchMock.mock.calls[2] as [string, RequestInit];
    expect(url).toBe('/api/mall/flash-sales/activity-1/items/item-1/grab');
    expect(init.method).toBe('POST');
    expect(JSON.parse(String(init.body))).toEqual({ quantity: 2 });
    headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-grab-1');
    expect(headers.Authorization).toBe('Bearer token-1');
    expect(headers['X-Store-Id']).toBeUndefined();

    fetchMock.mockResolvedValueOnce(ok({ ...record, status: 'ORDER_CREATED', order_id: 'order-1' }));
    await mallMarketingApi.getFlashSaleRecord('record-1');
    [url, init] = fetchMock.mock.calls[3] as [string, RequestInit];
    expect(url).toBe('/api/mall/flash-sales/records/record-1');
    expect((init.headers as Record<string, string>).Authorization).toBe('Bearer token-1');
  });

  it('calls consumer coupon endpoints with public list, explicit claim key and auth my-coupons', async () => {
    fetchMock.mockResolvedValueOnce(ok(page(coupon)));
    await mallMarketingApi.listCoupons({ store_id: 'store-1', page: 1, sort: '-created_at' });
    let [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/mall/coupons?store_id=store-1&page=1&sort=-created_at');
    let headers = init.headers as Record<string, string>;
    expect(headers.Authorization).toBeUndefined();
    expect(headers['X-Store-Id']).toBeUndefined();

    fetchMock.mockResolvedValueOnce(ok(userCoupon));
    await mallMarketingApi.claimCoupon('coupon-1', 'idem-claim-1');
    [url, init] = fetchMock.mock.calls[1] as [string, RequestInit];
    expect(url).toBe('/api/mall/coupons/coupon-1/claim');
    expect(init.method).toBe('POST');
    expect(init.body).toBeUndefined();
    headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-claim-1');
    expect(headers.Authorization).toBe('Bearer token-1');
    expect(headers['X-Store-Id']).toBeUndefined();

    fetchMock.mockResolvedValueOnce(ok(page(userCoupon)));
    await mallMarketingApi.listMyCoupons({ page: 2, page_size: 20, sort: 'created_at' });
    [url, init] = fetchMock.mock.calls[2] as [string, RequestInit];
    expect(url).toBe('/api/mall/my-coupons?page=2&page_size=20&sort=created_at');
    expect((init.headers as Record<string, string>).Authorization).toBe('Bearer token-1');
  });

  it('calls ops flash-sale endpoints with X-Store-Id, keys and expected_version', async () => {
    fetchMock.mockResolvedValueOnce(ok(page(flashSale)));
    await opsMarketingApi.listFlashSales({ status: 'ACTIVE', page: 1 });
    let [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/ops/flash-sales?status=ACTIVE&page=1');
    let headers = init.headers as Record<string, string>;
    expect(headers['X-Store-Id']).toBe('store-1');
    expect(headers.Authorization).toBe('Bearer token-1');

    const createBody = {
      name: '新秒杀',
      start_at: '2027-01-01T00:00:00Z',
      end_at: '2027-01-01T02:00:00Z',
      items: [flashInput],
    };
    fetchMock.mockResolvedValueOnce(ok({ ...flashSale, status: 'DRAFT' }, 201));
    await opsMarketingApi.createFlashSale(createBody, 'idem-fs-create-1');
    [url, init] = fetchMock.mock.calls[1] as [string, RequestInit];
    expect(url).toBe('/api/ops/flash-sales');
    expect(init.method).toBe('POST');
    expect(JSON.parse(String(init.body))).toEqual(createBody);
    headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-fs-create-1');
    expect(headers['X-Store-Id']).toBe('store-1');

    fetchMock.mockResolvedValueOnce(ok(flashSale));
    await opsMarketingApi.getFlashSale('activity-1');
    [url, init] = fetchMock.mock.calls[2] as [string, RequestInit];
    expect(url).toBe('/api/ops/flash-sales/activity-1');

    const updateBody = {
      name: '更新秒杀',
      start_at: '2027-01-01T00:00:00Z',
      end_at: '2027-01-01T02:00:00Z',
      items: [flashInput],
      expected_version: 2,
    };
    fetchMock.mockResolvedValueOnce(ok({ ...flashSale, name: '更新秒杀' }));
    await opsMarketingApi.updateFlashSale('activity-1', updateBody, 'idem-fs-update-1');
    [url, init] = fetchMock.mock.calls[3] as [string, RequestInit];
    expect(url).toBe('/api/ops/flash-sales/activity-1');
    expect(init.method).toBe('PUT');
    expect(JSON.parse(String(init.body))).toEqual(updateBody);
    headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-fs-update-1');

    for (const [index, action] of ['pause', 'resume', 'end'].entries()) {
      fetchMock.mockResolvedValueOnce(ok(flashSale));
      await opsMarketingApi[`${action}FlashSale` as 'pauseFlashSale']('activity-1', `idem-fs-${action}-1`);
      [url, init] = fetchMock.mock.calls[4 + index] as [string, RequestInit];
      expect(url).toBe(`/api/ops/flash-sales/activity-1/${action}`);
      expect(init.method).toBe('POST');
      expect(init.body).toBeUndefined();
      headers = init.headers as Record<string, string>;
      expect(headers['Idempotency-Key']).toBe(`idem-fs-${action}-1`);
      expect(headers['X-Store-Id']).toBe('store-1');
    }
  });

  it('calls ops coupon endpoints with X-Store-Id, keys and expected_version', async () => {
    fetchMock.mockResolvedValueOnce(ok(page(coupon)));
    await opsMarketingApi.listCoupons({ status: 'ACTIVE', page: 1 });
    let [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/ops/coupons?status=ACTIVE&page=1');
    expect((init.headers as Record<string, string>)['X-Store-Id']).toBe('store-1');

    const createBody = {
      name: '满减券',
      coupon_type: 'AMOUNT_OFF' as const,
      threshold_cents: 1000,
      discount_amount_cents: 200,
      scope_type: 'ALL_STORE_PRODUCTS' as const,
      total_quantity: 100,
      per_user_limit: 1,
      claim_start_at: '2027-01-01T00:00:00Z',
      claim_end_at: '2027-01-02T00:00:00Z',
      use_start_at: '2027-01-01T00:00:00Z',
      use_end_at: '2027-01-03T00:00:00Z',
    };
    fetchMock.mockResolvedValueOnce(ok({ ...coupon, status: 'DRAFT' }, 201));
    await opsMarketingApi.createCoupon(createBody, 'idem-coupon-create-1');
    [url, init] = fetchMock.mock.calls[1] as [string, RequestInit];
    expect(url).toBe('/api/ops/coupons');
    expect(init.method).toBe('POST');
    expect(JSON.parse(String(init.body))).toEqual(createBody);
    let headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-coupon-create-1');
    expect(headers['X-Store-Id']).toBe('store-1');

    fetchMock.mockResolvedValueOnce(ok(coupon));
    await opsMarketingApi.getCoupon('coupon-1');
    [url, init] = fetchMock.mock.calls[2] as [string, RequestInit];
    expect(url).toBe('/api/ops/coupons/coupon-1');

    const updateBody = { name: '更新券', total_quantity: 200, expected_version: 2 };
    fetchMock.mockResolvedValueOnce(ok({ ...coupon, name: '更新券' }));
    await opsMarketingApi.updateCoupon('coupon-1', updateBody, 'idem-coupon-update-1');
    [url, init] = fetchMock.mock.calls[3] as [string, RequestInit];
    expect(url).toBe('/api/ops/coupons/coupon-1');
    expect(init.method).toBe('PUT');
    expect(JSON.parse(String(init.body))).toEqual(updateBody);
    headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-coupon-update-1');

    for (const [index, action] of ['pause', 'resume', 'end'].entries()) {
      fetchMock.mockResolvedValueOnce(ok(coupon));
      await opsMarketingApi[`${action}Coupon` as 'pauseCoupon']('coupon-1', `idem-coupon-${action}-1`);
      [url, init] = fetchMock.mock.calls[4 + index] as [string, RequestInit];
      expect(url).toBe(`/api/ops/coupons/coupon-1/${action}`);
      expect(init.method).toBe('POST');
      expect(init.body).toBeUndefined();
      headers = init.headers as Record<string, string>;
      expect(headers['Idempotency-Key']).toBe(`idem-coupon-${action}-1`);
      expect(headers['X-Store-Id']).toBe('store-1');
    }
  });
});
