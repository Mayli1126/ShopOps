import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { buildOpsOrdersQuery, opsOrdersApi } from './opsOrders';
import { clearAccessToken, setAccessToken } from '@/auth/tokenMemory';
import { clearRequestStoreId, setRequestStoreId } from '@/auth/storeContext';

function ok<T>(data: T, status = 200): Response {
  return new Response(
    JSON.stringify({ code: 'OK', message: 'success', data, trace_id: 't', request_id: 'r' }),
    { status, headers: { 'Content-Type': 'application/json' } },
  );
}

const page = <T,>(items: T[]) => ({ items, total: items.length, page: 1, page_size: 20 });
const order = { id: 'order-1', order_source: 'NORMAL', status: 'PAID', payable_cents: 100 };
const logistics = { id: 'logistics-1', order_id: 'order-1', tracking_no: 'T-1', status: 'CREATED', events: [] };

describe('ops orders API (D23)', () => {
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

  it('builds list query with enums/paging/created_at whitelist', () => {
    expect(
      buildOpsOrdersQuery({
        status: 'PAID',
        risk_level: 'HIGH',
        page: 2,
        page_size: 20,
        sort: 'created_at',
      }),
    ).toBe('/api/ops/orders?status=PAID&risk_level=HIGH&page=2&page_size=20&sort=created_at');
    expect(buildOpsOrdersQuery({ sort: 'expires_at' as never })).toBe('/api/ops/orders');
  });

  it('lists/gets/ships with X-Store-Id and explicit idempotency key', async () => {
    fetchMock.mockResolvedValueOnce(ok(page([order])));
    await opsOrdersApi.list({ status: 'PAID', page: 1, page_size: 20, sort: '-created_at' });
    let [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toContain('/api/ops/orders?');
    let headers = init.headers as Record<string, string>;
    expect(headers['X-Store-Id']).toBe('store-1');
    expect(headers.Authorization).toBe('Bearer ops-token');

    fetchMock.mockResolvedValueOnce(ok(order));
    await opsOrdersApi.get('order-1');
    [url, init] = fetchMock.mock.calls[1] as [string, RequestInit];
    expect(url).toBe('/api/ops/orders/order-1');
    expect((init.headers as Record<string, string>)['X-Store-Id']).toBe('store-1');

    fetchMock.mockResolvedValueOnce(ok(logistics));
    await opsOrdersApi.ship('order-1', { carrier: ' MOCK ' }, 'idem-ship-1');
    [url, init] = fetchMock.mock.calls[2] as [string, RequestInit];
    expect(url).toBe('/api/ops/orders/order-1/ship');
    expect(init.method).toBe('POST');
    expect(JSON.parse(String(init.body))).toEqual({ carrier: ' MOCK ' });
    headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-ship-1');
    expect(headers['X-Store-Id']).toBe('store-1');
  });

  it('gets ops logistics and triggers typed mock logistics event without callbacks', async () => {
    fetchMock.mockResolvedValueOnce(ok(logistics));
    await opsOrdersApi.getLogistics('order-1');
    let [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/ops/orders/order-1/logistics');
    expect((init.headers as Record<string, string>)['X-Store-Id']).toBe('store-1');

    fetchMock.mockResolvedValueOnce(
      ok({
        callback_id: 'cb-1',
        order_id: 'order-1',
        logistics_id: 'logistics-1',
        tracking_no: 'T-1',
        event_code: 'IN_TRANSIT',
        event_time: '2026-12-25T10:00:00',
        logistics_status: 'IN_TRANSIT',
        order_status: 'SHIPPED',
        outcome: 'PROCESSED',
      }),
    );
    await opsOrdersApi.triggerMockLogisticsEvent(
      'order-1',
      { event_code: 'IN_TRANSIT', description: ' demo ' },
      'idem-mock-1',
    );
    [url, init] = fetchMock.mock.calls[1] as [string, RequestInit];
    expect(url).toBe('/api/ops/orders/order-1/logistics/mock-event');
    expect(JSON.parse(String(init.body))).toEqual({
      event_code: 'IN_TRANSIT',
      description: 'demo',
    });
    const headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-mock-1');
    expect(headers['X-Store-Id']).toBe('store-1');
    expect(url).not.toContain('/api/callbacks/logistics');
  });
});
