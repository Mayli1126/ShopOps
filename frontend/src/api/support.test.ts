import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  buildOpsSupportTicketsQuery,
  buildSupportTicketsQuery,
  consumerSupportApi,
  opsSupportApi,
} from './support';
import {
  buildNotificationsQuery,
  buildOpsNotificationsQuery,
  notificationsApi,
  opsNotificationsApi,
} from './notifications';
import { clearAccessToken, setAccessToken } from '@/auth/tokenMemory';
import { clearRequestStoreId, setRequestStoreId } from '@/auth/storeContext';

function ok<T>(data: T, status = 200): Response {
  return new Response(
    JSON.stringify({ code: 'OK', message: 'success', data, trace_id: 't', request_id: 'r' }),
    { status, headers: { 'Content-Type': 'application/json' } },
  );
}

const ticket = {
  id: 'ticket-1',
  store_id: 'store-1',
  user_id: 'user-1',
  status: 'OPEN',
};
const message = { id: 'msg-1', ticket_id: 'ticket-1', sender_type: 'STAFF', content: '回复', status: 'SENT' };
const notification = {
  id: 'notif-1',
  store_id: 'store-1',
  audience: 'USER',
  notification_type: 'ORDER',
  title: '标题',
  content: '内容',
  status: 'SENT',
};
const page = <T,>(item: T) => ({ items: [item], total: 1, page: 1, page_size: 20 });

describe('support & notifications API (D26)', () => {
  let fetchMock: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    clearAccessToken();
    clearRequestStoreId();
    setAccessToken('token-1');
    setRequestStoreId('store-1');
    fetchMock = vi.fn();
    vi.stubGlobal('fetch', fetchMock);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    clearAccessToken();
    clearRequestStoreId();
  });

  it('builds support/notification queries with filters and paging', () => {
    expect(buildSupportTicketsQuery({ page: 2, page_size: 50, sort: 'created_at' })).toBe(
      '/api/mall/support/tickets?page=2&page_size=50&sort=created_at',
    );
    expect(
      buildOpsSupportTicketsQuery({
        status: 'OPEN',
        priority: 'P1',
        intent: 'LOGISTICS',
        page: 2,
        page_size: 20,
        sort: 'created_at',
      }),
    ).toBe('/api/ops/support/tickets?status=OPEN&priority=P1&intent=LOGISTICS&page=2&page_size=20&sort=created_at');
    expect(buildNotificationsQuery({ status: 'SENT', page: 1, sort: '-created_at' })).toBe(
      '/api/mall/notifications?status=SENT&page=1&sort=-created_at',
    );
    expect(buildOpsNotificationsQuery({ page: 2, sort: 'created_at' })).toBe(
      '/api/ops/notifications?page=2&sort=created_at',
    );
    expect(buildOpsNotificationsQuery({ sort: 'bad' as never })).toBe('/api/ops/notifications');
  });

  it('calls consumer support endpoints without X-Store-Id and explicit message key', async () => {
    fetchMock.mockResolvedValueOnce(ok(page(ticket)));
    await consumerSupportApi.list({ page: 1, page_size: 20 });
    let [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/mall/support/tickets?page=1&page_size=20');
    let headers = init.headers as Record<string, string>;
    expect(headers['X-Store-Id']).toBeUndefined();
    expect(headers.Authorization).toBe('Bearer token-1');

    fetchMock.mockResolvedValueOnce(ok(ticket, 201));
    await consumerSupportApi.create(
      { order_id: 'order-1', intent: 'LOGISTICS', content: ' 物流不动 ' },
      'idem-ticket-1',
    );
    [url, init] = fetchMock.mock.calls[1] as [string, RequestInit];
    expect(url).toBe('/api/mall/support/tickets');
    expect(init.method).toBe('POST');
    expect(JSON.parse(String(init.body))).toEqual({
      order_id: 'order-1',
      intent: 'LOGISTICS',
      content: ' 物流不动 ',
    });
    headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-ticket-1');
    expect(headers['X-Store-Id']).toBeUndefined();

    fetchMock.mockResolvedValueOnce(ok(ticket));
    await consumerSupportApi.get('ticket-1');
    [url, init] = fetchMock.mock.calls[2] as [string, RequestInit];
    expect(url).toBe('/api/mall/support/tickets/ticket-1');
    expect((init.headers as Record<string, string>)['X-Store-Id']).toBeUndefined();

    fetchMock.mockResolvedValueOnce(ok(message));
    await consumerSupportApi.addMessage('ticket-1', { content: ' 补充 ' }, 'idem-msg-1');
    [url, init] = fetchMock.mock.calls[3] as [string, RequestInit];
    expect(url).toBe('/api/mall/support/tickets/ticket-1/messages');
    expect(init.method).toBe('POST');
    expect(JSON.parse(String(init.body))).toEqual({ content: ' 补充 ' });
    headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-msg-1');
    expect(headers['X-Store-Id']).toBeUndefined();
  });

  it('calls ops support endpoints with X-Store-Id, bodies and keys', async () => {
    fetchMock.mockResolvedValueOnce(ok(page(ticket)));
    await opsSupportApi.list({ status: 'OPEN', page: 1 });
    let [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/ops/support/tickets?status=OPEN&page=1');
    expect((init.headers as Record<string, string>)['X-Store-Id']).toBe('store-1');

    fetchMock.mockResolvedValueOnce(ok(ticket));
    await opsSupportApi.get('ticket-1');
    [url, init] = fetchMock.mock.calls[1] as [string, RequestInit];
    expect(url).toBe('/api/ops/support/tickets/ticket-1');

    fetchMock.mockResolvedValueOnce(ok(message));
    await opsSupportApi.sendMessage('ticket-1', { content: ' 回复 ' }, 'idem-ops-msg-1');
    [url, init] = fetchMock.mock.calls[2] as [string, RequestInit];
    expect(url).toBe('/api/ops/support/tickets/ticket-1/messages');
    expect(JSON.parse(String(init.body))).toEqual({ content: ' 回复 ' });
    let headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-ops-msg-1');
    expect(headers['X-Store-Id']).toBe('store-1');

    fetchMock.mockResolvedValueOnce(ok(ticket));
    await opsSupportApi.assign('ticket-1', { assignee_id: 'user-2' }, 'idem-assign-1');
    [url, init] = fetchMock.mock.calls[3] as [string, RequestInit];
    expect(url).toBe('/api/ops/support/tickets/ticket-1/assign');
    expect(JSON.parse(String(init.body))).toEqual({ assignee_id: 'user-2' });
    headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-assign-1');
    expect(headers['X-Store-Id']).toBe('store-1');

    fetchMock.mockResolvedValueOnce(ok(ticket));
    await opsSupportApi.transfer('ticket-1', { reason: ' 复杂问题 ' }, 'idem-transfer-1');
    [url, init] = fetchMock.mock.calls[4] as [string, RequestInit];
    expect(url).toBe('/api/ops/support/tickets/ticket-1/transfer');
    expect(JSON.parse(String(init.body))).toEqual({ reason: ' 复杂问题 ' });

    fetchMock.mockResolvedValueOnce(ok(ticket));
    await opsSupportApi.resolve('ticket-1', { reason: ' 已解决 ' }, 'idem-resolve-1');
    [url, init] = fetchMock.mock.calls[5] as [string, RequestInit];
    expect(url).toBe('/api/ops/support/tickets/ticket-1/resolve');
    expect(JSON.parse(String(init.body))).toEqual({ reason: ' 已解决 ' });

    fetchMock.mockResolvedValueOnce(ok(ticket));
    await opsSupportApi.close('ticket-1', { reason: ' 关闭原因 ' }, 'idem-close-1');
    [url, init] = fetchMock.mock.calls[6] as [string, RequestInit];
    expect(url).toBe('/api/ops/support/tickets/ticket-1/close');
    expect(JSON.parse(String(init.body))).toEqual({ reason: ' 关闭原因 ' });
  });

  it('lists and marks notifications read for consumer and ops with correct store scope', async () => {
    fetchMock.mockResolvedValueOnce(ok(page(notification)));
    await notificationsApi.list({ status: 'SENT', page: 1 });
    let [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/mall/notifications?status=SENT&page=1');
    expect((init.headers as Record<string, string>)['X-Store-Id']).toBeUndefined();

    fetchMock.mockResolvedValueOnce(ok({ ...notification, status: 'READ' }));
    await notificationsApi.markRead('notif-1', 'idem-read-1');
    [url, init] = fetchMock.mock.calls[1] as [string, RequestInit];
    expect(url).toBe('/api/mall/notifications/notif-1/read');
    expect(init.method).toBe('POST');
    expect((init.headers as Record<string, string>)['Idempotency-Key']).toBe('idem-read-1');
    expect((init.headers as Record<string, string>)['X-Store-Id']).toBeUndefined();

    fetchMock.mockResolvedValueOnce(ok(page({ ...notification, audience: 'STORE_OPS' })));
    await opsNotificationsApi.list({ page: 1 });
    [url, init] = fetchMock.mock.calls[2] as [string, RequestInit];
    expect(url).toBe('/api/ops/notifications?page=1');
    expect((init.headers as Record<string, string>)['X-Store-Id']).toBe('store-1');

    fetchMock.mockResolvedValueOnce(ok({ ...notification, status: 'READ' }));
    await opsNotificationsApi.markRead('notif-1', 'idem-ops-read-1');
    [url, init] = fetchMock.mock.calls[3] as [string, RequestInit];
    expect(url).toBe('/api/ops/notifications/notif-1/read');
    const headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-ops-read-1');
    expect(headers['X-Store-Id']).toBe('store-1');
  });
});
