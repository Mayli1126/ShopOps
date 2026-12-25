import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { Logistics, Order } from '@/api/types';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import type { StoreRole } from '@/types';
import { OpsOrderDetailPage } from './OpsOrderDetailPage';

vi.mock('@/api/opsOrders', () => ({
  opsOrdersApi: {
    list: vi.fn(),
    get: vi.fn(),
    ship: vi.fn(),
    getLogistics: vi.fn(),
    triggerMockLogisticsEvent: vi.fn(),
  },
}));

import { opsOrdersApi } from '@/api/opsOrders';

const opsMock = vi.mocked(opsOrdersApi);

const baseOrder: Order = {
  id: 'order-1',
  store_id: 'store-1',
  user_id: 'user-1',
  order_source: 'NORMAL',
  status: 'PAID',
  risk_level: 'MEDIUM',
  payable_cents: 12345,
  has_active_refund: false,
  shipping_address_json: {
    recipient: '张三',
    phone: '13800138000',
    province: '浙江省',
    city: '杭州市',
    district: '西湖区',
    detail: '文三路 1 号',
  },
  items: [
    {
      id: 'item-1',
      sku_id: 'sku-1',
      title_snapshot: '星曜 X1 轻薄智能手机',
      spec_snapshot_json: { 颜色: '黑' },
      unit_price_cents: 12345,
      quantity: 1,
      line_amount_cents: 12345,
      paid_amount_cents: 12345,
    },
  ],
  payments: [
    {
      id: 'pay-1',
      order_id: 'order-1',
      amount_cents: 12345,
      attempt_no: 1,
      status: 'SUCCEEDED',
      channel: 'MOCK',
      callback_id: 'CB-SECRET',
      external_payment_no: 'EXT-SECRET',
      paid_at: '2026-12-25T10:05:00',
    },
  ],
  latest_payment: {
    id: 'pay-1',
    order_id: 'order-1',
    amount_cents: 12345,
    attempt_no: 1,
    status: 'SUCCEEDED',
    channel: 'MOCK',
  },
  refunds: [],
  reviews: [],
  created_at: '2026-12-25T10:00:00',
};

const logistics: Logistics = {
  id: 'logistics-1',
  order_id: 'order-1',
  tracking_no: 'TRACK-1',
  carrier: 'MOCK',
  status: 'CREATED',
  mock_logistics: {
    available: true,
    provider: 'mock',
    event_codes: ['PICKED_UP', 'DELIVERED'],
  },
  events: [],
};

function setActor(role: StoreRole | null, platformRole = 'NONE') {
  useAuthStore.setState({
    status: 'authenticated',
    user: { id: 'u-1', username: 'operator', platform_role: platformRole },
    stores: role ? [{ storeId: 'store-1', name: '演示店铺', role }] : [],
    selectedStoreId: role ? 'store-1' : null,
    storeEpoch: 0,
  });
}

function renderDetail() {
  return render(
    <MemoryRouter
      initialEntries={['/ops/orders/order-1']}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route path="/ops/orders/:id" element={<OpsOrderDetailPage />} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('OpsOrderDetailPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    resetAuthStoreForTests();
    setActor('STORE_ADMIN');
    opsMock.get.mockResolvedValue(baseOrder);
    opsMock.getLogistics.mockResolvedValue(logistics);
    opsMock.ship.mockResolvedValue(logistics);
    opsMock.triggerMockLogisticsEvent.mockResolvedValue({
      callback_id: 'CB-SECRET',
      order_id: 'order-1',
      logistics_id: 'logistics-1',
      tracking_no: 'TRACK-1',
      event_code: 'PICKED_UP',
      event_time: '2026-12-25T10:10:00',
      logistics_status: 'PICKED_UP',
      order_status: 'SHIPPED',
      outcome: 'PROCESSED',
    });
  });

  afterEach(() => {
    cleanup();
    resetAuthStoreForTests();
  });

  it('renders ops detail, masks phone, hides internal payment fields and shows safe logistics', async () => {
    renderDetail();
    expect(await screen.findByTestId('ops-order-detail')).toBeInTheDocument();
    expect(screen.getByTestId('ops-order-status')).toHaveTextContent('已支付');
    expect(screen.getByText(/张三 138\*\*\*\*8000/)).toBeInTheDocument();
    expect(document.body.textContent).not.toContain('13800138000');
    expect(document.body.textContent).not.toContain('CB-SECRET');
    expect(document.body.textContent).not.toContain('EXT-SECRET');
    expect(await screen.findByTestId('logistics-details')).toBeInTheDocument();
    expect(screen.getByText('物流单号：TRACK-1')).toBeInTheDocument();
    expect(screen.getByTestId('ship-order-button')).toBeInTheDocument();
    expect(screen.getByTestId('mock-logistics-picked_up')).toBeInTheDocument();
    expect(screen.getByTestId('mock-logistics-delivered')).toBeInTheDocument();
  });

  it('triggers typed mock logistics event with idempotency key, refreshes and hides callback id', async () => {
    renderDetail();
    await screen.findByTestId('mock-logistics-picked_up');
    fireEvent.click(screen.getByTestId('mock-logistics-picked_up'));
    await waitFor(() => expect(opsMock.triggerMockLogisticsEvent).toHaveBeenCalledTimes(1));
    const [orderId, body, key] = opsMock.triggerMockLogisticsEvent.mock.calls[0];
    expect(orderId).toBe('order-1');
    expect(body).toEqual({ event_code: 'PICKED_UP' });
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(key[14]).toBe('7');
    expect(await screen.findByTestId('mock-logistics-notice')).toHaveTextContent('已处理');
    expect(document.body.textContent).not.toContain('CB-SECRET');
    await waitFor(() => expect(opsMock.get).toHaveBeenCalledTimes(2));
    await waitFor(() => expect(opsMock.getLogistics).toHaveBeenCalledTimes(2));
  });

  it('ships order from detail using modal carrier/idempotency and hides mock controls for read-only CS', async () => {
    opsMock.get
      .mockResolvedValueOnce(baseOrder)
      .mockResolvedValueOnce({ ...baseOrder, status: 'SHIPPED' });
    renderDetail();
    await screen.findByTestId('ship-order-button');
    fireEvent.click(screen.getByTestId('ship-order-button'));
    fireEvent.change(await screen.findByTestId('ship-order-carrier'), { target: { value: 'MOCK' } });
    fireEvent.click(screen.getByTestId('ship-order-submit'));
    await waitFor(() => expect(opsMock.ship).toHaveBeenCalledTimes(1));
    expect(opsMock.ship.mock.calls[0].slice(0, 1)[0]).toBe('order-1');
    expect(opsMock.ship.mock.calls[0][1]).toEqual({ carrier: 'MOCK' });
    expect(opsMock.ship.mock.calls[0][2][14]).toBe('7');
    await waitFor(() => expect(opsMock.get).toHaveBeenCalledTimes(2));
    cleanup();

    setActor('CS');
    opsMock.get.mockResolvedValue(baseOrder);
    renderDetail();
    await screen.findByTestId('ops-order-detail');
    expect(screen.queryByTestId('ship-order-button')).not.toBeInTheDocument();
    expect(screen.queryByTestId('mock-logistics-picked_up')).not.toBeInTheDocument();
    expect(screen.getByText('只读')).toBeInTheDocument();
  });

  it('hides ship button for active refund and handles 404 logistics as empty state', async () => {
    opsMock.get.mockResolvedValueOnce({ ...baseOrder, has_active_refund: true });
    opsMock.getLogistics.mockRejectedValueOnce(
      new ApiError({ code: 'NOT_FOUND', httpStatus: 404 }),
    );
    renderDetail();
    await screen.findByTestId('ops-order-detail');
    expect(screen.queryByTestId('ship-order-button')).not.toBeInTheDocument();
    expect(screen.getByText('退款进行中，暂不可发货')).toBeInTheDocument();
    expect(await screen.findByTestId('ops-logistics-empty')).toHaveTextContent('暂无物流信息');
  });

  it('blocks platform admin access', async () => {
    setActor('STORE_ADMIN', 'PLATFORM_ADMIN');
    renderDetail();
    expect(await screen.findByText('平台管理员不进入订单管理')).toBeInTheDocument();
    expect(opsMock.get).not.toHaveBeenCalled();
  });
});
