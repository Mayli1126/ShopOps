import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { Address, Order } from '@/api/types';
import { OrderDetailPage } from './OrderDetailPage';

vi.mock('@/api/consumer', () => ({
  consumerApi: {
    getOrder: vi.fn(),
    cancelOrder: vi.fn(),
    listAddresses: vi.fn(),
    updateOrderAddress: vi.fn(),
  },
}));

import { consumerApi } from '@/api/consumer';

const consumerMock = vi.mocked(consumerApi);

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
  });

  afterEach(() => cleanup());

  it('renders detail fields, backend amounts and payment/refund placeholders without fake success', async () => {
    renderDetail();
    expect(await screen.findByTestId('order-detail')).toBeInTheDocument();
    expect(screen.getByTestId('order-status')).toHaveTextContent('待支付');
    expect(screen.getByText('订单号：order-1')).toBeInTheDocument();
    expect(screen.getByText('星曜 X1 轻薄智能手机')).toBeInTheDocument();
    expect(screen.getByText('颜色：雾海蓝')).toBeInTheDocument();
    expect(screen.getByText('应付金额：¥104.00')).toBeInTheDocument();
    expect(screen.getByText('浙江省 杭州市 西湖区 文三路 1 号')).toBeInTheDocument();
    expect(screen.getByText(/支付功能待 T09 接入/)).toBeInTheDocument();
    expect(screen.getByText(/退款功能待 T12 接入/)).toBeInTheDocument();
    expect(screen.getByTestId('pay-placeholder')).toBeDisabled();
    expect(screen.getByTestId('refund-placeholder')).toBeDisabled();
    expect(consumerMock.listAddresses).not.toHaveBeenCalled();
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
