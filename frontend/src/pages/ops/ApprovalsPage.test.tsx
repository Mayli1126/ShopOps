import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ApprovalRequest } from '@/api/types';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import { ApprovalsPage } from './ApprovalsPage';

vi.mock('@/api/approvals', () => ({
  approvalsApi: {
    listApprovals: vi.fn(),
  },
}));

import { approvalsApi } from '@/api/approvals';

const approvalsMock = vi.mocked(approvalsApi);

const approvalA: ApprovalRequest = {
  id: 'approval-1',
  store_id: 'store-1',
  approval_mode: 'APPROVAL',
  action_type: 'PUBLISH_PRODUCT',
  biz_type: 'product',
  biz_id: 'product-1',
  risk_level: 'HIGH',
  summary: '发布商品 A',
  requester_user_id: 'requester-1',
  requester_name: '申请人甲',
  agent_run_id: 'run-1',
  status: 'PENDING',
  expires_at: '2026-12-26T10:00:00',
  created_at: '2026-12-25T10:00:00',
  request_key: 'request-key-a',
};

const approvalB: ApprovalRequest = {
  id: 'approval-2',
  store_id: 'store-1',
  approval_mode: 'CONFIRMATION',
  action_type: 'SEND_CUSTOMER_REPLY',
  biz_type: 'support_ticket',
  summary: '发送客服回复',
  requester_user_id: 'user-1',
  requester_name: null,
  status: 'EXECUTED',
  created_at: '2026-12-24T10:00:00',
  request_key: 'request-key-b',
};

function LocationProbe() {
  const location = useLocation();
  return <div data-testid="location">{`${location.pathname}${location.search}`}</div>;
}

function renderPage(entry = '/ops/approvals') {
  return render(
    <MemoryRouter
      initialEntries={[entry]}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route
          path="/ops/approvals"
          element={
            <>
              <ApprovalsPage />
              <LocationProbe />
            </>
          }
        />
        <Route path="/ops/approvals/:id" element={<div>approval-detail-route</div>} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('ApprovalsPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    resetAuthStoreForTests();
    useAuthStore.setState({
      status: 'authenticated',
      user: { id: 'user-1', username: 'operator', platform_role: 'NONE' },
      stores: [{ storeId: 'store-1', name: '演示店铺', role: 'STORE_ADMIN' }],
      selectedStoreId: 'store-1',
    });
    approvalsMock.listApprovals.mockResolvedValue({
      items: [approvalA, approvalB],
      total: 2,
      page: 1,
      page_size: 20,
    });
  });

  afterEach(() => {
    cleanup();
    resetAuthStoreForTests();
  });

  it('loads approvals with default query and renders mode/status/risk/requester/agent fields', async () => {
    renderPage();
    expect(await screen.findByTestId('approval-card-approval-1')).toBeInTheDocument();
    expect(screen.getByTestId('approval-card-approval-1')).toHaveTextContent('审批（APPROVAL）');
    expect(screen.getByTestId('approval-card-approval-1')).toHaveTextContent('待处理');
    expect(screen.getByTestId('approval-card-approval-1')).toHaveTextContent('高风险');
    expect(screen.getByTestId('approval-card-approval-1')).toHaveTextContent('PUBLISH_PRODUCT');
    expect(screen.getByTestId('approval-card-approval-1')).toHaveTextContent('发布商品 A');
    expect(screen.getByTestId('approval-card-approval-1')).toHaveTextContent('申请人：申请人甲');
    expect(screen.getByTestId('approval-card-approval-2')).toHaveTextContent('当前用户');
    expect(screen.getByTestId('approval-card-approval-1')).toHaveTextContent('Agent Run：run-1');
    expect(screen.getByTestId('view-approval-approval-1').closest('a')).toHaveAttribute(
      'href',
      '/ops/approvals/approval-1',
    );

    expect(approvalsMock.listApprovals).toHaveBeenCalledWith(
      {
        status: undefined,
        mode: undefined,
        biz_type: undefined,
        page: 1,
        page_size: 20,
        sort: '-created_at',
      },
      expect.objectContaining({ signal: expect.any(AbortSignal) }),
    );
  });

  it('restores status/mode/biz_type/page/sort from URL and updates filters/pagination in URL', async () => {
    renderPage(
      '/ops/approvals?status=PENDING&mode=APPROVAL&biz_type=product&page=2&sort=created_at',
    );
    await screen.findByTestId('approval-card-approval-1');
    expect(approvalsMock.listApprovals).toHaveBeenCalledWith(
      {
        status: 'PENDING',
        mode: 'APPROVAL',
        biz_type: 'product',
        page: 2,
        page_size: 20,
        sort: 'created_at',
      },
      expect.anything(),
    );
  });

  it('changes filter via UI, resets page and updates URL; pagination updates page', async () => {
    approvalsMock.listApprovals.mockResolvedValue({
      items: [approvalA],
      total: 45,
      page: 1,
      page_size: 20,
    });
    renderPage('/ops/approvals?page=2');
    await screen.findByTestId('approval-card-approval-1');

    fireEvent.mouseDown(screen.getByRole('combobox', { name: '筛选审批状态' }));
    const statusOptions = await screen.findAllByText('待处理');
    fireEvent.click(statusOptions[statusOptions.length - 1]);
    await waitFor(() => {
      expect(screen.getByTestId('location')).toHaveTextContent('status=PENDING');
      expect(screen.getByTestId('location')).not.toHaveTextContent('page=');
    });

    fireEvent.click(screen.getByTitle('2'));
    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('page=2'));
    expect(approvalsMock.listApprovals).toHaveBeenLastCalledWith(
      expect.objectContaining({ status: 'PENDING', page: 2, page_size: 20 }),
      expect.anything(),
    );
  });

  it('shows empty state with filter reset and recoverable error', async () => {
    approvalsMock.listApprovals.mockResolvedValueOnce({
      items: [],
      total: 0,
      page: 1,
      page_size: 20,
    });
    const first = renderPage('/ops/approvals?status=REJECTED');
    expect(await screen.findByText('暂无审批记录')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '清空筛选' }));
    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent(/^\/ops\/approvals$/));
    first.unmount();

    approvalsMock.listApprovals
      .mockRejectedValueOnce(new Error('network down'))
      .mockResolvedValue({ items: [approvalA], total: 1, page: 1, page_size: 20 });
    renderPage();
    expect(await screen.findByText('审批列表加载失败')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(await screen.findByTestId('approval-card-approval-1')).toBeInTheDocument();
  });
});
