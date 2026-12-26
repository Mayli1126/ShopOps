import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { buildAnomalyListQuery, opsAnomaliesApi } from './anomalies';
import { auditApi, buildAuditLogsQuery } from './audit';
import { clearAccessToken, setAccessToken } from '@/auth/tokenMemory';
import { clearRequestStoreId, setRequestStoreId } from '@/auth/storeContext';

function ok<T>(data: T, status = 200): Response {
  return new Response(
    JSON.stringify({ code: 'OK', message: 'success', data, trace_id: 't', request_id: 'r' }),
    { status, headers: { 'Content-Type': 'application/json' } },
  );
}

const ticket = {
  id: 'anomaly-1',
  store_id: 'store-1',
  anomaly_type: 'LATE_SHIPMENT',
  scope_type: 'ORDER',
  scope_id: 'order-1',
  order_id: 'order-1',
  risk_level: 'HIGH',
  priority: 'P1',
  status: 'OPEN',
};
const action = { id: 'action-1', ticket_id: 'anomaly-1', action_type: 'EXPEDITE_WAREHOUSE', status: 'EXECUTED' };
const log = {
  id: 'log-1',
  store_id: 'store-1',
  actor_type: 'USER',
  source: 'OPS_API',
  biz_type: 'order',
  biz_id: 'order-1',
  action: 'ORDER_SHIPPED',
};
const page = <T,>(item: T) => ({ items: [item], total: 1, page: 1, page_size: 20 });

describe('anomalies & audit API (D26)', () => {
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

  it('builds anomaly/audit queries with filters, paging and sort whitelist', () => {
    expect(
      buildAnomalyListQuery({
        from: '2026-12-01T00:00:00Z',
        to: '2026-12-31T23:59:59Z',
        status: 'OPEN',
        anomaly_type: 'LATE_SHIPMENT',
        risk_level: 'HIGH',
        priority: 'P1',
        page: 2,
        page_size: 50,
        sort: 'created_at',
      }),
    ).toBe('/api/ops/order-anomalies?from=2026-12-01T00%3A00%3A00Z&to=2026-12-31T23%3A59%3A59Z&status=OPEN&anomaly_type=LATE_SHIPMENT&risk_level=HIGH&priority=P1&page=2&page_size=50&sort=created_at');
    expect(buildAnomalyListQuery({ sort: 'bad' as never, page: 0 })).toBe(
      '/api/ops/order-anomalies',
    );
    expect(
      buildAuditLogsQuery({
        biz_type: ' order ',
        biz_id: 'order-1',
        action: 'SHIP',
        actor_type: 'USER',
        actor_id: 'user-1',
        trace_id: 'trace-1',
        from: '2026-12-01',
        to: '2026-12-31',
        page: 2,
        page_size: 50,
        sort: 'created_at',
      }),
    ).toBe('/api/ops/audit-logs?biz_type=order&biz_id=order-1&action=SHIP&actor_type=USER&actor_id=user-1&trace_id=trace-1&from=2026-12-01&to=2026-12-31&page=2&page_size=50&sort=created_at');
    expect(buildAuditLogsQuery({ sort: 'bad' as never })).toBe('/api/ops/audit-logs');
  });

  it('lists/gets/scans/acks/takes over/closes/plans/executes anomalies with store scope and keys', async () => {
    fetchMock.mockResolvedValueOnce(ok(page(ticket)));
    await opsAnomaliesApi.list({ status: 'OPEN', page: 1 });
    let [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/ops/order-anomalies?status=OPEN&page=1');
    let headers = init.headers as Record<string, string>;
    expect(headers['X-Store-Id']).toBe('store-1');
    expect(headers.Authorization).toBe('Bearer ops-token');

    fetchMock.mockResolvedValueOnce(ok(ticket));
    await opsAnomaliesApi.get('anomaly-1');
    [url, init] = fetchMock.mock.calls[1] as [string, RequestInit];
    expect(url).toBe('/api/ops/order-anomalies/anomaly-1');

    fetchMock.mockResolvedValueOnce(ok({ id: 'scan-1', status: 'ACCEPTED' }, 202));
    await opsAnomaliesApi.scan({ scope: 'ORDER' }, 'idem-scan-1');
    [url, init] = fetchMock.mock.calls[2] as [string, RequestInit];
    expect(url).toBe('/api/ops/order-anomalies/scan');
    expect(init.method).toBe('POST');
    expect(JSON.parse(String(init.body))).toEqual({ scope: 'ORDER' });
    headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-scan-1');
    expect(headers['X-Store-Id']).toBe('store-1');

    fetchMock.mockResolvedValueOnce(ok({ ...ticket, status: 'ANALYZING' }));
    await opsAnomaliesApi.ack('anomaly-1', 'idem-ack-1');
    [url, init] = fetchMock.mock.calls[3] as [string, RequestInit];
    expect(url).toBe('/api/ops/order-anomalies/anomaly-1/ack');
    expect(init.method).toBe('POST');
    expect(init.body).toBeUndefined();
    headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-ack-1');

    fetchMock.mockResolvedValueOnce(ok({ ...ticket, status: 'MANUAL' }));
    await opsAnomaliesApi.manualTakeover('anomaly-1', { reason: ' 需人工 ' }, 'idem-takeover-1');
    [url, init] = fetchMock.mock.calls[4] as [string, RequestInit];
    expect(url).toBe('/api/ops/order-anomalies/anomaly-1/manual-takeover');
    expect(JSON.parse(String(init.body))).toEqual({ reason: ' 需人工 ' });
    headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-takeover-1');

    fetchMock.mockResolvedValueOnce(ok({ ...ticket, status: 'CLOSED' }));
    await opsAnomaliesApi.close('anomaly-1', { reason: ' 已关闭 ' }, 'idem-close-1');
    [url, init] = fetchMock.mock.calls[5] as [string, RequestInit];
    expect(url).toBe('/api/ops/order-anomalies/anomaly-1/close');
    expect(JSON.parse(String(init.body))).toEqual({ reason: ' 已关闭 ' });

    fetchMock.mockResolvedValueOnce(ok({ ...ticket, plan_json: { steps: [] } }));
    await opsAnomaliesApi.savePlan('anomaly-1', { plan_json: { steps: ['A'] } }, 'idem-plan-1');
    [url, init] = fetchMock.mock.calls[6] as [string, RequestInit];
    expect(url).toBe('/api/ops/order-anomalies/anomaly-1/plan');
    expect(JSON.parse(String(init.body))).toEqual({ plan_json: { steps: ['A'] } });
    headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-plan-1');
    expect(headers['X-Store-Id']).toBe('store-1');

    fetchMock.mockResolvedValueOnce(ok(action));
    await opsAnomaliesApi.executeAction(
      'anomaly-1',
      {
        action_type: 'EXPEDITE_WAREHOUSE',
        params: { order_id: 'order-1', anomaly_id: 'anomaly-1', reason: ' 催仓 ' },
      },
      'idem-action-1',
    );
    [url, init] = fetchMock.mock.calls[7] as [string, RequestInit];
    expect(url).toBe('/api/ops/order-anomalies/anomaly-1/actions');
    expect(JSON.parse(String(init.body))).toEqual({
      action_type: 'EXPEDITE_WAREHOUSE',
      params: { order_id: 'order-1', anomaly_id: 'anomaly-1', reason: ' 催仓 ' },
    });
    headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-action-1');
    expect(headers['X-Store-Id']).toBe('store-1');
  });

  it('queries audit logs with X-Store-Id and filters', async () => {
    fetchMock.mockResolvedValueOnce(ok(page(log)));
    await auditApi.list({ biz_type: 'order', page: 1, page_size: 20, sort: '-created_at' });
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/ops/audit-logs?biz_type=order&page=1&page_size=20&sort=-created_at');
    const headers = init.headers as Record<string, string>;
    expect(headers['X-Store-Id']).toBe('store-1');
    expect(headers.Authorization).toBe('Bearer ops-token');
  });
});
