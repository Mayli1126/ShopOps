import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { Logistics, Order } from '@/api/types';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import type { StoreRole } from '@/types';
import { OpsOrdersPage } from './OpsOrdersPage';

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

const paidOrder: Order = {
  id: 'order-paid',
  store_id: 'store-1',
  order_source: 'NORMAL',
  status: 'PAID',
  risk_level: 'LOW',
  payable_cents: 12345,
  has_active_refund: false,
  latest_payment: {
    id: 'pay-1',
    order_id: 'order-paid',
    amount_cents: 12345,
    attempt_no: 2,
    status: 'SUCCEEDED',
    channel: 'MOCK',
  },
  payment_deadline_at: '2999-01-01T00:00:00Z',
  created_at: '2026-12-25T10:00:00',
};

const refundOrder: Order = {
  ...paidOrder,
  id: 'order-refund',
  has_active_refund: true,
};

const logistics: Logistics = {
  id: 'logistics-1',
  order_id: 'order-paid',
  tracking_no: 'TRACK-1',
  carrier: 'SF',
  status: 'CREATED',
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

function LocationProbe() {
  const location = useLocation();
  return <div data-testid="location">{`${location.pathname}${location.search}`}</div>;
}

function renderPage(entry = '/ops/orders') {
  return render(
    <MemoryRouter
      initialEntries={[entry]}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route
          path="/ops/orders"
          element={
            <>
              <OpsOrdersPage />
              <LocationProbe />
            </>
          }
        />
      </Routes>
    </MemoryRouter>,
  );
}

describe('OpsOrdersPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    resetAuthStoreForTests();
    setActor('STORE_ADMIN');
    opsMock.list.mockResolvedValue({
      items: [paidOrder, refundOrder],
      total: 2,
      page: 1,
      page_size: 20,
    });
    opsMock.ship.mockResolvedValue(logistics);
  });

  afterEach(() => {
    cleanup();
    resetAuthStoreForTests();
  });

  it('shows order/payment summary and ships PAID orders without active refund', async () => {
    renderPage();
    expect(await screen.findByTestId('ops-order-card-order-paid')).toBeInTheDocument();
    const paidCard = screen.getByTestId('ops-order-card-order-paid');
    expect(paidCard).toHaveTextContent('已支付');
    expect(paidCard).toHaveTextContent('应付金额：¥123.45');
    expect(paidCard).toHaveTextContent('支付状态：支付成功');
    expect(paidCard).toHaveTextContent('尝试次数：2');
    expect(paidCard).toHaveTextContent('支付截止');
    expect(screen.getByTestId('ship-order-order-paid')).toBeInTheDocument();

    const refundCard = screen.getByTestId('ops-order-card-order-refund');
    expect(refundCard).toHaveTextContent('退款进行中');
    expect(refundCard).toHaveTextContent('退款进行中，暂不可发货');
    expect(screen.queryByTestId('ship-order-order-refund')).not.toBeInTheDocument();
  });

  it('opens ship modal, submits carrier, uses idempotency key and refreshes list', async () => {
    renderPage();
    await screen.findByTestId('ops-order-card-order-paid');
    fireEvent.click(screen.getByTestId('ship-order-order-paid'));
    expect(await screen.findByTestId('ship-order-modal')).toBeInTheDocument();
    fireEvent.change(screen.getByTestId('ship-order-carrier'), { target: { value: '  SF  ' } });
    fireEvent.click(screen.getByTestId('ship-order-submit'));
    await waitFor(() => expect(opsMock.ship).toHaveBeenCalledTimes(1));
    const [orderId, body, key] = opsMock.ship.mock.calls[0];
    expect(orderId).toBe('order-paid');
    expect(body).toEqual({ carrier: 'SF' });
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(key[14]).toBe('7');
    await waitFor(() => expect(opsMock.list).toHaveBeenCalledTimes(2));
  });

  it('shows REFUND_IN_PROGRESS error, refreshes list and enforces CS/APPROVER read-only', async () => {
    opsMock.ship.mockRejectedValueOnce(new ApiError({ code: 'REFUND_IN_PROGRESS', httpStatus: 409 }));
    renderPage();
    await screen.findByTestId('ops-order-card-order-paid');
    fireEvent.click(screen.getByTestId('ship-order-order-paid'));
    fireEvent.click(await screen.findByTestId('ship-order-submit'));
    expect(await screen.findByTestId('ship-order-error')).toHaveTextContent('退款');
    await waitFor(() => expect(opsMock.list).toHaveBeenCalledTimes(2));
    cleanup();

    setActor('CS');
    renderPage();
    await screen.findByTestId('ops-order-card-order-paid');
    expect(screen.queryByTestId('ship-order-order-paid')).not.toBeInTheDocument();
    expect(screen.getByTestId('ops-order-card-order-paid')).toHaveTextContent('只读');
  });

  it('restores URL filters/pagination and blocks platform admin', async () => {
    renderPage('/ops/orders?status=PAID&risk_level=HIGH&page=2&sort=created_at');
    await screen.findByTestId('ops-order-card-order-paid');
    expect(opsMock.list).toHaveBeenCalledWith(
      {
        status: 'PAID',
        risk_level: 'HIGH',
        from: undefined,
        to: undefined,
        page: 2,
        page_size: 20,
        sort: 'created_at',
      },
      expect.anything(),
    );
    expect(screen.getByTestId('location')).toHaveTextContent(
      'status=PAID&risk_level=HIGH&page=2&sort=created_at',
    );
    cleanup();

    setActor('STORE_ADMIN', 'PLATFORM_ADMIN');
    renderPage();
    expect(await screen.findByText('平台管理员不进入订单管理')).toBeInTheDocument();
    expect(opsMock.list).toHaveBeenCalledTimes(1);
  });

  it('shows empty and recoverable error states', async () => {
    opsMock.list.mockResolvedValueOnce({ items: [], total: 0, page: 1, page_size: 20 });
    const first = renderPage();
    expect(await screen.findByText('暂无订单')).toBeInTheDocument();
    first.unmount();

    opsMock.list
      .mockRejectedValueOnce(new Error('network down'))
      .mockResolvedValue({ items: [paidOrder], total: 1, page: 1, page_size: 20 });
    renderPage();
    expect(await screen.findByText('订单列表加载失败')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(await screen.findByTestId('ops-order-card-order-paid')).toBeInTheDocument();
  });
});
