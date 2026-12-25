import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { Refund, ReturnOrder } from '@/api/types';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import type { StoreRole } from '@/types';
import { OpsRefundDetailPage } from './OpsRefundDetailPage';

vi.mock('@/api/refunds', () => ({
  refundsApi: {
    getOpsRefund: vi.fn(),
    receiveOpsReturn: vi.fn(),
    inspectOpsReturn: vi.fn(),
    manualCloseOpsRefund: vi.fn(),
  },
}));

import { refundsApi } from '@/api/refunds';

const refundsMock = vi.mocked(refundsApi);

function makeReturnOrder(status: ReturnOrder['status']): ReturnOrder {
  return {
    id: 'return-1',
    refund_id: 'refund-1',
    order_id: 'order-1',
    status,
    tracking_no: status === 'CREATED' ? null : 'RET-1',
    created_at: '2026-12-25T11:00:00',
  };
}

const baseRefund: Refund = {
  id: 'refund-1',
  order_id: 'order-1',
  refund_type: 'RETURN_REFUND',
  status: 'AWAITING_RETURN',
  reason_code: 'QUALITY_ISSUE',
  reason_text: '有瑕疵',
  amount_cents: 10400,
  item_refund_cents: 10000,
  freight_refund_cents: 400,
  approval_id: 'approval-1',
  requester_user_id: 'user-1',
  items: [
    {
      order_item_id: 'item-1',
      quantity: 1,
      amount_cents: 10000,
      product_id: 'product-1',
      sku_id: 'sku-1',
      title: '星曜 X1 轻薄智能手机',
      spec_json: { 颜色: '蓝' },
    },
  ],
  return_order: makeReturnOrder('CREATED'),
  payment_refund_no: 'INTERNAL-PAYMENT-REFUND-NO',
  external_refund_no: 'INTERNAL-EXTERNAL-REFUND-NO',
  created_at: '2026-12-25T11:00:00',
  updated_at: '2026-12-25T11:05:00',
};

const inspectingRefund: Refund = {
  ...baseRefund,
  status: 'INSPECTING',
  return_order: {
    ...makeReturnOrder('INSPECTING'),
    received_at: '2026-12-26T09:00:00',
  },
};

const refundingRefund: Refund = {
  ...baseRefund,
  status: 'REFUNDING',
  approval_id: null,
  return_order: {
    ...makeReturnOrder('PASSED'),
    tracking_no: 'RET-1',
    shipped_at: '2026-12-26T08:00:00',
    received_at: '2026-12-26T09:00:00',
    inspection_result: 'PASS',
    inspected_at: '2026-12-26T10:00:00',
    notes: '外观正常',
  },
};

const succeededRefund: Refund = {
  ...refundingRefund,
  status: 'SUCCEEDED',
  completed_at: '2026-12-26T11:00:00',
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
      initialEntries={['/ops/refunds/refund-1']}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route path="/ops/refunds/:id" element={<OpsRefundDetailPage />} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('OpsRefundDetailPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    resetAuthStoreForTests();
    setActor('STORE_ADMIN');
    refundsMock.getOpsRefund.mockResolvedValue(baseRefund);
    refundsMock.receiveOpsReturn.mockResolvedValue({
      ...makeReturnOrder('INSPECTING'),
      received_at: '2026-12-26T09:00:00',
    });
    refundsMock.inspectOpsReturn.mockResolvedValue(refundingRefund);
    refundsMock.manualCloseOpsRefund.mockResolvedValue(succeededRefund);
  });

  afterEach(() => {
    cleanup();
    resetAuthStoreForTests();
  });

  it('renders refund details, hides internal fields and links approval only when approval_id exists', async () => {
    renderDetail();
    expect(await screen.findByTestId('ops-refund-detail')).toBeInTheDocument();
    expect(screen.getByTestId('ops-refund-detail-status')).toHaveTextContent('待退货');
    expect(screen.getByText('退货退款')).toBeInTheDocument();
    expect(screen.getByText('退款原因：质量问题')).toBeInTheDocument();
    expect(screen.getByText('补充说明：有瑕疵')).toBeInTheDocument();
    expect(screen.getByText('退款金额：¥104.00')).toBeInTheDocument();
    expect(screen.getByText('商品退款：¥100.00')).toBeInTheDocument();
    expect(screen.getByText('运费退款：¥4.00')).toBeInTheDocument();
    expect(screen.getByText('星曜 X1 轻薄智能手机')).toBeInTheDocument();
    expect(screen.getByText('颜色：蓝')).toBeInTheDocument();
    expect(screen.getByTestId('return-order-status')).toHaveTextContent('待退货');
    expect(screen.getByTestId('ops-refund-return-order')).toHaveTextContent('退货物流单号：暂无');
    expect(screen.getByTestId('refund-approval-link')).toHaveAttribute(
      'href',
      '/ops/approvals/approval-1',
    );
    expect(screen.getByTestId('return-received-refund-1')).toBeInTheDocument();
    expect(screen.queryByTestId('open-inspection')).not.toBeInTheDocument();
    expect(screen.queryByTestId('open-manual-close')).not.toBeInTheDocument();
    expect(document.body.textContent).not.toContain('INTERNAL-PAYMENT-REFUND-NO');
    expect(document.body.textContent).not.toContain('INTERNAL-EXTERNAL-REFUND-NO');
    expect(document.body.textContent).not.toContain('/api/ops/actions');
  });

  it('CS can mark return received with idempotency, refresh authoritative state and then stays read-only', async () => {
    setActor('CS');
    refundsMock.getOpsRefund
      .mockResolvedValueOnce(baseRefund)
      .mockResolvedValueOnce(inspectingRefund);
    renderDetail();
    await screen.findByTestId('ops-refund-detail');
    const button = screen.getByTestId('return-received-refund-1');
    expect(button).toBeEnabled();
    fireEvent.click(button);
    fireEvent.click(button);
    await waitFor(() => expect(refundsMock.receiveOpsReturn).toHaveBeenCalledTimes(1));
    const [refundId, key] = refundsMock.receiveOpsReturn.mock.calls[0];
    expect(refundId).toBe('refund-1');
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(key[14]).toBe('7');
    await waitFor(() => expect(refundsMock.getOpsRefund).toHaveBeenCalledTimes(2));
    await waitFor(() =>
      expect(screen.getByTestId('ops-refund-detail-status')).toHaveTextContent('质检中'),
    );
    expect(screen.getByTestId('ops-refund-action-notice')).toHaveTextContent('已标记收到退货');
    expect(screen.getByTestId('return-order-status')).toHaveTextContent('质检中');
    expect(screen.queryByTestId('return-received-refund-1')).not.toBeInTheDocument();
    expect(screen.queryByTestId('open-inspection')).not.toBeInTheDocument();
    expect(screen.queryByTestId('open-manual-close')).not.toBeInTheDocument();
    expect(screen.getByText('只读')).toBeInTheDocument();
  });

  it('enforces D24 role/status matrix for inspection and manual close', async () => {
    setActor('STORE_ADMIN');
    refundsMock.getOpsRefund.mockResolvedValueOnce(inspectingRefund);
    const first = renderDetail();
    expect(await screen.findByTestId('open-inspection')).toBeInTheDocument();
    expect(screen.queryByTestId('return-received-refund-1')).not.toBeInTheDocument();
    expect(screen.queryByTestId('open-manual-close')).not.toBeInTheDocument();
    first.unmount();

    setActor('OPS');
    refundsMock.getOpsRefund.mockResolvedValueOnce(inspectingRefund);
    const second = renderDetail();
    expect(await screen.findByTestId('open-inspection')).toBeInTheDocument();
    second.unmount();

    setActor('CS');
    refundsMock.getOpsRefund.mockResolvedValueOnce(inspectingRefund);
    const third = renderDetail();
    await screen.findByTestId('ops-refund-detail');
    expect(screen.queryByTestId('open-inspection')).not.toBeInTheDocument();
    expect(screen.queryByTestId('open-manual-close')).not.toBeInTheDocument();
    expect(screen.getByText('只读')).toBeInTheDocument();
    third.unmount();

    setActor('APPROVER');
    refundsMock.getOpsRefund.mockResolvedValueOnce(inspectingRefund);
    const fourth = renderDetail();
    await screen.findByTestId('ops-refund-detail');
    expect(screen.queryByTestId('open-inspection')).not.toBeInTheDocument();
    expect(screen.queryByTestId('open-manual-close')).not.toBeInTheDocument();
    fourth.unmount();

    setActor('APPROVER');
    refundsMock.getOpsRefund.mockResolvedValueOnce(refundingRefund);
    const fifth = renderDetail();
    expect(await screen.findByTestId('open-manual-close')).toBeInTheDocument();
    expect(screen.queryByTestId('open-inspection')).not.toBeInTheDocument();
    expect(screen.queryByTestId('refund-approval-link')).not.toBeInTheDocument();
    fifth.unmount();

    setActor('CS');
    refundsMock.getOpsRefund.mockResolvedValueOnce(refundingRefund);
    const sixth = renderDetail();
    await screen.findByTestId('ops-refund-detail');
    expect(screen.queryByTestId('open-manual-close')).not.toBeInTheDocument();
    expect(screen.getByText('只读')).toBeInTheDocument();
    sixth.unmount();

    setActor('STORE_ADMIN', 'PLATFORM_ADMIN');
    refundsMock.getOpsRefund.mockClear();
    renderDetail();
    expect(await screen.findByText('平台管理员不进入退款管理')).toBeInTheDocument();
    expect(refundsMock.getOpsRefund).not.toHaveBeenCalled();
  });

  it('validates and submits inspection, reuses key on conflict retry and refreshes after success', async () => {
    setActor('OPS');
    refundsMock.getOpsRefund
      .mockResolvedValueOnce(inspectingRefund)
      .mockResolvedValueOnce(refundingRefund);
    refundsMock.inspectOpsReturn
      .mockRejectedValueOnce(new ApiError({ code: 'REFUND_STATE_CONFLICT', httpStatus: 409 }))
      .mockResolvedValueOnce(refundingRefund);
    renderDetail();
    await screen.findByTestId('open-inspection');
    fireEvent.click(screen.getByTestId('open-inspection'));
    expect(await screen.findByTestId('inspection-modal')).toBeInTheDocument();

    fireEvent.click(screen.getByTestId('inspection-submit'));
    expect(await screen.findByTestId('inspection-validation-error')).toHaveTextContent(
      '请填写质检备注',
    );
    fireEvent.change(screen.getByTestId('inspection-notes'), {
      target: { value: '  包装破损  ' },
    });
    fireEvent.change(screen.getByTestId('inspection-evidence'), {
      target: { value: '[]' },
    });
    fireEvent.click(screen.getByTestId('inspection-submit'));
    expect(await screen.findByTestId('inspection-validation-error')).toHaveTextContent(
      '证据必须是 JSON 对象',
    );
    expect(refundsMock.inspectOpsReturn).not.toHaveBeenCalled();

    fireEvent.change(screen.getByTestId('inspection-evidence'), {
      target: { value: '{"photos":["/seed/placeholders/digital_phone.svg"]}' },
    });
    fireEvent.click(screen.getByLabelText('质检不通过'));
    fireEvent.click(screen.getByTestId('inspection-submit'));
    fireEvent.click(screen.getByTestId('inspection-submit'));
    await waitFor(() => expect(refundsMock.inspectOpsReturn).toHaveBeenCalledTimes(1));
    const [refundId, body, key] = refundsMock.inspectOpsReturn.mock.calls[0];
    expect(refundId).toBe('refund-1');
    expect(body).toEqual({
      result: 'FAIL',
      notes: '包装破损',
      evidence: { photos: ['/seed/placeholders/digital_phone.svg'] },
    });
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(key[14]).toBe('7');

    expect(await screen.findByTestId('inspection-error')).toHaveTextContent('退款单当前状态');
    expect(screen.getByTestId('inspection-modal')).toBeInTheDocument();
    expect(refundsMock.getOpsRefund).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByTestId('inspection-submit'));
    await waitFor(() => expect(refundsMock.inspectOpsReturn).toHaveBeenCalledTimes(2));
    expect(refundsMock.inspectOpsReturn.mock.calls[1][2]).toBe(key);
    await waitFor(() => expect(refundsMock.getOpsRefund).toHaveBeenCalledTimes(2));
    await waitFor(() =>
      expect(screen.getByTestId('ops-refund-detail-status')).toHaveTextContent('退款处理中'),
    );
    expect(screen.getByTestId('ops-refund-action-notice')).toHaveTextContent('质检结果已提交');
    expect(screen.queryByTestId('inspection-modal')).not.toBeInTheDocument();
    expect(screen.getByTestId('return-order-status')).toHaveTextContent('质检通过');
  });

  it('validates and submits manual close with idempotency and refresh', async () => {
    setActor('APPROVER');
    refundsMock.getOpsRefund
      .mockResolvedValueOnce(refundingRefund)
      .mockResolvedValueOnce(succeededRefund);
    renderDetail();
    await screen.findByTestId('open-manual-close');
    fireEvent.click(screen.getByTestId('open-manual-close'));
    expect(await screen.findByTestId('manual-close-modal')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('manual-close-submit'));
    expect(await screen.findByTestId('manual-close-validation-error')).toHaveTextContent(
      '请填写手工关闭原因',
    );
    fireEvent.change(screen.getByTestId('manual-close-reason'), {
      target: { value: 'x'.repeat(513) },
    });
    fireEvent.click(screen.getByTestId('manual-close-submit'));
    expect(await screen.findByTestId('manual-close-validation-error')).toHaveTextContent(
      '不能超过 512 个字符',
    );
    expect(refundsMock.manualCloseOpsRefund).not.toHaveBeenCalled();

    fireEvent.change(screen.getByTestId('manual-close-reason'), {
      target: { value: '  渠道异常，人工关闭  ' },
    });
    fireEvent.click(screen.getByTestId('manual-close-submit'));
    fireEvent.click(screen.getByTestId('manual-close-submit'));
    await waitFor(() => expect(refundsMock.manualCloseOpsRefund).toHaveBeenCalledTimes(1));
    const [refundId, body, key] = refundsMock.manualCloseOpsRefund.mock.calls[0];
    expect(refundId).toBe('refund-1');
    expect(body).toEqual({ reason: '渠道异常，人工关闭' });
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(key[14]).toBe('7');
    await waitFor(() => expect(refundsMock.getOpsRefund).toHaveBeenCalledTimes(2));
    await waitFor(() =>
      expect(screen.getByTestId('ops-refund-detail-status')).toHaveTextContent('退款成功'),
    );
    expect(screen.getByTestId('ops-refund-action-notice')).toHaveTextContent('已提交手工关闭');
    expect(screen.queryByTestId('manual-close-modal')).not.toBeInTheDocument();
  });

  it('shows 404, 403 and recoverable error states', async () => {
    setActor('STORE_ADMIN');
    refundsMock.getOpsRefund.mockRejectedValueOnce(
      new ApiError({ code: 'NOT_FOUND', httpStatus: 404 }),
    );
    const first = renderDetail();
    expect(await screen.findByText('退款记录不存在')).toBeInTheDocument();
    first.unmount();

    refundsMock.getOpsRefund.mockRejectedValueOnce(
      new ApiError({ code: 'FORBIDDEN', httpStatus: 403 }),
    );
    const second = renderDetail();
    expect(await screen.findByText('无权查看该退款')).toBeInTheDocument();
    second.unmount();

    refundsMock.getOpsRefund
      .mockRejectedValueOnce(new Error('network down'))
      .mockResolvedValue(baseRefund);
    renderDetail();
    expect(await screen.findByText('退款详情加载失败')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(await screen.findByTestId('ops-refund-detail')).toBeInTheDocument();
  });
});
