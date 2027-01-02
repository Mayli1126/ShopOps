import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { FlashSaleActivityDetail } from '@/api/marketing';
import type { FlashSaleRecord } from '@/api/types';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import { FlashSalesPage } from './FlashSalesPage';
import { FlashSaleDetailPage } from './FlashSaleDetailPage';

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

const activity: FlashSaleActivityDetail = {
  id: 'activity-1',
  store_id: 'store-1',
  name: '限时秒杀',
  status: 'ACTIVE',
  start_at: '2026-01-01T00:00:00Z',
  end_at: '2999-01-01T00:00:00Z',
  version: 2,
  items: [
    {
      id: 'item-1',
      activity_id: 'activity-1',
      sku_id: 'sku-1',
      sku_code: 'SKU-1',
      product_title: '星耀手机',
      sale_price_cents: 1999,
      activity_stock: 10,
      remaining_stock: 5,
      per_user_limit: 2,
      allow_coupon: true,
    },
    {
      id: 'item-2',
      activity_id: 'activity-1',
      sku_id: 'sku-2',
      sku_code: 'SKU-2',
      product_title: '售罄耳机',
      sale_price_cents: 999,
      activity_stock: 3,
      remaining_stock: 0,
      per_user_limit: 1,
      allow_coupon: false,
      sold_out_at: '2026-02-01T00:00:00Z',
    },
  ],
};

const pendingRecord: FlashSaleRecord = {
  id: 'record-1',
  activity_id: 'activity-1',
  activity_item_id: 'item-1',
  quantity: 2,
  status: 'PENDING_ORDER',
  order_id: null,
  idempotency_key: 'idem-grab-1',
};

const orderCreatedRecord: FlashSaleRecord = {
  ...pendingRecord,
  status: 'ORDER_CREATED',
  order_id: ORDER_ID,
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
          path="/flash-sales"
          element={
            <>
              <FlashSalesPage />
              <LocationProbe />
            </>
          }
        />
        <Route path="/flash-sales/:activityId" element={<FlashSaleDetailPage />} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('consumer flash-sale pages', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    resetAuthStoreForTests();
    setAuth('authenticated');
    catalogMock.listStores.mockResolvedValue({
      items: [
        { id: 'store-1', name: '演示店铺一', status: 'ACTIVE' },
        { id: 'store-2', name: '演示店铺二', status: 'ACTIVE' },
      ],
      total: 2,
      page: 1,
      page_size: 100,
    });
    marketingMock.listFlashSales.mockResolvedValue({
      items: [activity],
      total: 1,
      page: 1,
      page_size: 20,
    });
    marketingMock.getFlashSale.mockResolvedValue(activity);
    marketingMock.grabFlashSaleItem.mockResolvedValue(pendingRecord);
    marketingMock.getFlashSaleRecord.mockResolvedValue(orderCreatedRecord);
  });

  afterEach(() => {
    cleanup();
    resetAuthStoreForTests();
  });

  it('lists participable flash sales by store_id with items, price, stock and limit', async () => {
    renderAt('/flash-sales?store_id=store-1&page=2&sort=created_at');
    expect(await screen.findByTestId('flash-sale-card-activity-1')).toBeInTheDocument();
    expect(marketingMock.listFlashSales).toHaveBeenCalledWith(
      { store_id: 'store-1', page: 2, page_size: 20, sort: 'created_at' },
      expect.anything(),
    );
    expect(screen.getByTestId('location')).toHaveTextContent(
      'store_id=store-1&page=2&sort=created_at',
    );
    const card = screen.getByTestId('flash-sale-card-activity-1');
    expect(card).toHaveTextContent('抢购中');
    expect(card).toHaveTextContent('限时秒杀');
    expect(card).toHaveTextContent('星耀手机');
    expect(card).toHaveTextContent('秒杀价：¥19.99');
    expect(card).toHaveTextContent('剩余：5/10');
    expect(card).toHaveTextContent('限购：2');
    expect(card).toHaveTextContent('已售罄');
    expect(screen.getByTestId('view-flash-sale-activity-1').closest('a')).toHaveAttribute(
      'href',
      '/flash-sales/activity-1',
    );
  });

  it('requires login for detail and displays items/blocked sold-out state', async () => {
    setAuth('anonymous');
    const first = renderAt('/flash-sales/activity-1');
    expect(await screen.findByText('请先登录参与秒杀')).toBeInTheDocument();
    expect(screen.getByTestId('login-for-flash-sale').closest('a')).toHaveAttribute(
      'href',
      '/login?next=%2Fflash-sales%2Factivity-1',
    );
    expect(marketingMock.getFlashSale).not.toHaveBeenCalled();
    first.unmount();

    setAuth('authenticated');
    renderAt('/flash-sales/activity-1');
    expect(await screen.findByTestId('flash-sale-detail')).toBeInTheDocument();
    expect(marketingMock.getFlashSale).toHaveBeenCalledWith('activity-1', expect.anything());
    expect(screen.getByTestId('flash-detail-status')).toHaveTextContent('抢购中');
    expect(screen.getByTestId('flash-item-item-1')).toHaveTextContent('星耀手机');
    expect(screen.getByTestId('flash-item-item-1')).toHaveTextContent('¥19.99');
    expect(screen.getByTestId('flash-item-item-1')).toHaveTextContent('允许叠加优惠券');
    expect(screen.getByTestId('grab-item-item-1')).toBeEnabled();
    expect(screen.getByTestId('grab-item-item-2')).toBeDisabled();
    expect(screen.getByTestId('flash-item-block-item-2')).toHaveTextContent('已售罄');
  });

  it('validates grab quantity, reuses key on failure and refreshes record to order link', async () => {
    marketingMock.grabFlashSaleItem
      .mockRejectedValueOnce(new ApiError({ code: 'STATE_CONFLICT', httpStatus: 409 }))
      .mockResolvedValueOnce(pendingRecord);
    marketingMock.getFlashSale
      .mockResolvedValueOnce(activity)
      .mockResolvedValueOnce({ ...activity, items: [activity.items![0], activity.items![1]] });
    renderAt('/flash-sales/activity-1');
    await screen.findByTestId('flash-sale-detail');
    fireEvent.click(screen.getByTestId('grab-item-item-1'));
    expect(await screen.findByTestId('flash-grab-modal')).toBeInTheDocument();
    fireEvent.change(screen.getByTestId('flash-grab-quantity'), { target: { value: '3' } });
    fireEvent.click(screen.getByTestId('flash-grab-submit'));
    expect(await screen.findByTestId('flash-grab-validation-error')).toHaveTextContent('1-2');

    fireEvent.change(screen.getByTestId('flash-grab-quantity'), { target: { value: '2' } });
    fireEvent.click(screen.getByTestId('flash-grab-submit'));
    fireEvent.click(screen.getByTestId('flash-grab-submit'));
    await waitFor(() => expect(marketingMock.grabFlashSaleItem).toHaveBeenCalledTimes(1));
    const [activityId, itemId, body, key] = marketingMock.grabFlashSaleItem.mock.calls[0];
    expect(activityId).toBe('activity-1');
    expect(itemId).toBe('item-1');
    expect(body).toEqual({ quantity: 2 });
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(key[14]).toBe('7');
    expect(await screen.findByTestId('flash-grab-error')).toHaveTextContent('当前业务状态');
    expect(marketingMock.getFlashSale).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByTestId('flash-grab-submit'));
    await waitFor(() => expect(marketingMock.grabFlashSaleItem).toHaveBeenCalledTimes(2));
    expect(marketingMock.grabFlashSaleItem.mock.calls[1][3]).toBe(key);
    await waitFor(() => expect(marketingMock.getFlashSale).toHaveBeenCalledTimes(2));
    expect(await screen.findByTestId('flash-record-panel')).toBeInTheDocument();
    expect(screen.getByTestId('flash-record-status')).toHaveTextContent('排队建单中');
    expect(screen.queryByTestId('flash-record-order-link')).not.toBeInTheDocument();
    expect(screen.queryByTestId('flash-grab-modal')).not.toBeInTheDocument();

    fireEvent.click(screen.getByTestId('refresh-flash-record'));
    await waitFor(() =>
      expect(marketingMock.getFlashSaleRecord).toHaveBeenCalledWith('record-1'),
    );
    await waitFor(() =>
      expect(screen.getByTestId('flash-record-status')).toHaveTextContent('已生成订单'),
    );
    expect(screen.getByTestId('flash-record-order-link')).toHaveAttribute(
      'href',
      `/orders/${ORDER_ID}`,
    );
  });

  it('auto-loads only stores with active flash sales when store_id is omitted', async () => {
    marketingMock.listFlashSales.mockImplementation(async (query) => {
      if (query.store_id === 'store-2') {
        return { items: [], total: 0, page: 1, page_size: 50 };
      }
      return { items: [activity], total: 1, page: 1, page_size: 50 };
    });

    renderAt('/flash-sales');
    expect(await screen.findByTestId('flash-sale-store-store-1')).toBeInTheDocument();
    expect(screen.queryByTestId('flash-sale-store-store-2')).not.toBeInTheDocument();
    expect(screen.getByText('演示店铺一')).toBeInTheDocument();
    expect(catalogMock.listStores).toHaveBeenCalled();
  });
});
