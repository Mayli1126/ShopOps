import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { Refund } from '@/api/types';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import type { StoreRole } from '@/types';
import { OpsRefundsPage } from './OpsRefundsPage';

vi.mock('@/api/refunds', () => ({
  refundsApi: {
    listOpsRefunds: vi.fn(),
  },
}));

import { refundsApi } from '@/api/refunds';

const refundsMock = vi.mocked(refundsApi);

const awaitingRefund: Refund = {
  id: 'refund-awaiting',
  order_id: 'order-1',
  refund_type: 'RETURN_REFUND',
  status: 'AWAITING_RETURN',
  reason_code: 'QUALITY_ISSUE',
  reason_text: '有瑕疵',
  amount_cents: 10400,
  approval_id: 'approval-1',
  return_order: {
    id: 'return-1',
    refund_id: 'refund-awaiting',
    status: 'IN_TRANSIT',
    tracking_no: 'RET-1',
  },
  payment_refund_no: 'INTERNAL-PAY-REF',
  external_refund_no: 'INTERNAL-EXT-REF',
  created_at: '2026-12-25T11:00:00',
};

const failedRefund: Refund = {
  id: 'refund-failed',
  order_id: 'order-2',
  refund_type: 'REFUND_ONLY',
  status: 'FAILED',
  reason_code: 'OTHER',
  amount_cents: 5000,
  approval_id: null,
  failure_reason: '渠道失败',
  created_at: '2026-12-24T11:00:00',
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

function renderPage(entry = '/ops/refunds') {
  return render(
    <MemoryRouter
      initialEntries={[entry]}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route
          path="/ops/refunds"
          element={
            <>
              <OpsRefundsPage />
              <LocationProbe />
            </>
          }
        />
      </Routes>
    </MemoryRouter>,
  );
}

describe('OpsRefundsPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    resetAuthStoreForTests();
    setActor('CS');
    refundsMock.listOpsRefunds.mockResolvedValue({
      items: [awaitingRefund, failedRefund],
      total: 2,
      page: 1,
      page_size: 20,
    });
  });

  afterEach(() => {
    cleanup();
    resetAuthStoreForTests();
  });

  it('renders store refund cards with safe fields, approval/detail links and no internal refund numbers', async () => {
    renderPage();
    expect(await screen.findByTestId('ops-refund-card-refund-awaiting')).toBeInTheDocument();
    const card = screen.getByTestId('ops-refund-card-refund-awaiting');
    expect(card).toHaveTextContent('待退货');
    expect(card).toHaveTextContent('退货退款');
    expect(card).toHaveTextContent('退款金额：¥104.00');
    expect(card).toHaveTextContent('退款原因：质量问题');
    expect(card).toHaveTextContent('退货运输中');
    expect(card).toHaveTextContent('RET-1');
    const detailButton = screen.getByTestId('view-ops-refund-refund-awaiting');
    expect(detailButton.closest('a')).toHaveAttribute('href', '/ops/refunds/refund-awaiting');
    const approvalLink = screen.getByTestId('ops-refund-approval-link-refund-awaiting');
    expect(approvalLink).toHaveAttribute('href', '/ops/approvals/approval-1');
    expect(screen.queryByTestId('ops-refund-approval-link-refund-failed')).not.toBeInTheDocument();
    expect(screen.getByTestId('ops-refund-card-refund-failed')).toHaveTextContent('退款失败');
    expect(document.body.textContent).not.toContain('INTERNAL-PAY-REF');
    expect(document.body.textContent).not.toContain('INTERNAL-EXT-REF');
  });

  it('restores URL filters/pagination and updates URL/query on filter changes', async () => {
    renderPage(
      '/ops/refunds?status=AWAITING_RETURN&refund_type=RETURN_REFUND&from=2026-12-01&to=2026-12-31&page=2&sort=created_at',
    );
    await screen.findByTestId('ops-refund-card-refund-awaiting');
    expect(refundsMock.listOpsRefunds).toHaveBeenCalledWith(
      {
        status: 'AWAITING_RETURN',
        refund_type: 'RETURN_REFUND',
        from: '2026-12-01',
        to: '2026-12-31',
        page: 2,
        page_size: 20,
        sort: 'created_at',
      },
      expect.anything(),
    );
    expect(screen.getByTestId('location')).toHaveTextContent(
      'status=AWAITING_RETURN&refund_type=RETURN_REFUND&from=2026-12-01&to=2026-12-31&page=2&sort=created_at',
    );

    fireEvent.mouseDown(screen.getByRole('combobox', { name: '筛选退款状态' }));
    fireEvent.click(await screen.findByText('已取消'));
    await waitFor(() => expect(refundsMock.listOpsRefunds).toHaveBeenCalledTimes(2));
    expect(refundsMock.listOpsRefunds.mock.calls[1][0]).toMatchObject({
      status: 'CANCELLED',
      refund_type: 'RETURN_REFUND',
      page: 1,
    });
    await waitFor(() =>
      expect(screen.getByTestId('location')).toHaveTextContent(
        'status=CANCELLED&refund_type=RETURN_REFUND&from=2026-12-01&to=2026-12-31&sort=created_at',
      ),
    );
  });

  it('blocks platform admin access without calling API', async () => {
    setActor('STORE_ADMIN', 'PLATFORM_ADMIN');
    renderPage();
    expect(await screen.findByText('平台管理员不进入退款管理')).toBeInTheDocument();
    expect(refundsMock.listOpsRefunds).not.toHaveBeenCalled();
  });

  it('shows empty, forbidden and recoverable error states', async () => {
    refundsMock.listOpsRefunds.mockResolvedValueOnce({ items: [], total: 0, page: 1, page_size: 20 });
    const first = renderPage();
    expect(await screen.findByText('暂无退款记录')).toBeInTheDocument();
    first.unmount();

    refundsMock.listOpsRefunds.mockRejectedValueOnce(
      new ApiError({ code: 'FORBIDDEN', httpStatus: 403 }),
    );
    renderPage();
    expect(await screen.findByText('无权查看退款列表')).toBeInTheDocument();
    cleanup();

    refundsMock.listOpsRefunds
      .mockRejectedValueOnce(new Error('network down'))
      .mockResolvedValue({ items: [awaitingRefund], total: 1, page: 1, page_size: 20 });
    renderPage();
    expect(await screen.findByText('退款列表加载失败')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(await screen.findByTestId('ops-refund-card-refund-awaiting')).toBeInTheDocument();
  });
});
