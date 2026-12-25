import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { Order, Refund, ReturnOrder } from '@/api/types';
import { OrderRefundsSection } from './OrderRefundsSection';

vi.mock('@/api/refunds', () => ({
  refundsApi: {
    createRefundRequest: vi.fn(),
    cancelRefund: vi.fn(),
    submitReturnShipment: vi.fn(),
  },
}));

import { refundsApi } from '@/api/refunds';

const refundsMock = vi.mocked(refundsApi);

function makeReturnOrder(status: ReturnOrder['status']): ReturnOrder {
  return {
    id: 'return-1',
    refund_id: 'refund-1',
    status,
    tracking_no: status === 'CREATED' ? null : 'RET-OLD',
  };
}

const baseOrder: Order = {
  id: 'order-1',
  store_id: 'store-1',
  order_source: 'NORMAL',
  status: 'PAID',
  payable_cents: 20000,
  refund_eligible: true,
  refundable_cents: 20000,
  refundable_items: [
    { order_item_id: 'item-1', quantity: 2, refundable_cents: 10000 },
    { order_item_id: 'item-2', quantity: 1, refundable_cents: 10000 },
  ],
  items: [
    {
      id: 'item-1',
      sku_id: 'sku-1',
      title_snapshot: '商品一',
      spec_snapshot_json: { 颜色: '蓝' },
      unit_price_cents: 5000,
      quantity: 2,
      line_amount_cents: 10000,
      paid_amount_cents: 10000,
    },
    {
      id: 'item-2',
      sku_id: 'sku-2',
      title_snapshot: '商品二',
      spec_snapshot_json: { 颜色: '黑' },
      unit_price_cents: 10000,
      quantity: 1,
      line_amount_cents: 10000,
      paid_amount_cents: 10000,
    },
  ],
  refunds: [],
  created_at: '2026-12-25T10:00:00',
};

const pendingRefund: Refund = {
  id: 'refund-a',
  order_id: 'order-1',
  refund_type: 'REFUND_ONLY',
  status: 'PENDING_APPROVAL',
  reason_code: 'OTHER',
  reason_text: '不想要了',
  amount_cents: 10000,
  item_refund_cents: 9500,
  freight_refund_cents: 500,
  items: [
    {
      order_item_id: 'item-1',
      quantity: 1,
      amount_cents: 9500,
      title: '商品一',
      spec_json: { 颜色: '蓝' },
    },
  ],
  payment_refund_no: 'INTERNAL-PAYMENT-REFUND-NO',
  external_refund_no: 'INTERNAL-EXTERNAL-REFUND-NO',
  created_at: '2026-12-25T11:00:00',
};

describe('OrderRefundsSection', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    refundsMock.createRefundRequest.mockResolvedValue({ ...pendingRefund, status: 'PENDING_APPROVAL' });
    refundsMock.cancelRefund.mockResolvedValue({ ...pendingRefund, status: 'CANCELLED' });
    refundsMock.submitReturnShipment.mockResolvedValue({
      ...makeReturnOrder('IN_TRANSIT'),
      id: 'return-new',
      refund_id: 'refund-b',
    });
  });

  afterEach(() => cleanup());

  it('shows refund records with safe fields, no internal refund numbers, and only backend-driven entry', () => {
    const order: Order = {
      ...baseOrder,
      refund_eligible: false,
      refunds: [pendingRefund],
    };
    render(<OrderRefundsSection order={order} onChanged={vi.fn()} />);

    expect(screen.getByTestId('order-refunds-section')).toBeInTheDocument();
    expect(screen.queryByTestId('open-refund-request')).not.toBeInTheDocument();
    const card = screen.getByTestId('refund-card-refund-a');
    expect(card).toHaveTextContent('待审批');
    expect(card).toHaveTextContent('仅退款');
    expect(card).toHaveTextContent('退款金额：¥100.00');
    expect(card).toHaveTextContent('退款原因：其他');
    expect(card).toHaveTextContent('补充说明：不想要了');
    expect(card).toHaveTextContent('商品退款：¥95.00');
    expect(card).toHaveTextContent('运费退款：¥5.00');
    expect(card).toHaveTextContent('商品一');
    expect(card).toHaveTextContent('颜色：蓝');
    expect(screen.getByTestId('cancel-refund-refund-a')).toBeInTheDocument();
    expect(document.body.textContent).not.toContain('INTERNAL-PAYMENT-REFUND-NO');
    expect(document.body.textContent).not.toContain('INTERNAL-EXTERNAL-REFUND-NO');
  });

  it('shows return information and enforces consumer state matrix for actions', () => {
    const created: Refund = {
      id: 'refund-b',
      order_id: 'order-1',
      refund_type: 'RETURN_REFUND',
      status: 'AWAITING_RETURN',
      amount_cents: 10000,
      return_order: makeReturnOrder('CREATED'),
    };
    const inTransit: Refund = {
      ...created,
      id: 'refund-c',
      return_order: makeReturnOrder('IN_TRANSIT'),
    };
    const inspecting: Refund = {
      ...created,
      id: 'refund-d',
      status: 'INSPECTING',
      return_order: {
        ...makeReturnOrder('INSPECTING'),
        tracking_no: 'RET-NEW',
        inspection_result: null,
      },
    };
    const succeeded: Refund = {
      ...created,
      id: 'refund-e',
      status: 'SUCCEEDED',
      return_order: { ...makeReturnOrder('PASSED'), inspection_result: 'PASS', notes: '外观正常' },
      completed_at: '2026-12-26T10:00:00',
    };
    render(
      <OrderRefundsSection
        order={{ ...baseOrder, refund_eligible: true, refunds: [created, inTransit, inspecting, succeeded] }}
        onChanged={vi.fn()}
      />,
    );

    expect(screen.getByTestId('open-refund-request')).toBeInTheDocument();
    expect(screen.getByText(/可退金额上限：¥200.00/)).toBeInTheDocument();
    expect(screen.getByTestId('cancel-refund-refund-b')).toBeInTheDocument();
    expect(screen.getByTestId('submit-return-shipment-refund-b')).toBeInTheDocument();
    expect(screen.getByTestId('refund-return-order-refund-b')).toHaveTextContent('待退货');
    expect(screen.getByTestId('refund-return-order-refund-c')).toHaveTextContent('退货运输中');
    expect(screen.getByTestId('refund-return-order-refund-c')).toHaveTextContent('RET-OLD');
    expect(screen.queryByTestId('refund-actions-refund-c')).not.toBeInTheDocument();
    expect(screen.queryByTestId('refund-actions-refund-d')).not.toBeInTheDocument();
    expect(screen.queryByTestId('refund-actions-refund-e')).not.toBeInTheDocument();
    expect(screen.getByTestId('refund-return-order-refund-e')).toHaveTextContent('质检通过');
    expect(screen.getByTestId('refund-return-order-refund-e')).toHaveTextContent('质检备注：外观正常');
  });

  it('validates and submits refund request with backend items, idempotency key reuse and refresh', async () => {
    const onChanged = vi.fn();
    refundsMock.createRefundRequest
      .mockRejectedValueOnce(new ApiError({ code: 'REFUND_STATE_CONFLICT', httpStatus: 409 }))
      .mockResolvedValueOnce({ ...pendingRefund, id: 'refund-created' });
    render(<OrderRefundsSection order={baseOrder} onChanged={onChanged} />);

    fireEvent.click(screen.getByTestId('open-refund-request'));
    expect(await screen.findByTestId('refund-request-modal')).toBeInTheDocument();
    expect(screen.getByText(/当前可退金额上限：¥200.00/)).toBeInTheDocument();
    const itemOne = screen.getByRole('checkbox', { name: '选择商品 item-1' });
    const itemTwo = screen.getByRole('checkbox', { name: '选择商品 item-2' });
    expect(itemOne).toBeChecked();
    expect(itemOne).toBeDisabled();
    expect(itemTwo).toBeChecked();
    expect(itemTwo).toBeDisabled();

    fireEvent.click(screen.getByTestId('refund-request-submit'));
    expect(await screen.findByTestId('refund-request-validation-error')).toHaveTextContent(
      '请选择退款原因',
    );
    expect(refundsMock.createRefundRequest).not.toHaveBeenCalled();

    fireEvent.mouseDown(screen.getByRole('combobox', { name: '退款原因' }));
    fireEvent.click(await screen.findByText('质量问题'));
    fireEvent.change(screen.getByTestId('refund-reason-text'), {
      target: { value: '  有瑕疵  ' },
    });
    fireEvent.click(screen.getByTestId('refund-request-submit'));
    fireEvent.click(screen.getByTestId('refund-request-submit'));

    await waitFor(() => expect(refundsMock.createRefundRequest).toHaveBeenCalledTimes(1));
    const [orderId, body, key] = refundsMock.createRefundRequest.mock.calls[0];
    expect(orderId).toBe('order-1');
    expect(body).toEqual({
      refund_type: 'REFUND_ONLY',
      items: [{ order_item_id: 'item-1' }, { order_item_id: 'item-2' }],
      reason_code: 'QUALITY_ISSUE',
      reason_text: '有瑕疵',
    });
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(key[14]).toBe('7');

    expect(await screen.findByTestId('refund-request-error')).toHaveTextContent('退款单当前状态');
    expect(onChanged).not.toHaveBeenCalled();

    fireEvent.click(screen.getByTestId('refund-request-submit'));
    await waitFor(() => expect(refundsMock.createRefundRequest).toHaveBeenCalledTimes(2));
    expect(refundsMock.createRefundRequest.mock.calls[1][2]).toBe(key);
    await waitFor(() => expect(onChanged).toHaveBeenCalledTimes(1));
    expect(screen.queryByTestId('refund-request-modal')).not.toBeInTheDocument();
  });

  it('supports RETURN_REFUND item subset selection', async () => {
    const onChanged = vi.fn();
    const shippedOrder: Order = { ...baseOrder, status: 'SHIPPED', refund_window_ends_at: '2027-01-05T10:00:00' };
    render(<OrderRefundsSection order={shippedOrder} onChanged={onChanged} />);
    fireEvent.click(screen.getByTestId('open-refund-request'));
    expect(await screen.findByTestId('refund-request-modal')).toBeInTheDocument();
    expect(screen.getByText('已选择：退货退款')).toBeInTheDocument();
    expect(screen.getByText(/退货申请截止时间：2027-01-05/)).toBeInTheDocument();

    const itemTwo = screen.getByRole('checkbox', { name: '选择商品 item-2' });
    expect(itemTwo).toBeEnabled();
    fireEvent.click(itemTwo);
    expect(itemTwo).not.toBeChecked();
    fireEvent.mouseDown(screen.getByRole('combobox', { name: '退款原因' }));
    fireEvent.click(await screen.findByText('买家原因'));
    fireEvent.click(screen.getByTestId('refund-request-submit'));

    await waitFor(() => expect(refundsMock.createRefundRequest).toHaveBeenCalledTimes(1));
    expect(refundsMock.createRefundRequest.mock.calls[0][1]).toEqual({
      refund_type: 'RETURN_REFUND',
      items: [{ order_item_id: 'item-1' }],
      reason_code: 'BUYER_REMORSE',
    });
    expect(refundsMock.createRefundRequest.mock.calls[0][2][14]).toBe('7');
    await waitFor(() => expect(onChanged).toHaveBeenCalledTimes(1));
  });

  it('cancels refunds and submits return tracking with validation, idempotency keys and refresh', async () => {
    const onChanged = vi.fn();
    const awaitingRefund: Refund = {
      id: 'refund-b',
      order_id: 'order-1',
      refund_type: 'RETURN_REFUND',
      status: 'AWAITING_RETURN',
      amount_cents: 10000,
      return_order: makeReturnOrder('CREATED'),
    };
    render(
      <OrderRefundsSection
        order={{ ...baseOrder, refunds: [pendingRefund, awaitingRefund] }}
        onChanged={onChanged}
      />,
    );

    fireEvent.click(screen.getByTestId('cancel-refund-refund-a'));
    fireEvent.click(await screen.findByRole('button', { name: '确认取消' }));
    await waitFor(() => expect(refundsMock.cancelRefund).toHaveBeenCalledTimes(1));
    expect(refundsMock.cancelRefund.mock.calls[0][0]).toBe('refund-a');
    expect(refundsMock.cancelRefund.mock.calls[0][1][14]).toBe('7');
    await waitFor(() => expect(onChanged).toHaveBeenCalledTimes(1));

    fireEvent.click(screen.getByTestId('submit-return-shipment-refund-b'));
    expect(await screen.findByTestId('return-shipment-modal')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('return-shipment-submit'));
    expect(await screen.findByTestId('return-shipment-validation-error')).toHaveTextContent(
      '请填写退货物流单号',
    );
    expect(refundsMock.submitReturnShipment).not.toHaveBeenCalled();

    fireEvent.change(screen.getByTestId('return-tracking-no'), {
      target: { value: '  RET-123  ' },
    });
    fireEvent.click(screen.getByTestId('return-shipment-submit'));
    fireEvent.click(screen.getByTestId('return-shipment-submit'));
    await waitFor(() => expect(refundsMock.submitReturnShipment).toHaveBeenCalledTimes(1));
    const [refundId, body, key] = refundsMock.submitReturnShipment.mock.calls[0];
    expect(refundId).toBe('refund-b');
    expect(body).toEqual({ tracking_no: 'RET-123' });
    expect(key[14]).toBe('7');
    await waitFor(() => expect(onChanged).toHaveBeenCalledTimes(2));
    expect(screen.queryByTestId('return-shipment-modal')).not.toBeInTheDocument();
  });
});
