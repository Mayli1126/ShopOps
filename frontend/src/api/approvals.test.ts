import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { buildApprovalEventsQuery, buildApprovalListQuery, approvalsApi } from './approvals';
import { clearAccessToken, setAccessToken } from '@/auth/tokenMemory';
import { clearRequestStoreId, setRequestStoreId } from '@/auth/storeContext';

function ok<T>(data: T, status = 200): Response {
  return new Response(
    JSON.stringify({ code: 'OK', message: 'success', data, trace_id: 't', request_id: 'r' }),
    { status, headers: { 'Content-Type': 'application/json' } },
  );
}

const page = <T,>(items: T[]) => ({ items, total: items.length, page: 1, page_size: 20 });
const approval = {
  id: 'approval-1',
  store_id: 'store-1',
  approval_mode: 'APPROVAL',
  action_type: 'PUBLISH_PRODUCT',
  status: 'PENDING',
  request_key: 'request-key',
};
const decision = { approval_id: 'approval-1', status: 'APPROVED', executed: false };

describe('approvals API', () => {
  let fetchMock: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    clearAccessToken();
    clearRequestStoreId();
    setAccessToken('ops-token');
    setRequestStoreId('store-1');
    fetchMock = vi.fn();
    vi.stubGlobal('fetch', fetchMock);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    clearAccessToken();
    clearRequestStoreId();
  });

  it('builds approval list/events queries with defaults and whitelist sort', () => {
    expect(buildApprovalListQuery()).toBe('/api/ops/approvals');
    expect(
      buildApprovalListQuery({
        status: 'PENDING',
        mode: 'APPROVAL',
        biz_type: 'product',
        page: 2,
        page_size: 20,
        sort: 'created_at',
      }),
    ).toBe('/api/ops/approvals?status=PENDING&mode=APPROVAL&biz_type=product&page=2&page_size=20&sort=created_at');
    expect(buildApprovalListQuery({ sort: 'expires_at' as never })).toBe('/api/ops/approvals');
    expect(buildApprovalEventsQuery('approval-1')).toBe('/api/ops/approvals/approval-1/events');
    expect(buildApprovalEventsQuery('approval-1', { page: 2, page_size: 100 })).toBe(
      '/api/ops/approvals/approval-1/events?page=2&page_size=100',
    );
  });

  it('lists/detail/events with bearer auth, X-Store-Id and pagination params', async () => {
    fetchMock.mockResolvedValueOnce(ok(page([approval])));
    await approvalsApi.listApprovals({
      status: 'PENDING',
      mode: 'APPROVAL',
      biz_type: 'product',
      page: 1,
      page_size: 20,
      sort: '-created_at',
    });
    let [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe(
      '/api/ops/approvals?status=PENDING&mode=APPROVAL&biz_type=product&page=1&page_size=20&sort=-created_at',
    );
    let headers = init.headers as Record<string, string>;
    expect(headers.Authorization).toBe('Bearer ops-token');
    expect(headers['X-Store-Id']).toBe('store-1');
    expect(init.credentials).toBe('include');

    fetchMock.mockResolvedValueOnce(ok(approval));
    await approvalsApi.getApproval('approval-1');
    [url, init] = fetchMock.mock.calls[1] as [string, RequestInit];
    expect(url).toBe('/api/ops/approvals/approval-1');
    headers = init.headers as Record<string, string>;
    expect(headers['X-Store-Id']).toBe('store-1');

    fetchMock.mockResolvedValueOnce(ok(page([])));
    await approvalsApi.listApprovalEvents('approval-1', { page: 1, page_size: 100 });
    [url, init] = fetchMock.mock.calls[2] as [string, RequestInit];
    expect(url).toBe('/api/ops/approvals/approval-1/events?page=1&page_size=100');
    headers = init.headers as Record<string, string>;
    expect(headers['X-Store-Id']).toBe('store-1');
    expect(headers['X-Trace-Id']).toBeTruthy();
  });

  it('sends decision requests with required bodies, idempotency keys and store header', async () => {
    fetchMock
      .mockResolvedValueOnce(ok(decision))
      .mockResolvedValueOnce(ok(decision))
      .mockResolvedValueOnce(ok(decision))
      .mockResolvedValueOnce(ok(decision))
      .mockResolvedValueOnce(ok(decision));

    await approvalsApi.approve('approval-1', { comment: '同意' }, 'key-approve');
    await approvalsApi.confirm('approval-1', {}, 'key-confirm');
    await approvalsApi.reject('approval-1', { reason: '不合规' }, 'key-reject');
    await approvalsApi.requestRevision('approval-1', { reason: '补充证据' }, 'key-revision');
    await approvalsApi.cancel('approval-1', { reason: '不再需要' }, 'key-cancel');

    const expected = [
      ['/api/ops/approvals/approval-1/approve', 'key-approve', { comment: '同意' }],
      ['/api/ops/approvals/approval-1/confirm', 'key-confirm', {}],
      ['/api/ops/approvals/approval-1/reject', 'key-reject', { reason: '不合规' }],
      ['/api/ops/approvals/approval-1/request-revision', 'key-revision', { reason: '补充证据' }],
      ['/api/ops/approvals/approval-1/cancel', 'key-cancel', { reason: '不再需要' }],
    ];
    expected.forEach(([url, key, body], index) => {
      const [actualUrl, init] = fetchMock.mock.calls[index] as [string, RequestInit];
      const headers = init.headers as Record<string, string>;
      expect(actualUrl).toBe(url);
      expect(init.method).toBe('POST');
      expect(headers['Idempotency-Key']).toBe(key);
      expect(headers['X-Store-Id']).toBe('store-1');
      expect(JSON.parse(String(init.body))).toEqual(body);
    });
  });
});
