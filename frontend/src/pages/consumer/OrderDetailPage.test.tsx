import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { Address, Order, Refund } from '@/api/types';
import { OrderDetailPage } from './OrderDetailPage';

vi.mock('@/api/consumer', () => ({
  consumerApi: {
    getOrder: vi.fn(),
    cancelOrder: vi.fn(),
    listAddresses: vi.fn(),
    updateOrderAddress: vi.fn(),
  },
}));

vi.mock('@/api/payments', () => ({
  paymentsApi: {
    payOrder: vi.fn(),
    triggerMockCallback: vi.fn(),
  },
}));

vi.mock('@/api/logistics', () => ({
  logisticsApi: {
    getOrderLogistics: vi.fn(),
    confirmReceipt: vi.fn(),
    createReview: vi.fn(),
  },
}));

vi.mock('@/api/refunds', () => ({
  refundsApi: {
    createRefundRequest: vi.fn(),
    cancelRefund: vi.fn(),
    submitReturnShipment: vi.fn(),
  },
}));

import { consumerApi } from '@/api/consumer';
import { paymentsApi } from '@/api/payments';
import { logisticsApi } from '@/api/logistics';

const consumerMock = vi.mocked(consumerApi);
const paymentsMock = vi.mocked(paymentsApi);
const logisticsMock = vi.mocked(logisticsApi);

const addresses: Address[] = [
  {
    id: 'addr-1',
    recipient: '张三',
    phone: '13800138000',
    province: '浙江省',
    city: '杭州市',
    district: '西湖区',
    detail: '文三路 1 号',
    is_default: true,
  },
];

const baseOrder: Order = {
  id: 'order-1',
  store_id: 'store-1',
  order_source: 'NORMAL',
  status: 'PENDING_PAYMENT',
  total_item_cents: 10000,
  discount_cents: 100,
  freight_cents: 500,
  payable_cents: 10400,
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
      spec_snapshot_json: { 颜色: '雾海蓝' },
      unit_price_cents: 5000,
      quantity: 2,
      line_amount_cents: 10000,
      paid_amount_cents: 10000,
    },
  ],
  payments: [],
  refunds: [],
  created_at: '2026-12-25T10:00:00',
};

function renderDetail(entry = '/orders/order-1') {
  return render(
    <MemoryRouter
      initialEntries={[entry]}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route path="/orders/:id" element={<OrderDetailPage />} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('OrderDetailPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    consumerMock.getOrder.mockResolvedValue(baseOrder);
    consumerMock.cancelOrder.mockResolvedValue({ ...baseOrder, status: 'CANCELLED' });
    consumerMock.listAddresses.mockResolvedValue({
      items: addresses,
      total: 1,
      page: 1,
      page_size: 100,
    });
    consumerMock.updateOrderAddress.mockResolvedValue({
      ...baseOrder,
      shipping_address_json: {
        recipient: '张三',
        phone: '13800138000',
        province: '浙江省',
        city: '杭州市',
        district: '西湖区',
        detail: '文三路 1 号',
      },
    });
    logisticsMock.getOrderLogistics.mockResolvedValue({
      id: 'logistics-1',
      order_id: 'order-1',
      tracking_no: 'TRACK-1',
      carrier: 'MOCK',
      status: 'DELIVERED',
      events: [],
    });
    logisticsMock.confirmReceipt.mockResolvedValue({
      ...baseOrder,
      status: 'COMPLETED',
      delivered_at: '2026-12-25T11:00:00',
      completed_at: '2026-12-25T11:01:00',
    });
    logisticsMock.createReview.mockResolvedValue({
      id: 'review-1',
      order_item_id: 'item-1',
      rating: 5,
    });
  });

  afterEach(() => cleanup());

  it('renders detail fields, backend amounts, real pay action and refund section without placeholder', async () => {
    renderDetail();
    expect(await screen.findByTestId('order-detail')).toBeInTheDocument();
    expect(screen.getByTestId('order-status')).toHaveTextContent('待支付');
    expect(screen.getByText('订单号：order-1')).toBeInTheDocument();
    expect(screen.getByText('星曜 X1 轻薄智能手机')).toBeInTheDocument();
    expect(screen.getByText('颜色：雾海蓝')).toBeInTheDocument();
    expect(screen.getAllByText('应付金额：¥104.00').length).toBeGreaterThan(0);
    expect(screen.getByText('浙江省 杭州市 西湖区 文三路 1 号')).toBeInTheDocument();
    expect(screen.getByTestId('payment-status-tag')).toHaveTextContent('尚未发起支付');
    expect(screen.getByTestId('pay-order-button')).toBeEnabled();
    expect(screen.queryByText(/支付功能待 T09 接入/)).not.toBeInTheDocument();
    expect(screen.getByTestId('order-refunds-section')).toHaveTextContent('暂无退款记录');
    expect(screen.queryByTestId('refund-placeholder')).not.toBeInTheDocument();
    expect(screen.queryByTestId('open-refund-request')).not.toBeInTheDocument();
    expect(consumerMock.listAddresses).not.toHaveBeenCalled();
  });

  it('renders backend-driven refund entry and refund records in order detail', async () => {
    const refund: Refund = {
      id: 'refund-1',
      order_id: 'order-1',
      refund_type: 'RETURN_REFUND',
      status: 'AWAITING_RETURN',
      reason_code: 'QUALITY_ISSUE',
      amount_cents: 10400,
      item_refund_cents: 10000,
      freight_refund_cents: 400,
      return_order: {
        id: 'return-1',
        refund_id: 'refund-1',
        status: 'CREATED',
        tracking_no: null,
      },
      created_at: '2026-12-25T11:00:00',
    };
    consumerMock.getOrder.mockResolvedValueOnce({
      ...baseOrder,
      status: 'PAID',
      refund_eligible: true,
      refundable_cents: 10400,
      refundable_items: [{ order_item_id: 'item-1', quantity: 2, refundable_cents: 10400 }],
      refunds: [refund],
    });
    renderDetail();
    expect(await screen.findByTestId('order-detail')).toBeInTheDocument();
    expect(screen.getByTestId('open-refund-request')).toBeInTheDocument();
    expect(screen.getByText(/可退金额上限：¥104.00/)).toBeInTheDocument();
    const card = screen.getByTestId('refund-card-refund-1');
    expect(card).toHaveTextContent('待退货');
    expect(card).toHaveTextContent('退货退款');
    expect(card).toHaveTextContent('退货物流单号：暂无');
    expect(screen.getByTestId('cancel-refund-refund-1')).toBeInTheDocument();
    expect(screen.getByTestId('submit-return-shipment-refund-1')).toBeInTheDocument();

    fireEvent.click(screen.getByTestId('open-refund-request'));
    expect(await screen.findByTestId('refund-request-modal')).toBeInTheDocument();
  });

  it('pays and completes mock success callback then refreshes detail to PAID without exposing secrets', async () => {
    const pendingOrder: Order = {
      ...baseOrder,
      payment_deadline_at: '2999-01-01T00:00:00Z',
      latest_payment: {
        id: 'payment-1',
        order_id: 'order-1',
        amount_cents: 10400,
        attempt_no: 1,
        status: 'PENDING',
        channel: 'MOCK',
        paid_at: null,
        mock_payment: { available: true, provider: 'mock', outcomes: ['SUCCESS', 'FAILED'] },
      },
    };
    const paidOrder: Order = {
      ...pendingOrder,
      status: 'PAID',
      paid_at: '2026-12-25T10:05:00',
      latest_payment: {
        ...pendingOrder.latest_payment!,
        status: 'SUCCEEDED',
        paid_at: '2026-12-25T10:05:00',
      },
      payments: [
        {
          id: 'payment-1',
          order_id: 'order-1',
          amount_cents: 10400,
          attempt_no: 1,
          status: 'SUCCEEDED',
          channel: 'MOCK',
          paid_at: '2026-12-25T10:05:00',
          external_payment_no: 'EXT-SECRET',
          callback_id: 'CB-SECRET',
          mock_payment: null,
        },
      ],
    };
    consumerMock.getOrder
      .mockResolvedValueOnce({ ...baseOrder, payment_deadline_at: '2999-01-01T00:00:00Z' })
      .mockResolvedValueOnce(pendingOrder)
      .mockResolvedValueOnce(paidOrder);
    paymentsMock.payOrder.mockResolvedValueOnce({
      id: 'payment-1',
      order_id: 'order-1',
      amount_cents: 10400,
      attempt_no: 1,
      status: 'PENDING',
      channel: 'MOCK',
      mock_payment: { available: true, provider: 'mock', outcomes: ['SUCCESS', 'FAILED'] },
    });
    paymentsMock.triggerMockCallback.mockResolvedValueOnce({
      callback_id: 'CB-SECRET',
      order_id: 'order-1',
      payment_id: 'payment-1',
      attempt_no: 1,
      payment_status: 'SUCCEEDED',
      order_status: 'PAID',
      outcome: 'PROCESSED',
    });

    renderDetail();
    await screen.findByTestId('order-detail');
    fireEvent.click(screen.getByTestId('pay-order-button'));
    await waitFor(() => expect(paymentsMock.payOrder).toHaveBeenCalledTimes(1));
    expect(paymentsMock.payOrder.mock.calls[0][0]).toBe('order-1');
    expect(paymentsMock.payOrder.mock.calls[0][1][14]).toBe('7');

    expect(await screen.findByTestId('mock-pay-success')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('mock-pay-success'));
    await waitFor(() => expect(paymentsMock.triggerMockCallback).toHaveBeenCalledTimes(1));
    expect(paymentsMock.triggerMockCallback.mock.calls[0].slice(0, 2)).toEqual([
      'order-1',
      'SUCCESS',
    ]);

    await waitFor(() => expect(screen.getByTestId('order-status')).toHaveTextContent('已支付'));
    expect(screen.queryByTestId('pay-order-button')).not.toBeInTheDocument();
    expect(screen.queryByTestId('mock-pay-success')).not.toBeInTheDocument();
    expect(screen.queryByTestId('mock-pay-failed')).not.toBeInTheDocument();
    expect(screen.getByTestId('payment-status-tag')).toHaveTextContent('支付成功');
    expect(document.body.textContent).not.toContain('EXT-SECRET');
    expect(document.body.textContent).not.toContain('CB-SECRET');
    expect(consumerMock.getOrder).toHaveBeenCalledTimes(3);
  });

  it('cancels a pending order with confirmation and refreshes detail', async () => {
    renderDetail();
    await screen.findByTestId('order-detail');
    fireEvent.click(screen.getByTestId('cancel-order-order-1'));
    fireEvent.click(await screen.findByRole('button', { name: '确认取消' }));
    await waitFor(() => expect(consumerMock.cancelOrder).toHaveBeenCalledTimes(1));
    const [orderId, body, key] = consumerMock.cancelOrder.mock.calls[0];
    expect(orderId).toBe('order-1');
    expect(body).toEqual({});
    expect(key[14]).toBe('7');
    await waitFor(() => expect(consumerMock.getOrder).toHaveBeenCalledTimes(2));
  });

  it('updates address only for pre-shipment orders and handles 409 errors gracefully', async () => {
    renderDetail();
    await screen.findByTestId('order-detail');
    fireEvent.click(screen.getByTestId('edit-order-address'));
    expect(await screen.findByTestId('order-address-select')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('order-address-submit'));
    await waitFor(() =>
      expect(consumerMock.updateOrderAddress).toHaveBeenCalledWith('order-1', 'addr-1'),
    );
    await waitFor(() => expect(consumerMock.getOrder).toHaveBeenCalledTimes(2));

    consumerMock.updateOrderAddress.mockRejectedValueOnce(
      new ApiError({ code: 'ADDRESS_NOT_CHANGEABLE', httpStatus: 409 }),
    );
    fireEvent.click(screen.getByTestId('edit-order-address'));
    expect(await screen.findByTestId('order-address-select')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('order-address-submit'));
    expect(await screen.findByTestId('order-address-error')).toBeInTheDocument();
  });

  it('hides cancel/address actions for shipped or cancelled orders', async () => {
    consumerMock.getOrder.mockResolvedValueOnce({ ...baseOrder, status: 'SHIPPED' });
    renderDetail();
    await screen.findByTestId('order-detail');
    expect(screen.queryByTestId('cancel-order-order-1')).not.toBeInTheDocument();
    expect(screen.queryByTestId('edit-order-address')).not.toBeInTheDocument();
    expect(screen.getByTestId('confirm-receipt-button')).toBeInTheDocument();
  });

  it('confirms receipt from a SHIPPED/DELIVERED order, refreshes to COMPLETED and exposes review entry', async () => {
    consumerMock.getOrder
      .mockResolvedValueOnce({ ...baseOrder, status: 'DELIVERED' })
      .mockResolvedValueOnce({ ...baseOrder, status: 'COMPLETED', reviews: [] });
    renderDetail();
    await screen.findByTestId('order-detail');
    expect(screen.getByTestId('confirm-receipt-button')).toBeInTheDocument();
    expect(screen.queryByTestId('open-review-item-1')).not.toBeInTheDocument();

    fireEvent.click(screen.getByTestId('confirm-receipt-button'));
    fireEvent.click(await screen.findByRole('button', { name: /^确\s*认$/ }));
    await waitFor(() => expect(logisticsMock.confirmReceipt).toHaveBeenCalledTimes(1));
    expect(logisticsMock.confirmReceipt.mock.calls[0][0]).toBe('order-1');
    expect(logisticsMock.confirmReceipt.mock.calls[0][1][14]).toBe('7');
    await waitFor(() => expect(screen.getByTestId('order-status')).toHaveTextContent('已完成'));
    expect(screen.queryByTestId('confirm-receipt-button')).not.toBeInTheDocument();
    expect(screen.getByTestId('open-review-item-1')).toBeInTheDocument();
  });

  it('shows not-found and recoverable errors for invalid or failed detail requests', async () => {
    consumerMock.getOrder.mockRejectedValueOnce(
      new ApiError({ code: 'NOT_FOUND', httpStatus: 404 }),
    );
    const first = renderDetail();
    expect(await screen.findByText('订单不存在')).toBeInTheDocument();
    first.unmount();

    consumerMock.getOrder
      .mockRejectedValueOnce(new ApiError({ code: 'INTERNAL_ERROR', httpStatus: 500 }))
      .mockResolvedValue(baseOrder);
    renderDetail();
    expect(await screen.findByText('订单详情加载失败')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(await screen.findByTestId('order-detail')).toBeInTheDocument();
  });
});
