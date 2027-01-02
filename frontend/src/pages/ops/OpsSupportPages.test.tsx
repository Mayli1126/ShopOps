import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { SupportTicket } from '@/api/types';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import type { StoreRole } from '@/types';
import { OpsSupportPage } from './OpsSupportPage';
import { OpsSupportDetailPage } from './OpsSupportDetailPage';

vi.mock('@/api/support', () => ({
  opsSupportApi: {
    list: vi.fn(),
    get: vi.fn(),
    sendMessage: vi.fn(),
    assign: vi.fn(),
    transfer: vi.fn(),
    resolve: vi.fn(),
    close: vi.fn(),
  },
  consumerSupportApi: {},
}));

import { opsSupportApi } from '@/api/support';

const supportMock = vi.mocked(opsSupportApi);

const ORDER_ID = '11111111-1111-7111-8111-111111111111';
const ASSIGNEE_ID = '22222222-2222-7222-8222-222222222222';

const openTicket: SupportTicket = {
  id: 'ticket-ops-1',
  store_id: 'store-1',
  user_id: 'user-1',
  order_id: ORDER_ID,
  intent: 'COMPLAINT',
  priority: 'P1',
  status: 'OPEN',
  assignee_id: null,
  channel: 'APP',
  last_agent_run_id: 'run-1',
  version: 2,
  messages: [
    {
      id: 'msg-1',
      ticket_id: 'ticket-ops-1',
      sender_type: 'USER',
      sender_id: 'user-1',
      content: '我要投诉',
      citations_json: null,
      status: 'SENT',
      sent_at: '2026-12-26T10:00:00',
    },
    {
      id: 'msg-2',
      ticket_id: 'ticket-ops-1',
      sender_type: 'AGENT',
      sender_id: null,
      content: '已为您转人工',
      citations_json: [
        { title: '政策', token: 'secret-token-value', snippet: '联系 13800138000' },
      ],
      status: 'SENT',
      sent_at: '2026-12-26T10:01:00',
      run_id: 'run-2',
    },
  ],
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

function renderAt(entry: string) {
  return render(
    <MemoryRouter
      initialEntries={[entry]}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route
          path="/ops/support"
          element={
            <>
              <OpsSupportPage />
              <LocationProbe />
            </>
          }
        />
        <Route path="/ops/support/:ticketId" element={<OpsSupportDetailPage />} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('ops support pages', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    resetAuthStoreForTests();
    setActor('STORE_ADMIN');
    supportMock.list.mockResolvedValue({
      items: [openTicket],
      total: 1,
      page: 1,
      page_size: 20,
    });
    supportMock.get.mockResolvedValue(openTicket);
    supportMock.sendMessage.mockResolvedValue({
      id: 'msg-3',
      ticket_id: 'ticket-ops-1',
      sender_type: 'STAFF',
      content: '人工回复',
      status: 'SENT',
    });
    supportMock.assign.mockResolvedValue({ ...openTicket, assignee_id: ASSIGNEE_ID });
    supportMock.transfer.mockResolvedValue({ ...openTicket, status: 'MANUAL' });
    supportMock.resolve.mockResolvedValue({ ...openTicket, status: 'RESOLVED' });
    supportMock.close.mockResolvedValue({ ...openTicket, status: 'CLOSED' });
  });

  afterEach(() => {
    cleanup();
    resetAuthStoreForTests();
  });

  it('renders ticket list with URL filters, read access and platform admin denial', async () => {
    renderAt('/ops/support?status=OPEN&priority=P1&intent=COMPLAINT&page=2&sort=created_at');
    expect(await screen.findByTestId('ops-support-card-ticket-ops-1')).toBeInTheDocument();
    expect(supportMock.list).toHaveBeenCalledWith(
      {
        status: 'OPEN',
        priority: 'P1',
        intent: 'COMPLAINT',
        page: 2,
        page_size: 20,
        sort: 'created_at',
      },
      expect.anything(),
    );
    expect(screen.getByTestId('location')).toHaveTextContent(
      'status=OPEN&priority=P1&intent=COMPLAINT&page=2&sort=created_at',
    );
    const card = screen.getByTestId('ops-support-card-ticket-ops-1');
    expect(card).toHaveTextContent('待处理');
    expect(card).toHaveTextContent('投诉');
    expect(card).toHaveTextContent('P1 紧急');
    expect(card).toHaveTextContent('关联订单：11111111-1111-7111-8111-111111111111');
    expect(card).toHaveTextContent('Agent Run：run-1');
    expect(screen.getByTestId('view-ops-support-ticket-ticket-ops-1').closest('a')).toHaveAttribute(
      'href',
      '/ops/support/ticket-ops-1',
    );
    cleanup();

    setActor('CS');
    renderAt('/ops/support');
    await screen.findByTestId('ops-support-card-ticket-ops-1');
    cleanup();

    setActor('STORE_ADMIN', 'PLATFORM_ADMIN');
    supportMock.list.mockClear();
    renderAt('/ops/support');
    expect(await screen.findByText('平台管理员不进入客服工单')).toBeInTheDocument();
    expect(supportMock.list).not.toHaveBeenCalled();
  });

  it('renders detail/messages/citations/run links and enforces D26 role matrix', async () => {
    const first = renderAt('/ops/support/ticket-ops-1');
    expect(await screen.findByTestId('ops-support-detail')).toBeInTheDocument();
    expect(screen.getByTestId('ops-support-detail-status')).toHaveTextContent('待处理');
    expect(screen.getByTestId('ops-support-run-link')).toHaveAttribute(
      'href',
      '/ops/agent/runs/run-1',
    );
    expect(screen.getByTestId('ops-support-message-msg-1')).toHaveTextContent('我要投诉');
    expect(screen.getByTestId('ops-support-message-run-msg-2')).toHaveAttribute(
      'href',
      '/ops/agent/runs/run-2',
    );
    const citations = screen.getByTestId('ops-support-message-citations-msg-2');
    expect(citations).toHaveTextContent('[已脱敏]');
    expect(citations).toHaveTextContent('138****8000');
    expect(citations.textContent).not.toContain('secret-token-value');
    expect(citations.textContent).not.toContain('13800138000');
    expect(screen.getByTestId('ops-support-assign')).toBeInTheDocument();
    expect(screen.getByTestId('ops-support-transfer')).toBeInTheDocument();
    expect(screen.getByTestId('ops-support-resolve')).toBeInTheDocument();
    expect(screen.getByTestId('ops-support-close')).toBeInTheDocument();
    expect(screen.getByTestId('ops-support-reply-input')).toBeInTheDocument();
    first.unmount();

    setActor('CS');
    const second = renderAt('/ops/support/ticket-ops-1');
    await screen.findByTestId('ops-support-detail');
    expect(screen.getByTestId('ops-support-assign')).toBeInTheDocument();
    expect(screen.getByTestId('ops-support-transfer')).toBeInTheDocument();
    expect(screen.getByTestId('ops-support-reply-submit')).toBeInTheDocument();
    expect(screen.getByTestId('ops-support-close')).toBeInTheDocument();
    second.unmount();

    setActor('APPROVER');
    const third = renderAt('/ops/support/ticket-ops-1');
    await screen.findByTestId('ops-support-detail');
    expect(screen.queryByTestId('ops-support-assign')).not.toBeInTheDocument();
    expect(screen.queryByTestId('ops-support-transfer')).not.toBeInTheDocument();
    expect(screen.queryByTestId('ops-support-reply-input')).not.toBeInTheDocument();
    expect(screen.getByTestId('ops-support-reply-forbidden')).toBeInTheDocument();
    expect(screen.getByTestId('ops-support-resolve')).toBeInTheDocument();
    expect(screen.getByTestId('ops-support-close')).toBeInTheDocument();
    third.unmount();

    setActor('STORE_ADMIN', 'PLATFORM_ADMIN');
    supportMock.get.mockClear();
    renderAt('/ops/support/ticket-ops-1');
    expect(await screen.findByText('平台管理员不进入客服工单')).toBeInTheDocument();
    expect(supportMock.get).not.toHaveBeenCalled();
  });

  it('sends staff reply with validation, same-key retry and refresh', async () => {
    supportMock.sendMessage
      .mockRejectedValueOnce(new ApiError({ code: 'STATE_CONFLICT', httpStatus: 409 }))
      .mockResolvedValueOnce({
        id: 'msg-3',
        ticket_id: 'ticket-ops-1',
        sender_type: 'STAFF',
        content: '人工回复',
        status: 'SENT',
      });
    supportMock.get.mockResolvedValue(openTicket);
    supportMock.get.mockResolvedValueOnce(openTicket);
    renderAt('/ops/support/ticket-ops-1');
    await screen.findByTestId('ops-support-reply-input');
    fireEvent.click(screen.getByTestId('ops-support-reply-submit'));
    expect(await screen.findByTestId('ops-support-reply-validation-error')).toHaveTextContent(
      '请输入消息内容',
    );
    expect(supportMock.sendMessage).not.toHaveBeenCalled();
    fireEvent.change(screen.getByTestId('ops-support-reply-input'), {
      target: { value: '  人工回复  ' },
    });
    fireEvent.click(screen.getByTestId('ops-support-reply-submit'));
    fireEvent.click(screen.getByTestId('ops-support-reply-submit'));
    await waitFor(() => expect(supportMock.sendMessage).toHaveBeenCalledTimes(1));
    const [ticketId, body, key] = supportMock.sendMessage.mock.calls[0];
    expect(ticketId).toBe('ticket-ops-1');
    expect(body).toEqual({ content: '人工回复' });
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(await screen.findByTestId('ops-support-reply-error')).toHaveTextContent(
      '当前业务状态',
    );
    expect(supportMock.get).toHaveBeenCalled();

    const updatedTicket = {
      ...openTicket,
      status: 'WAITING_USER' as const,
      messages: [
        ...(openTicket.messages ?? []),
        {
          id: 'msg-3',
          ticket_id: 'ticket-ops-1',
          sender_type: 'STAFF' as const,
          content: '人工回复',
          status: 'SENT' as const,
        },
      ],
    };
    supportMock.get.mockResolvedValue(updatedTicket);
    const beforeRetryGets = supportMock.get.mock.calls.length;
    fireEvent.click(screen.getByTestId('ops-support-reply-submit'));
    await waitFor(() => expect(supportMock.sendMessage).toHaveBeenCalledTimes(2));
    expect(supportMock.sendMessage.mock.calls[1][2]).toBe(key);
    await waitFor(() => expect(supportMock.get.mock.calls.length).toBeGreaterThan(beforeRetryGets));
    await waitFor(() =>
      expect(screen.getByTestId('ops-support-detail-status')).toHaveTextContent('等待用户'),
    );
    expect(screen.getByTestId('ops-support-message-msg-3')).toHaveTextContent('人工回复');
    expect(screen.getByTestId('ops-support-notice')).toHaveTextContent('消息已发送');
  });

  it('runs assign/transfer/resolve/close modals with validation, keys and refresh', async () => {
    renderAt('/ops/support/ticket-ops-1');
    await screen.findByTestId('ops-support-assign');

    // assign
    const beforeAssignGets = supportMock.get.mock.calls.length;
    fireEvent.click(screen.getByTestId('ops-support-assign'));
    expect(await screen.findByTestId('support-action-modal')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('support-action-submit'));
    expect(await screen.findByTestId('support-action-validation-error')).toHaveTextContent(
      '请输入成员用户 ID',
    );
    fireEvent.change(screen.getByTestId('support-action-input'), { target: { value: 'bad' } });
    fireEvent.click(screen.getByTestId('support-action-submit'));
    expect(await screen.findByTestId('support-action-validation-error')).toHaveTextContent('UUID');
    fireEvent.change(screen.getByTestId('support-action-input'), {
      target: { value: ASSIGNEE_ID },
    });
    fireEvent.click(screen.getByTestId('support-action-submit'));
    await waitFor(() => expect(supportMock.assign).toHaveBeenCalledTimes(1));
    const [assignId, assignBody, assignKey] = supportMock.assign.mock.calls[0];
    expect(assignId).toBe('ticket-ops-1');
    expect(assignBody).toEqual({ assignee_id: ASSIGNEE_ID });
    expect(assignKey).toMatch(/^[0-9a-f-]{36}$/);
    await waitFor(() => expect(supportMock.get.mock.calls.length).toBeGreaterThan(beforeAssignGets));
    expect(await screen.findByTestId('ops-support-notice')).toHaveTextContent('工单分配成功');
    expect(screen.queryByTestId('support-action-modal')).not.toBeInTheDocument();
    await screen.findByTestId('ops-support-transfer');

    // transfer
    const beforeTransferGets = supportMock.get.mock.calls.length;
    fireEvent.click(screen.getByTestId('ops-support-transfer'));
    expect(await screen.findByTestId('support-action-modal')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('support-action-submit'));
    expect(await screen.findByTestId('support-action-validation-error')).toHaveTextContent(
      '请填写原因',
    );
    fireEvent.change(screen.getByTestId('support-action-input'), {
      target: { value: '  复杂问题  ' },
    });
    fireEvent.click(screen.getByTestId('support-action-submit'));
    await waitFor(() => expect(supportMock.transfer).toHaveBeenCalledTimes(1));
    expect(supportMock.transfer.mock.calls[0][1]).toEqual({ reason: '复杂问题' });
    await waitFor(() => expect(supportMock.get.mock.calls.length).toBeGreaterThan(beforeTransferGets));
    await screen.findByTestId('ops-support-resolve');

    // resolve with optional empty reason
    const beforeResolveGets = supportMock.get.mock.calls.length;
    fireEvent.click(screen.getByTestId('ops-support-resolve'));
    expect(await screen.findByTestId('support-action-modal')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('support-action-submit'));
    await waitFor(() => expect(supportMock.resolve).toHaveBeenCalledTimes(1));
    expect(supportMock.resolve.mock.calls[0][1]).toEqual({});
    await waitFor(() => expect(supportMock.get.mock.calls.length).toBeGreaterThan(beforeResolveGets));
    await screen.findByTestId('ops-support-close');

    // close with required reason
    const beforeCloseGets = supportMock.get.mock.calls.length;
    fireEvent.click(screen.getByTestId('ops-support-close'));
    expect(await screen.findByTestId('support-action-modal')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('support-action-submit'));
    expect(await screen.findByTestId('support-action-validation-error')).toHaveTextContent(
      '请填写原因',
    );
    fireEvent.change(screen.getByTestId('support-action-input'), {
      target: { value: '  已关闭  ' },
    });
    fireEvent.click(screen.getByTestId('support-action-submit'));
    await waitFor(() => expect(supportMock.close).toHaveBeenCalledTimes(1));
    expect(supportMock.close.mock.calls[0][1]).toEqual({ reason: '已关闭' });
    await waitFor(() => expect(supportMock.get.mock.calls.length).toBeGreaterThan(beforeCloseGets));
    expect(await screen.findByTestId('ops-support-notice')).toHaveTextContent('关闭工单成功');
  });
});
