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

vi.mock('@/api/payments', () => ({
  paymentsApi: {
    payOrder: vi.fn(),
    triggerMockCallback: vi.fn(),
  },
}));

import { consumerApi } from '@/api/consumer';
import { paymentsApi } from '@/api/payments';

const consumerMock = vi.mocked(consumerApi);
const paymentsMock = vi.mocked(paymentsApi);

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

  it('shows latest payment summary and completes mock payment from list then refreshes list', async () => {
    const payableOrder: Order = {
      ...pendingOrder,
      payment_deadline_at: '2999-01-01T00:00:00Z',
      latest_payment: {
        id: 'payment-1',
        order_id: 'order-pending',
        amount_cents: 12345,
        attempt_no: 1,
        status: 'PENDING',
        channel: 'MOCK',
        paid_at: null,
        mock_payment: { available: true, provider: 'mock', outcomes: ['SUCCESS', 'FAILED'] },
      },
    };
    const paidAfterMock: Order = {
      ...paidOrder,
      id: 'order-pending',
      status: 'PAID',
      payable_cents: 12345,
      latest_payment: {
        ...payableOrder.latest_payment!,
        status: 'SUCCEEDED',
        paid_at: '2026-12-25T10:05:00',
      },
    };
    consumerMock.listOrders
      .mockResolvedValueOnce({ items: [payableOrder], total: 1, page: 1, page_size: 20 })
      .mockResolvedValue({ items: [paidAfterMock], total: 1, page: 1, page_size: 20 });
    paymentsMock.triggerMockCallback.mockResolvedValueOnce({
      callback_id: 'CB-SECRET',
      order_id: 'order-pending',
      payment_id: 'payment-1',
      attempt_no: 1,
      payment_status: 'SUCCEEDED',
      order_status: 'PAID',
      outcome: 'PROCESSED',
    });

    renderOrders();
    expect(await screen.findByTestId('order-card-order-pending')).toBeInTheDocument();
    const card = screen.getByTestId('order-card-order-pending');
    expect(card).toHaveTextContent('支付处理中');
    expect(card).toHaveTextContent('支付金额：¥123.45');
    expect(card).toHaveTextContent('尝试次数：1');
    expect(card).toHaveTextContent('支付截止');
    expect(screen.queryByTestId('pay-order-button')).not.toBeInTheDocument();

    fireEvent.click(screen.getByTestId('mock-pay-success'));
    await waitFor(() => expect(paymentsMock.triggerMockCallback).toHaveBeenCalledTimes(1));
    expect(paymentsMock.triggerMockCallback.mock.calls[0].slice(0, 2)).toEqual([
      'order-pending',
      'SUCCESS',
    ]);
    await waitFor(() => expect(consumerMock.listOrders).toHaveBeenCalledTimes(2));
    await waitFor(() =>
      expect(screen.getByTestId('order-card-order-pending')).toHaveTextContent('已支付'),
    );
    expect(screen.queryByTestId('mock-pay-success')).not.toBeInTheDocument();
    expect(document.body.textContent).not.toContain('CB-SECRET');
  });

  it('restores status/page from URL when querying orders', async () => {
    renderOrders('/orders?status=PAID&page=2');
    await screen.findByTestId('order-card-order-pending');
    expect(consumerMock.listOrders).toHaveBeenCalledWith(
      { status: 'PAID', page: 2, page_size: 20, sort: '-created_at' },
      expect.anything(),
    );
  });

  it('shows refund entry only when backend refund_eligible is true', async () => {
    const eligibleOrder: Order = {
      ...paidOrder,
      id: 'order-eligible',
      refund_eligible: true,
      refundable_cents: 5000,
    };
    const ineligibleOrder: Order = {
      ...paidOrder,
      id: 'order-ineligible',
      refund_eligible: false,
    };
    consumerMock.listOrders.mockResolvedValueOnce({
      items: [eligibleOrder, ineligibleOrder],
      total: 2,
      page: 1,
      page_size: 20,
    });
    renderOrders();
    expect(await screen.findByTestId('order-card-order-eligible')).toBeInTheDocument();
    const entry = screen.getByTestId('order-refund-entry-order-eligible');
    expect(entry).toBeInTheDocument();
    expect(entry.closest('a')).toHaveAttribute('href', '/orders/order-eligible');
    expect(screen.queryByTestId('order-refund-entry-order-ineligible')).not.toBeInTheDocument();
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
