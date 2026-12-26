import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { AuditLog } from '@/api/types';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import type { StoreRole } from '@/types';
import { OpsAuditLogsPage } from './OpsAuditLogsPage';

vi.mock('@/api/audit', () => ({
  auditApi: { list: vi.fn() },
}));

import { auditApi } from '@/api/audit';

const auditMock = vi.mocked(auditApi);

const auditLog: AuditLog = {
  id: 'log-1',
  store_id: 'store-1',
  actor_type: 'USER',
  actor_id: 'user-1',
  source: 'OPS_API',
  biz_type: 'order',
  biz_id: 'order-1',
  action: 'ORDER_SHIPPED',
  before_json: {
    status: 'PAID',
    token: 'secret-token-value',
    phone: '13800138000',
  } as unknown as Record<string, never>,
  after_json: {
    status: 'SHIPPED',
    email: 'alice@example.com',
    note: '联系 13900139000',
  } as unknown as Record<string, never>,
  approval_id: 'approval-1',
  run_id: 'run-1',
  trace_id: 'trace-1',
  created_at: '2026-12-26T10:00:00',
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

function renderPage(entry = '/ops/audit-logs') {
  return render(
    <MemoryRouter
      initialEntries={[entry]}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route
          path="/ops/audit-logs"
          element={
            <>
              <OpsAuditLogsPage />
              <LocationProbe />
            </>
          }
        />
      </Routes>
    </MemoryRouter>,
  );
}

describe('OpsAuditLogsPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    resetAuthStoreForTests();
    setActor('STORE_ADMIN');
    auditMock.list.mockResolvedValue({
      items: [auditLog],
      total: 1,
      page: 1,
      page_size: 20,
    });
  });

  afterEach(() => {
    cleanup();
    resetAuthStoreForTests();
  });

  it('restores filters, renders sanitized before/after snapshots and links read-only', async () => {
    renderPage(
      '/ops/audit-logs?biz_type=order&biz_id=order-1&action=ORDER_SHIPPED&actor_type=USER&actor_id=user-1&trace_id=trace-1&from=2026-12-01&to=2026-12-31&page=2&sort=created_at',
    );
    expect(await screen.findByTestId('audit-log-card-log-1')).toBeInTheDocument();
    expect(auditMock.list).toHaveBeenCalledWith(
      {
        biz_type: 'order',
        biz_id: 'order-1',
        action: 'ORDER_SHIPPED',
        actor_type: 'USER',
        actor_id: 'user-1',
        trace_id: 'trace-1',
        from: '2026-12-01',
        to: '2026-12-31',
        page: 2,
        page_size: 20,
        sort: 'created_at',
      },
      expect.anything(),
    );
    expect(screen.getByTestId('location')).toHaveTextContent(
      'biz_type=order&biz_id=order-1&action=ORDER_SHIPPED&actor_type=USER&actor_id=user-1&trace_id=trace-1&from=2026-12-01&to=2026-12-31&page=2&sort=created_at',
    );
    const card = screen.getByTestId('audit-log-card-log-1');
    expect(card).toHaveTextContent('USER');
    expect(card).toHaveTextContent('OPS_API');
    expect(card).toHaveTextContent('ORDER_SHIPPED');
    expect(card).toHaveTextContent('Trace ID：trace-1');
    expect(screen.getByTestId('audit-approval-link-log-1')).toHaveAttribute(
      'href',
      '/ops/approvals/approval-1',
    );
    expect(screen.getByTestId('audit-run-link-log-1')).toHaveAttribute(
      'href',
      '/ops/agent/runs/run-1',
    );
    const before = screen.getByTestId('audit-before-log-1');
    expect(before).toHaveTextContent('[已脱敏]');
    expect(before).toHaveTextContent('138****8000');
    expect(before.textContent).not.toContain('secret-token-value');
    expect(before.textContent).not.toContain('13800138000');
    const after = screen.getByTestId('audit-after-log-1');
    expect(after).toHaveTextContent('a***@example.com');
    expect(after).toHaveTextContent('139****9000');
    expect(after.textContent).not.toContain('alice@example.com');
    expect(after.textContent).not.toContain('13900139000');
    expect(screen.queryByRole('button', { name: /保存|编辑|删除/ })).not.toBeInTheDocument();
  });

  it('allows all store roles read access and blocks platform admin', async () => {
    setActor('CS');
    const first = renderPage();
    expect(await screen.findByTestId('audit-log-card-log-1')).toBeInTheDocument();
    first.unmount();

    setActor('APPROVER');
    renderPage();
    expect(await screen.findByTestId('audit-log-card-log-1')).toBeInTheDocument();
    cleanup();

    setActor('STORE_ADMIN', 'PLATFORM_ADMIN');
    auditMock.list.mockClear();
    renderPage();
    expect(await screen.findByText('平台管理员不进入审计查询')).toBeInTheDocument();
    expect(auditMock.list).not.toHaveBeenCalled();
  });

  it('shows empty, forbidden and recoverable error states', async () => {
    auditMock.list.mockResolvedValueOnce({ items: [], total: 0, page: 1, page_size: 20 });
    const first = renderPage();
    expect(await screen.findByText('暂无审计日志')).toBeInTheDocument();
    first.unmount();

    auditMock.list.mockRejectedValueOnce(new ApiError({ code: 'FORBIDDEN', httpStatus: 403 }));
    renderPage();
    expect(await screen.findByText('无权查看审计日志')).toBeInTheDocument();
    cleanup();

    auditMock.list
      .mockRejectedValueOnce(new Error('network down'))
      .mockResolvedValue({ items: [auditLog], total: 1, page: 1, page_size: 20 });
    renderPage();
    expect(await screen.findByText('审计日志加载失败')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(await screen.findByTestId('audit-log-card-log-1')).toBeInTheDocument();
  });
});
