import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { ApprovalEvent, ApprovalRequest } from '@/api/types';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import type { StoreRole } from '@/types';
import { ApprovalDetailPage } from './ApprovalDetailPage';

vi.mock('@/api/approvals', () => ({
  approvalsApi: {
    getApproval: vi.fn(),
    listApprovalEvents: vi.fn(),
    approve: vi.fn(),
    confirm: vi.fn(),
    reject: vi.fn(),
    requestRevision: vi.fn(),
    cancel: vi.fn(),
  },
}));

import { approvalsApi } from '@/api/approvals';

const approvalsMock = vi.mocked(approvalsApi);

const baseApproval: ApprovalRequest = {
  id: 'approval-1',
  store_id: 'store-1',
  approval_mode: 'APPROVAL',
  action_type: 'PUBLISH_PRODUCT',
  biz_type: 'product',
  biz_id: 'product-1',
  expected_biz_version: 3,
  params_json: {
    product_id: 'product-1',
    token: 'secret-token',
    phone: '13800138000',
    nested: { api_key: 'api-secret', email: 'alice@example.com' },
  },
  params_hash: 'hash-abc',
  request_key: 'request-key-secret',
  risk_level: 'HIGH',
  summary: '发布商品 A',
  evidence_json: { secret: 'raw-evidence-secret', note: '联系 13900139000' },
  requester_user_id: 'requester-1',
  requester_name: '申请人甲',
  agent_run_id: 'run-1',
  checkpoint_id: 'checkpoint-1',
  status: 'PENDING',
  expires_at: '2026-12-26T10:00:00',
  created_at: '2026-12-25T10:00:00',
  execution_attempts: 0,
};

const events: ApprovalEvent[] = [
  {
    id: 'event-1',
    approval_id: 'approval-1',
    event_type: 'CREATED',
    actor_id: null,
    actor_name: null,
    comment: null,
    created_at: '2026-12-25T10:00:00',
  },
  {
    id: 'event-2',
    approval_id: 'approval-1',
    event_type: 'APPROVED',
    actor_id: 'approver-1',
    actor_name: '审批人乙',
    comment: '同意，联系电话 13900139000',
    created_at: '2026-12-25T10:05:00',
  },
];

function setActor(role: StoreRole | null, userId = 'actor-1', platformRole = 'NONE') {
  useAuthStore.setState({
    status: 'authenticated',
    user: { id: userId, username: 'actor', platform_role: platformRole },
    stores: role ? [{ storeId: 'store-1', name: '演示店铺', role }] : [],
    selectedStoreId: role ? 'store-1' : null,
    storeEpoch: 0,
  });
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (reason?: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

function renderDetail() {
  return render(
    <MemoryRouter
      initialEntries={['/ops/approvals/approval-1']}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route path="/ops/approvals/:id" element={<ApprovalDetailPage />} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('ApprovalDetailPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    resetAuthStoreForTests();
    setActor('STORE_ADMIN');
    approvalsMock.getApproval.mockResolvedValue(baseApproval);
    approvalsMock.listApprovalEvents.mockResolvedValue({
      items: events,
      total: events.length,
      page: 1,
      page_size: 100,
    });
  });

  afterEach(() => {
    cleanup();
    resetAuthStoreForTests();
  });

  it('renders detail, sanitized params/evidence, execution fields and event timeline', async () => {
    renderDetail();
    expect(await screen.findByTestId('approval-detail')).toBeInTheDocument();
    expect(screen.getByTestId('approval-detail-status')).toHaveTextContent('待处理');
    expect(screen.getByText('申请人：申请人甲')).toBeInTheDocument();
    expect(screen.getByText('run-1')).toBeInTheDocument();
    expect(screen.queryByText('request-key-secret')).not.toBeInTheDocument();
    expect(screen.getByText('参数哈希：hash-abc')).toBeInTheDocument();
    expect(screen.getByText('期望业务版本：3')).toBeInTheDocument();

    const params = await screen.findByTestId('approval-params');
    expect(params).toHaveTextContent('[已脱敏]');
    expect(params).toHaveTextContent('138****8000');
    expect(params).toHaveTextContent('a***@example.com');
    expect(params.textContent).not.toContain('secret-token');
    expect(params.textContent).not.toContain('api-secret');
    expect(params.textContent).not.toContain('13800138000');
    expect(screen.getByTestId('approval-evidence').textContent).not.toContain('raw-evidence-secret');
    expect(screen.getByTestId('approval-evidence')).toHaveTextContent('139****9000');

    expect(await screen.findByTestId('approval-event-event-1')).toHaveTextContent('创建审批');
    expect(screen.getByTestId('approval-event-event-1')).toHaveTextContent('系统');
    expect(screen.getByTestId('approval-event-event-2')).toHaveTextContent('批准');
    expect(screen.getByTestId('approval-event-event-2')).toHaveTextContent('审批人乙');
    expect(screen.getByTestId('approval-event-event-2')).not.toHaveTextContent('13900139000');
  });

  it('loads all event pages with page_size=100 and keeps ASC order', async () => {
    approvalsMock.listApprovalEvents.mockReset();
    approvalsMock.listApprovalEvents
      .mockResolvedValueOnce({ items: [events[0]], total: 2, page: 1, page_size: 100 })
      .mockResolvedValueOnce({ items: [events[1]], total: 2, page: 2, page_size: 100 });
    renderDetail();
    expect(await screen.findByTestId('approval-event-event-2')).toBeInTheDocument();
    expect(approvalsMock.listApprovalEvents).toHaveBeenCalledTimes(2);
    expect(approvalsMock.listApprovalEvents.mock.calls[0][1]).toEqual({ page: 1, page_size: 100 });
    expect(approvalsMock.listApprovalEvents.mock.calls[1][1]).toEqual({ page: 2, page_size: 100 });
  });

  it('enforces D21 role and self-approval matrix including platform admin denial', async () => {
    const first = renderDetail();
    await screen.findByTestId('approval-detail');
    expect(screen.getByRole('button', { name: '批准' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '拒绝' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '要求修改' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '取消' })).not.toBeInTheDocument();
    first.unmount();

    setActor('OPS');
    const second = renderDetail();
    await screen.findByTestId('approval-detail');
    expect(screen.queryByTestId('approval-actions')).not.toBeInTheDocument();
    second.unmount();

    setActor('STORE_ADMIN', 'requester-1');
    const ownerSelf = renderDetail();
    await screen.findByTestId('approval-detail');
    expect(screen.queryByTestId('self-approval-blocked')).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: '批准' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '取消' })).toBeInTheDocument();
    ownerSelf.unmount();

    setActor('APPROVER', 'requester-1');
    const third = renderDetail();
    await screen.findByTestId('approval-detail');
    expect(screen.getByTestId('self-approval-blocked')).toHaveTextContent('不能审批自己发起的申请');
    expect(screen.queryByRole('button', { name: '批准' })).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: '取消' })).toBeInTheDocument();
    third.unmount();

    approvalsMock.getApproval.mockResolvedValueOnce({
      ...baseApproval,
      approval_mode: 'CONFIRMATION',
      action_type: 'SEND_CUSTOMER_REPLY',
    });
    setActor('CS', 'cs-1');
    const fourth = renderDetail();
    await screen.findByTestId('approval-detail');
    expect(screen.getByRole('button', { name: '确认' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '拒绝' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '取消' })).not.toBeInTheDocument();
    fourth.unmount();

    approvalsMock.getApproval.mockResolvedValueOnce(baseApproval);
    setActor('STORE_ADMIN', 'admin-1', 'PLATFORM_ADMIN');
    renderDetail();
    await screen.findByTestId('approval-detail');
    expect(screen.queryByTestId('approval-actions')).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '批准' })).not.toBeInTheDocument();
  });

  it('validates required reject reason, prevents double submit and reuses action idempotency keys', async () => {
    const pending = deferred<{ approval_id: string; status: 'REJECTED'; executed: boolean }>();
    approvalsMock.reject.mockReturnValueOnce(pending.promise);
    approvalsMock.getApproval
      .mockResolvedValueOnce(baseApproval)
      .mockResolvedValueOnce({ ...baseApproval, status: 'REJECTED', decided_by_name: '当前用户' });
    renderDetail();
    await screen.findByTestId('approval-detail');

    fireEvent.click(screen.getByRole('button', { name: '拒绝' }));
    expect(await screen.findByTestId('approval-decision-modal')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('approval-decision-submit'));
    expect(await screen.findByTestId('approval-decision-validation')).toHaveTextContent('请填写原因');
    expect(approvalsMock.reject).not.toHaveBeenCalled();

    fireEvent.change(screen.getByTestId('approval-decision-input'), {
      target: { value: 'x'.repeat(1025) },
    });
    fireEvent.click(screen.getByTestId('approval-decision-submit'));
    expect(await screen.findByTestId('approval-decision-validation')).toHaveTextContent('不能超过 1024');

    fireEvent.change(screen.getByTestId('approval-decision-input'), {
      target: { value: '  不符合发布规范  ' },
    });
    fireEvent.click(screen.getByTestId('approval-decision-submit'));
    fireEvent.click(screen.getByTestId('approval-decision-submit'));
    await waitFor(() => expect(approvalsMock.reject).toHaveBeenCalledTimes(1));
    const [id, body, key] = approvalsMock.reject.mock.calls[0];
    expect(id).toBe('approval-1');
    expect(body).toEqual({ reason: '不符合发布规范' });
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(key[14]).toBe('7');

    pending.resolve({ approval_id: 'approval-1', status: 'REJECTED', executed: false });
    expect(await screen.findByTestId('approval-decision-notice')).toHaveTextContent('已刷新');
    await waitFor(() => expect(approvalsMock.getApproval).toHaveBeenCalledTimes(2));
    await waitFor(() => expect(approvalsMock.listApprovalEvents).toHaveBeenCalledTimes(2));
    expect(screen.queryByTestId('approval-decision-modal')).not.toBeInTheDocument();
  });

  it('reuses the same key after conflict failure, refreshes detail and displays stable error code message', async () => {
    approvalsMock.approve
      .mockRejectedValueOnce(new ApiError({ code: 'STATE_CONFLICT', httpStatus: 409 }))
      .mockResolvedValueOnce({ approval_id: 'approval-1', status: 'APPROVED', executed: false });
    approvalsMock.getApproval
      .mockResolvedValueOnce(baseApproval)
      .mockResolvedValueOnce({ ...baseApproval, status: 'APPROVED' });
    renderDetail();
    await screen.findByTestId('approval-detail');

    fireEvent.click(screen.getByRole('button', { name: '批准' }));
    expect(await screen.findByTestId('approval-decision-modal')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('approval-decision-submit'));
    expect(await screen.findByTestId('approval-decision-error')).toHaveTextContent('当前业务状态不允许');
    await waitFor(() => expect(approvalsMock.getApproval).toHaveBeenCalledTimes(2));

    fireEvent.click(screen.getByTestId('approval-decision-submit'));
    await waitFor(() => expect(approvalsMock.approve).toHaveBeenCalledTimes(2));
    expect(approvalsMock.approve.mock.calls[0][2]).toBe(approvalsMock.approve.mock.calls[1][2]);
    expect(await screen.findByTestId('approval-decision-notice')).toBeInTheDocument();
  });

  it('treats 200 response with EXECUTION_FAILED as backend-authoritative and shows terminal state', async () => {
    approvalsMock.approve.mockResolvedValueOnce({
      approval_id: 'approval-1',
      status: 'EXECUTION_FAILED',
      executed: false,
      execution_result: { message: '执行失败' },
    });
    approvalsMock.getApproval
      .mockResolvedValueOnce(baseApproval)
      .mockResolvedValueOnce({
        ...baseApproval,
        status: 'EXECUTION_FAILED',
        executed_at: '2026-12-25T10:10:00',
        execution_attempts: 1,
        execution_error_type: 'EXECUTION_FAILED',
        execution_error_message: '业务执行失败',
        consumed_at: null,
      });
    renderDetail();
    await screen.findByTestId('approval-detail');
    fireEvent.click(screen.getByRole('button', { name: '批准' }));
    fireEvent.click(await screen.findByTestId('approval-decision-submit'));

    expect(await screen.findByTestId('approval-decision-notice')).toHaveTextContent('执行失败');
    expect(await screen.findByTestId('approval-execution-failed')).toHaveTextContent('业务执行失败');
    expect(screen.getByTestId('approval-detail-status')).toHaveTextContent('执行失败');
    expect(screen.queryByTestId('approval-actions')).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '批准' })).not.toBeInTheDocument();
  });

  it('shows not-found and recoverable error states', async () => {
    approvalsMock.getApproval.mockRejectedValueOnce(
      new ApiError({ code: 'NOT_FOUND', httpStatus: 404 }),
    );
    const first = renderDetail();
    expect(await screen.findByText('审批不存在')).toBeInTheDocument();
    first.unmount();

    approvalsMock.getApproval
      .mockRejectedValueOnce(new ApiError({ code: 'INTERNAL_ERROR', httpStatus: 500 }))
      .mockResolvedValue(baseApproval);
    renderDetail();
    expect(await screen.findByText('审批详情加载失败')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(await screen.findByTestId('approval-detail')).toBeInTheDocument();
  });
});
