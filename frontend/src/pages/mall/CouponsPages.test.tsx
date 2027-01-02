import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { CouponDetail } from '@/api/marketing';
import type { UserCoupon } from '@/api/types';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import { CouponsPage } from './CouponsPage';
import { MyCouponsPage } from '@/pages/consumer/MyCouponsPage';

vi.mock('@/api/marketing', () => ({
  mallMarketingApi: {
    listFlashSales: vi.fn(),
    getFlashSale: vi.fn(),
    grabFlashSaleItem: vi.fn(),
    getFlashSaleRecord: vi.fn(),
    listCoupons: vi.fn(),
    claimCoupon: vi.fn(),
    listMyCoupons: vi.fn(),
  },
  opsMarketingApi: {},
}));

vi.mock('@/api/catalog', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/catalog')>();
  return {
    ...actual,
    catalogApi: {
      ...actual.catalogApi,
      listStores: vi.fn(),
    },
  };
});

import { catalogApi } from '@/api/catalog';
import { mallMarketingApi } from '@/api/marketing';

const catalogMock = vi.mocked(catalogApi);
const marketingMock = vi.mocked(mallMarketingApi);

const ORDER_ID = '11111111-1111-7111-8111-111111111111';
const PRODUCT_ID = '22222222-2222-7222-8222-222222222222';

const availableCoupon: CouponDetail = {
  id: 'coupon-1',
  store_id: 'store-1',
  name: '满100减20',
  coupon_type: 'AMOUNT_OFF',
  threshold_cents: 10000,
  discount_amount_cents: 2000,
  scope_type: 'ALL_STORE_PRODUCTS',
  total_quantity: 100,
  claimed_quantity: 30,
  per_user_limit: 1,
  claim_start_at: '2026-01-01T00:00:00Z',
  claim_end_at: '2999-01-01T00:00:00Z',
  use_start_at: '2026-01-01T00:00:00Z',
  use_end_at: '2999-01-01T00:00:00Z',
  status: 'ACTIVE',
};

const soldOutCoupon: CouponDetail = {
  ...availableCoupon,
  id: 'coupon-soldout',
  name: '九折券',
  coupon_type: 'PERCENT_OFF',
  threshold_cents: 0,
  discount_amount_cents: undefined,
  discount_rate_bps: 9000,
  max_discount_cents: 5000,
  scope_type: 'PRODUCT_LIST',
  scope_ids_json: [PRODUCT_ID],
  total_quantity: 10,
  claimed_quantity: 10,
};

const unusedUserCoupon: UserCoupon = {
  id: 'uc-1',
  coupon_id: 'coupon-1',
  status: 'UNUSED',
  claim_no: 1,
  claimed_at: '2026-12-26T10:00:00',
  expire_at: '2027-01-01T00:00:00Z',
  locked_order_id: null,
  used_order_id: null,
};

const lockedUserCoupon: UserCoupon = {
  ...unusedUserCoupon,
  id: 'uc-2',
  status: 'LOCKED',
  locked_order_id: ORDER_ID,
};

const usedUserCoupon: UserCoupon = {
  ...unusedUserCoupon,
  id: 'uc-3',
  status: 'USED',
  used_order_id: ORDER_ID,
  used_at: '2026-12-26T12:00:00',
};

const expiredUserCoupon: UserCoupon = {
  ...unusedUserCoupon,
  id: 'uc-4',
  status: 'EXPIRED',
};

function setAuth(status: 'anonymous' | 'authenticated') {
  useAuthStore.setState({
    status,
    user: status === 'authenticated' ? { id: 'user-1', username: 'buyer' } : null,
    stores: [],
    selectedStoreId: null,
    storeEpoch: 0,
  });
}

function LocationProbe() {
  const location = useLocation();
  return <div data-testid="location">{`${location.pathname}${location.search}`}</div>;
}

function renderAt(entry: string) {
  return render(
    <MemoryRouter
      initialEntries={[entry]}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route
          path="/coupons"
          element={
            <>
              <CouponsPage />
              <LocationProbe />
            </>
          }
        />
        <Route path="/my-coupons" element={<MyCouponsPage />} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('consumer coupon pages', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    resetAuthStoreForTests();
    setAuth('anonymous');
    catalogMock.listStores.mockResolvedValue({
      items: [
        { id: 'store-1', name: '演示店铺一', status: 'ACTIVE' },
        { id: 'store-2', name: '演示店铺二', status: 'ACTIVE' },
      ],
      total: 2,
      page: 1,
      page_size: 100,
    });
    marketingMock.listCoupons.mockResolvedValue({
      items: [availableCoupon, soldOutCoupon],
      total: 2,
      page: 1,
      page_size: 20,
    });
    marketingMock.claimCoupon.mockResolvedValue(unusedUserCoupon);
    marketingMock.listMyCoupons.mockResolvedValue({
      items: [unusedUserCoupon, lockedUserCoupon, usedUserCoupon, expiredUserCoupon],
      total: 4,
      page: 1,
      page_size: 20,
    });
  });

  afterEach(() => cleanup());

  it('lists coupons by store_id, shows login gate/sold-out, and claims with same-key retry', async () => {
    const first = renderAt('/coupons?store_id=store-1&page=2&sort=created_at');
    expect(await screen.findByTestId('coupon-card-coupon-1')).toBeInTheDocument();
    expect(marketingMock.listCoupons).toHaveBeenCalledWith(
      { store_id: 'store-1', page: 2, page_size: 20, sort: 'created_at' },
      expect.anything(),
    );
    expect(screen.getByTestId('location')).toHaveTextContent(
      '/coupons?store_id=store-1&page=2&sort=created_at',
    );
    const card = screen.getByTestId('coupon-card-coupon-1');
    expect(card).toHaveTextContent('满减券');
    expect(card).toHaveTextContent('满 ¥100.00 可用');
    expect(card).toHaveTextContent('减 ¥20.00');
    expect(card).toHaveTextContent('剩余可领：70');
    expect(card).toHaveTextContent('每人限领：1');
    expect(screen.getByTestId('login-to-claim-coupon-1').closest('a')).toHaveAttribute(
      'href',
      '/login?next=%2Fcoupons%3Fstore_id%3Dstore-1',
    );
    const soldOutCard = screen.getByTestId('coupon-card-coupon-soldout');
    expect(soldOutCard).toHaveTextContent('折扣率 9000 bps，最高减 ¥50.00');
    expect(soldOutCard).toHaveTextContent('剩余可领：0');
    expect(screen.getByTestId('claim-coupon-coupon-soldout')).toBeDisabled();
    expect(screen.getByTestId('go-my-coupons').closest('a')).toHaveAttribute(
      'href',
      '/my-coupons',
    );
    first.unmount();

    setAuth('authenticated');
    marketingMock.claimCoupon
      .mockRejectedValueOnce(new ApiError({ code: 'STATE_CONFLICT', httpStatus: 409 }))
      .mockResolvedValueOnce(unusedUserCoupon);
    renderAt('/coupons?store_id=store-1');
    await screen.findByTestId('coupon-card-coupon-1');
    const claimButton = screen.getByTestId('claim-coupon-coupon-1');
    fireEvent.click(claimButton);
    fireEvent.click(claimButton);
    await waitFor(() => expect(marketingMock.claimCoupon).toHaveBeenCalledTimes(1));
    const [couponId, key] = marketingMock.claimCoupon.mock.calls[0];
    expect(couponId).toBe('coupon-1');
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(key[14]).toBe('7');
    expect(await screen.findByTestId('claim-coupon-error-coupon-1')).toHaveTextContent(
      '当前业务状态',
    );
    expect(marketingMock.listCoupons).toHaveBeenCalledTimes(2);

    fireEvent.click(screen.getByTestId('claim-coupon-coupon-1'));
    await waitFor(() => expect(marketingMock.claimCoupon).toHaveBeenCalledTimes(2));
    expect(marketingMock.claimCoupon.mock.calls[1][1]).toBe(key);
    await waitFor(() => expect(marketingMock.listCoupons).toHaveBeenCalledTimes(3));
    expect(marketingMock.listCoupons.mock.calls[2][0]).toMatchObject({
      store_id: 'store-1',
      page: 1,
    });
    expect(await screen.findByTestId('coupon-claim-notice')).toHaveTextContent('优惠券领取成功');
    expect(screen.getByTestId('coupon-my-coupons-link')).toHaveAttribute('href', '/my-coupons');
  });

  it('lists my coupons with statuses, expire time and locked/used order links', async () => {
    renderAt('/my-coupons?page=2&sort=created_at');
    expect(await screen.findByTestId('my-coupon-card-uc-1')).toBeInTheDocument();
    expect(marketingMock.listMyCoupons).toHaveBeenCalledWith(
      { page: 2, page_size: 20, sort: 'created_at' },
      expect.anything(),
    );
    expect(screen.getByTestId('my-coupon-status-uc-1')).toHaveTextContent('未使用');
    expect(screen.getByTestId('my-coupon-status-uc-2')).toHaveTextContent('已锁定');
    expect(screen.getByTestId('my-coupon-status-uc-3')).toHaveTextContent('已使用');
    expect(screen.getByTestId('my-coupon-status-uc-4')).toHaveTextContent('已过期');
    expect(screen.getByTestId('my-coupon-expire-uc-1')).toHaveTextContent('过期时间：2027-01-01');
    expect(screen.getByTestId('my-coupon-locked-order-uc-2')).toHaveAttribute(
      'href',
      `/orders/${ORDER_ID}`,
    );
    expect(screen.getByTestId('my-coupon-used-order-uc-3')).toHaveAttribute(
      'href',
      `/orders/${ORDER_ID}`,
    );
    expect(screen.getByTestId('my-coupon-card-uc-1')).toHaveTextContent('领取序号：1');
  });

  it('shows empty and recoverable error states for my coupons', async () => {
    marketingMock.listMyCoupons.mockResolvedValueOnce({
      items: [],
      total: 0,
      page: 1,
      page_size: 20,
    });
    const first = renderAt('/my-coupons');
    expect(await screen.findByText('暂无优惠券')).toBeInTheDocument();
    first.unmount();

    marketingMock.listMyCoupons
      .mockRejectedValueOnce(new Error('network down'))
      .mockResolvedValue({ items: [unusedUserCoupon], total: 1, page: 1, page_size: 20 });
    renderAt('/my-coupons');
    expect(await screen.findByText('我的优惠券加载失败')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(await screen.findByTestId('my-coupon-card-uc-1')).toBeInTheDocument();
  });

  it('auto-loads only stores with claimable coupons when store_id is omitted', async () => {
    marketingMock.listCoupons.mockImplementation(async (query) => {
      if (query.store_id === 'store-2') {
        return { items: [], total: 0, page: 1, page_size: 50 };
      }
      return { items: [availableCoupon], total: 1, page: 1, page_size: 50 };
    });

    renderAt('/coupons');
    expect(await screen.findByTestId('coupon-store-store-1')).toBeInTheDocument();
    expect(screen.queryByTestId('coupon-store-store-2')).not.toBeInTheDocument();
    expect(screen.getByText('演示店铺一')).toBeInTheDocument();
    expect(catalogMock.listStores).toHaveBeenCalled();
  });
});
