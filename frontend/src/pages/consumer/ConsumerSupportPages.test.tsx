import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { Notification, SupportTicket } from '@/api/types';
import { SupportPage } from './SupportPage';
import { SupportDetailPage } from './SupportDetailPage';
import { NotificationsPage } from './NotificationsPage';

vi.mock('@/api/support', () => ({
  consumerSupportApi: {
    list: vi.fn(),
    create: vi.fn(),
    get: vi.fn(),
    addMessage: vi.fn(),
  },
  opsSupportApi: {},
}));

vi.mock('@/api/notifications', () => ({
  notificationsApi: {
    list: vi.fn(),
    markRead: vi.fn(),
  },
  opsNotificationsApi: {},
}));

import { consumerSupportApi } from '@/api/support';
import { notificationsApi } from '@/api/notifications';

const supportMock = vi.mocked(consumerSupportApi);
const notificationsMock = vi.mocked(notificationsApi);

const ORDER_ID = '11111111-1111-7111-8111-111111111111';

const openTicket: SupportTicket = {
  id: 'ticket-1',
  store_id: 'store-1',
  user_id: 'user-1',
  order_id: ORDER_ID,
  intent: 'LOGISTICS',
  priority: 'P2',
  status: 'OPEN',
  version: 1,
  messages: [
    {
      id: 'msg-1',
      ticket_id: 'ticket-1',
      sender_type: 'USER',
      sender_id: 'user-1',
      content: '我的订单到哪了',
      citations_json: null,
      status: 'SENT',
      sent_at: '2026-12-26T10:00:00',
    },
    {
      id: 'msg-2',
      ticket_id: 'ticket-1',
      sender_type: 'AGENT',
      sender_id: null,
      content: '已为您查询物流',
      citations_json: [{ title: '物流政策', snippet: '请联系 13800138000' }],
      status: 'SENT',
      sent_at: '2026-12-26T10:01:00',
      run_id: 'run-1',
    },
  ],
};

const closedTicket: SupportTicket = {
  ...openTicket,
  id: 'ticket-closed',
  status: 'CLOSED',
  closed_at: '2026-12-26T12:00:00',
  messages: [],
};

const notificationSent: Notification = {
  id: 'notif-1',
  store_id: 'store-1',
  user_id: 'user-1',
  audience: 'USER',
  notification_type: 'ORDER_SHIPPED',
  title: '订单已发货',
  content: '您的订单已发货',
  status: 'SENT',
  read_at: null,
  created_at: '2026-12-26T10:00:00',
};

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
          path="/support"
          element={
            <>
              <SupportPage />
              <LocationProbe />
            </>
          }
        />
        <Route path="/support/:ticketId" element={<SupportDetailPage />} />
        <Route
          path="/notifications"
          element={
            <>
              <NotificationsPage />
              <LocationProbe />
            </>
          }
        />
      </Routes>
    </MemoryRouter>,
  );
}

describe('consumer support and notifications pages', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    supportMock.list.mockResolvedValue({
      items: [openTicket],
      total: 1,
      page: 1,
      page_size: 20,
    });
    supportMock.create.mockResolvedValue({ ...openTicket, id: 'ticket-created' });
    supportMock.get.mockResolvedValue(openTicket);
    supportMock.addMessage.mockResolvedValue({
      id: 'msg-3',
      ticket_id: 'ticket-1',
      sender_type: 'USER',
      content: '补充消息',
      status: 'SENT',
    });
    notificationsMock.list.mockResolvedValue({
      items: [notificationSent],
      total: 1,
      page: 1,
      page_size: 20,
    });
    notificationsMock.markRead.mockResolvedValue({
      ...notificationSent,
      status: 'READ',
      read_at: '2026-12-26T11:00:00',
    });
  });

  afterEach(() => cleanup());

  it('lists my tickets and creates a ticket with validation and idempotency key', async () => {
    renderAt('/support?page=2&sort=created_at');
    expect(await screen.findByTestId('support-ticket-card-ticket-1')).toBeInTheDocument();
    expect(supportMock.list).toHaveBeenCalledWith(
      { page: 2, page_size: 20, sort: 'created_at' },
      expect.anything(),
    );
    expect(screen.getByTestId('support-ticket-card-ticket-1')).toHaveTextContent('待处理');
    expect(screen.getByTestId('support-ticket-card-ticket-1')).toHaveTextContent('物流');
    expect(screen.getByTestId('view-support-ticket-ticket-1').closest('a')).toHaveAttribute(
      'href',
      '/support/ticket-1',
    );

    fireEvent.click(screen.getByTestId('create-support-ticket'));
    expect(await screen.findByTestId('support-create-modal')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('support-create-submit'));
    expect(await screen.findByTestId('support-create-validation-error')).toHaveTextContent(
      '请输入工单内容',
    );
    fireEvent.change(screen.getByTestId('support-create-order-id'), {
      target: { value: 'bad-order' },
    });
    fireEvent.change(screen.getByTestId('support-create-content'), {
      target: { value: '物流不动' },
    });
    fireEvent.click(screen.getByTestId('support-create-submit'));
    expect(await screen.findByTestId('support-create-validation-error')).toHaveTextContent(
      'UUID',
    );
    fireEvent.change(screen.getByTestId('support-create-order-id'), {
      target: { value: ORDER_ID },
    });
    fireEvent.mouseDown(screen.getByRole('combobox', { name: '问题类型' }));
    fireEvent.click(await screen.findByText('退款/退货'));
    fireEvent.change(screen.getByTestId('support-create-content'), {
      target: { value: '  物流不动  ' },
    });
    fireEvent.click(screen.getByTestId('support-create-submit'));
    fireEvent.click(screen.getByTestId('support-create-submit'));
    await waitFor(() => expect(supportMock.create).toHaveBeenCalledTimes(1));
    const [body, key] = supportMock.create.mock.calls[0];
    expect(body).toEqual({
      content: '物流不动',
      order_id: ORDER_ID,
      intent: 'REFUND_RETURN',
    });
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(key?.[14]).toBe('7');
    await waitFor(() => expect(supportMock.list).toHaveBeenCalledTimes(2));
    const notice = await screen.findByTestId('support-notice');
    expect(notice).toHaveTextContent('工单已创建');
    expect(screen.getByTestId('support-created-link')).toHaveAttribute(
      'href',
      '/support/ticket-created',
    );
    expect(screen.queryByTestId('support-create-modal')).not.toBeInTheDocument();
  });

  it('shows ticket detail/messages/citations and appends message with same-key retry', async () => {
    supportMock.addMessage
      .mockRejectedValueOnce(new ApiError({ code: 'STATE_CONFLICT', httpStatus: 409 }))
      .mockResolvedValueOnce({
        id: 'msg-3',
        ticket_id: 'ticket-1',
        sender_type: 'USER',
        content: '补充消息',
        status: 'SENT',
      });
    supportMock.get
      .mockResolvedValueOnce(openTicket)
      .mockResolvedValueOnce({
        ...openTicket,
        messages: [
          ...(openTicket.messages ?? []),
          {
            id: 'msg-3',
            ticket_id: 'ticket-1',
            sender_type: 'USER',
            content: '补充消息',
            status: 'SENT',
          },
        ],
      });
    renderAt('/support/ticket-1');
    expect(await screen.findByTestId('support-detail')).toBeInTheDocument();
    expect(screen.getByTestId('support-detail-status')).toHaveTextContent('待处理');
    expect(screen.getByTestId('support-message-msg-1')).toHaveTextContent('我的订单到哪了');
    expect(screen.getByTestId('support-message-msg-2')).toHaveTextContent('Agent');
    expect(screen.getByTestId('support-message-citations-msg-2')).toHaveTextContent('物流政策');
    expect(screen.getByTestId('support-message-citations-msg-2')).toHaveTextContent('138****8000');
    expect(screen.getByTestId('support-message-citations-msg-2').textContent).not.toContain(
      '13800138000',
    );

    fireEvent.click(screen.getByTestId('support-reply-submit'));
    expect(await screen.findByTestId('support-reply-validation-error')).toHaveTextContent(
      '请输入消息内容',
    );
    expect(supportMock.addMessage).not.toHaveBeenCalled();
    fireEvent.change(screen.getByTestId('support-reply-input'), {
      target: { value: '  补充消息  ' },
    });
    fireEvent.click(screen.getByTestId('support-reply-submit'));
    fireEvent.click(screen.getByTestId('support-reply-submit'));
    await waitFor(() => expect(supportMock.addMessage).toHaveBeenCalledTimes(1));
    const [ticketId, body, key] = supportMock.addMessage.mock.calls[0];
    expect(ticketId).toBe('ticket-1');
    expect(body).toEqual({ content: '补充消息' });
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(await screen.findByTestId('support-reply-error')).toHaveTextContent('当前业务状态');
    expect(supportMock.get).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByTestId('support-reply-submit'));
    await waitFor(() => expect(supportMock.addMessage).toHaveBeenCalledTimes(2));
    expect(supportMock.addMessage.mock.calls[1][2]).toBe(key);
    await waitFor(() => expect(supportMock.get).toHaveBeenCalledTimes(2));
    expect(await screen.findByTestId('support-message-msg-3')).toHaveTextContent('补充消息');
    expect(screen.getByTestId('support-detail-notice')).toHaveTextContent('消息已发送');
  });

  it('hides reply composer for CLOSED ticket and shows not-found state', async () => {
    supportMock.get.mockResolvedValueOnce(closedTicket);
    const first = renderAt('/support/ticket-closed');
    expect(await screen.findByTestId('support-reply-closed')).toHaveTextContent('不可追加消息');
    expect(screen.queryByTestId('support-reply-input')).not.toBeInTheDocument();
    first.unmount();

    supportMock.get.mockRejectedValueOnce(
      new ApiError({ code: 'NOT_FOUND', httpStatus: 404 }),
    );
    renderAt('/support/missing');
    expect(await screen.findByText('工单不存在')).toBeInTheDocument();
  });

  it('lists my notifications, marks read with idempotency and refreshes', async () => {
    notificationsMock.markRead
      .mockRejectedValueOnce(new ApiError({ code: 'STATE_CONFLICT', httpStatus: 409 }))
      .mockResolvedValueOnce({
        ...notificationSent,
        status: 'READ',
        read_at: '2026-12-26T11:00:00',
      });
    notificationsMock.list
      .mockResolvedValueOnce({ items: [notificationSent], total: 1, page: 1, page_size: 20 })
      .mockResolvedValueOnce({
        items: [{ ...notificationSent, status: 'READ', read_at: '2026-12-26T11:00:00' }],
        total: 1,
        page: 1,
        page_size: 20,
      });
    renderAt('/notifications?status=SENT&page=2&sort=created_at');
    expect(await screen.findByTestId('notification-card-notif-1')).toBeInTheDocument();
    expect(notificationsMock.list).toHaveBeenCalledWith(
      { status: 'SENT', page: 2, page_size: 20, sort: 'created_at' },
      expect.anything(),
    );
    expect(screen.getByTestId('notification-card-notif-1')).toHaveTextContent('订单已发货');
    fireEvent.click(screen.getByTestId('mark-read-notif-1'));
    fireEvent.click(screen.getByTestId('mark-read-notif-1'));
    await waitFor(() => expect(notificationsMock.markRead).toHaveBeenCalledTimes(1));
    const [notificationId, key] = notificationsMock.markRead.mock.calls[0];
    expect(notificationId).toBe('notif-1');
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(await screen.findByTestId('mark-read-error-notif-1')).toHaveTextContent(
      '当前业务状态',
    );
    expect(notificationsMock.list).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByTestId('mark-read-notif-1'));
    await waitFor(() => expect(notificationsMock.markRead).toHaveBeenCalledTimes(2));
    expect(notificationsMock.markRead.mock.calls[1][1]).toBe(key);
    await waitFor(() => expect(notificationsMock.list).toHaveBeenCalledTimes(2));
    await waitFor(() =>
      expect(screen.getByTestId('notification-card-notif-1')).toHaveTextContent('已读'),
    );
    expect(screen.queryByTestId('mark-read-notif-1')).not.toBeInTheDocument();
  });
});
