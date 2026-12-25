import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Order } from '@/api/types';
import { OrdersPage } from './OrdersPage';

vi.mock('@/api/consumer', () => ({
  consumerApi: {
    listOrders: vi.fn(),
    cancelOrder: vi.fn(),
  },
}));

import { consumerApi } from '@/api/consumer';

const consumerMock = vi.mocked(consumerApi);

const pendingOrder: Order = {
  id: 'order-pending',
  store_id: 'store-1',
  order_source: 'NORMAL',
  status: 'PENDING_PAYMENT',
  payable_cents: 12345,
  created_at: '2026-12-25T10:00:00',
};

const paidOrder: Order = {
  id: 'order-paid',
  store_id: 'store-1',
  order_source: 'NORMAL',
  status: 'PAID',
  payable_cents: 5000,
  created_at: '2026-12-24T10:00:00',
};

function renderOrders(entry = '/orders') {
  return render(
    <MemoryRouter
      initialEntries={[entry]}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route path="/orders" element={<OrdersPage />} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('OrdersPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    consumerMock.listOrders.mockResolvedValue({
      items: [pendingOrder, paidOrder],
      total: 2,
      page: 1,
      page_size: 20,
    });
    consumerMock.cancelOrder.mockResolvedValue({ ...pendingOrder, status: 'CANCELLED' });
  });

  afterEach(() => cleanup());

  it('lists own orders, only offers cancel for pending payment and cancels idempotently', async () => {
    renderOrders();
    expect(await screen.findByTestId('order-card-order-pending')).toBeInTheDocument();
    expect(screen.getByTestId('order-card-order-paid')).toBeInTheDocument();
    expect(screen.getByTestId('order-card-order-pending')).toHaveTextContent('待支付');
    expect(screen.getByTestId('order-card-order-paid')).toHaveTextContent('已支付');
    expect(screen.getByTestId('order-card-order-pending')).toHaveTextContent('¥123.45');
    expect(screen.queryByTestId('cancel-order-order-paid')).not.toBeInTheDocument();

    fireEvent.click(screen.getByTestId('cancel-order-order-pending'));
    fireEvent.click(await screen.findByRole('button', { name: '确认取消' }));
    await waitFor(() => expect(consumerMock.cancelOrder).toHaveBeenCalledTimes(1));
    const [orderId, body, key] = consumerMock.cancelOrder.mock.calls[0];
    expect(orderId).toBe('order-pending');
    expect(body).toEqual({});
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(key[14]).toBe('7');
    await waitFor(() => expect(consumerMock.listOrders).toHaveBeenCalledTimes(2));
    expect(consumerMock.listOrders.mock.calls[0][0]).toMatchObject({
      page: 1,
      page_size: 20,
      sort: '-created_at',
    });
  });

  it('restores status/page from URL when querying orders', async () => {
    renderOrders('/orders?status=PAID&page=2');
    await screen.findByTestId('order-card-order-pending');
    expect(consumerMock.listOrders).toHaveBeenCalledWith(
      { status: 'PAID', page: 2, page_size: 20, sort: '-created_at' },
      expect.anything(),
    );
  });

  it('shows empty and recoverable error states', async () => {
    consumerMock.listOrders.mockResolvedValueOnce({ items: [], total: 0, page: 1, page_size: 20 });
    const first = renderOrders();
    expect(await screen.findByText('暂无订单')).toBeInTheDocument();
    first.unmount();

    consumerMock.listOrders
      .mockRejectedValueOnce(new Error('network down'))
      .mockResolvedValue({ items: [paidOrder], total: 1, page: 1, page_size: 20 });
    renderOrders();
    expect(await screen.findByText('订单列表加载失败')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(await screen.findByTestId('order-card-order-paid')).toBeInTheDocument();
  });
});
