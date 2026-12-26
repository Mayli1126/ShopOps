import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  buildOpsInventoryAlertsQuery,
  buildOpsInventoryPoliciesQuery,
  buildOpsInventoryQuery,
  buildOpsPurchaseOrdersQuery,
  opsInventoryApi,
} from './opsInventory';
import { clearAccessToken, setAccessToken } from '@/auth/tokenMemory';
import { clearRequestStoreId, setRequestStoreId } from '@/auth/storeContext';

function ok<T>(data: T, status = 200): Response {
  return new Response(
    JSON.stringify({ code: 'OK', message: 'success', data, trace_id: 't', request_id: 'r' }),
    { status, headers: { 'Content-Type': 'application/json' } },
  );
}

const inventory = {
  sku_id: 'sku-1',
  on_hand: 10,
  reserved: 2,
  locked: 1,
  available: 7,
  version: 2,
};
const alert = { id: 'alert-1', sku_id: 'sku-1', alert_type: 'LOW_STOCK', status: 'OPEN', severity: 'HIGH', evidence_json: {} };
const policy = { sku_id: 'sku-1', safety_stock: 10, lead_time_days: 7, safety_cover_days: 3, near_stockout_days: 3, slow_moving_days: 30, slow_moving_min_available: 20, version: 2 };
const order = { id: 'po-1', sku_id: 'sku-1', quantity: 100, received_quantity: 30, status: 'PARTIALLY_RECEIVED' };
const page = <T,>(item: T) => ({ items: [item], total: 1, page: 1, page_size: 20 });

describe('ops inventory/purchase API (D25)', () => {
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

  it('builds inventory/alert/policy/purchase-order queries with whitelisted params', () => {
    expect(
      buildOpsInventoryQuery({ sku_id: ' sku-1 ', status: 'LOW_STOCK', page: 2, sort: 'created_at' }),
    ).toBe('/api/ops/inventory?sku_id=sku-1&status=LOW_STOCK&page=2&sort=created_at');
    expect(buildOpsInventoryQuery({ sort: 'bad' as never, page: 0, page_size: 0 })).toBe(
      '/api/ops/inventory',
    );
    expect(
      buildOpsInventoryAlertsQuery({
        status: 'OPEN',
        alert_type: 'OUT_OF_STOCK',
        sku_id: 'sku-1',
        page: 2,
        page_size: 50,
        sort: 'created_at',
      }),
    ).toBe('/api/ops/inventory/alerts?status=OPEN&alert_type=OUT_OF_STOCK&sku_id=sku-1&page=2&page_size=50&sort=created_at');
    expect(buildOpsInventoryPoliciesQuery({ sku_id: 'sku-1', page: 1, page_size: 20 })).toBe(
      '/api/ops/inventory/policies?sku_id=sku-1&page=1&page_size=20',
    );
    expect(buildOpsInventoryPoliciesQuery({ sku_id: 'sku-1' })).toBe(
      '/api/ops/inventory/policies?sku_id=sku-1',
    );
    expect(
      buildOpsPurchaseOrdersQuery({ status: 'ORDERED', sku_id: 'sku-1', page: 1, sort: 'created_at' }),
    ).toBe('/api/ops/purchase-orders?status=ORDERED&sku_id=sku-1&page=1&sort=created_at');
    expect(buildOpsPurchaseOrdersQuery({ sort: 'updated_at' as never })).toBe(
      '/api/ops/purchase-orders',
    );
  });

  it('lists/gets inventory and policies with X-Store-Id', async () => {
    fetchMock.mockResolvedValueOnce(ok(page(inventory)));
    await opsInventoryApi.listInventory({ status: 'LOW_STOCK', page: 1, page_size: 20 });
    let [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/ops/inventory?status=LOW_STOCK&page=1&page_size=20');
    let headers = init.headers as Record<string, string>;
    expect(headers['X-Store-Id']).toBe('store-1');
    expect(headers.Authorization).toBe('Bearer ops-token');

    fetchMock.mockResolvedValueOnce(ok(inventory));
    await opsInventoryApi.getInventory('sku-1');
    [url, init] = fetchMock.mock.calls[1] as [string, RequestInit];
    expect(url).toBe('/api/ops/inventory/sku-1');
    expect((init.headers as Record<string, string>)['X-Store-Id']).toBe('store-1');

    fetchMock.mockResolvedValueOnce(ok(page(policy)));
    await opsInventoryApi.listPolicies({ sku_id: 'sku-1', page: 1, page_size: 20 });
    [url, init] = fetchMock.mock.calls[2] as [string, RequestInit];
    expect(url).toBe('/api/ops/inventory/policies?sku_id=sku-1&page=1&page_size=20');
    expect((init.headers as Record<string, string>)['X-Store-Id']).toBe('store-1');

    fetchMock.mockResolvedValueOnce(ok(page(order)));
    await opsInventoryApi.listPurchaseOrders({ status: 'PARTIALLY_RECEIVED', page: 1 });
    [url, init] = fetchMock.mock.calls[3] as [string, RequestInit];
    expect(url).toBe('/api/ops/purchase-orders?status=PARTIALLY_RECEIVED&page=1');
    headers = init.headers as Record<string, string>;
    expect(headers['X-Store-Id']).toBe('store-1');
  });

  it('acks/closes alerts, updates policy and receives purchase order with keys/store header', async () => {
    fetchMock.mockResolvedValueOnce(ok({ ...alert, status: 'ACKNOWLEDGED' }));
    await opsInventoryApi.ackAlert('alert-1', 'idem-ack-1');
    let [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/ops/inventory/alerts/alert-1/ack');
    expect(init.method).toBe('POST');
    expect(init.body).toBeUndefined();
    let headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-ack-1');
    expect(headers['X-Store-Id']).toBe('store-1');

    fetchMock.mockResolvedValueOnce(ok({ ...alert, status: 'CLOSED' }));
    await opsInventoryApi.closeAlert('alert-1', { reason: ' 人工校准 ' }, 'idem-close-1');
    [url, init] = fetchMock.mock.calls[1] as [string, RequestInit];
    expect(url).toBe('/api/ops/inventory/alerts/alert-1/close');
    expect(init.method).toBe('POST');
    expect(JSON.parse(String(init.body))).toEqual({ reason: ' 人工校准 ' });
    headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-close-1');
    expect(headers['X-Store-Id']).toBe('store-1');

    const policyBody = {
      safety_stock: 20,
      lead_time_days: 5,
      safety_cover_days: 2,
      near_stockout_days: 4,
      slow_moving_days: 45,
      slow_moving_min_available: 15,
      expected_version: 2,
    };
    fetchMock.mockResolvedValueOnce(ok({ ...policy, ...policyBody, version: 3 }));
    await opsInventoryApi.updatePolicy('sku-1', policyBody, 'idem-policy-1');
    [url, init] = fetchMock.mock.calls[2] as [string, RequestInit];
    expect(url).toBe('/api/ops/inventory/policies/sku-1');
    expect(init.method).toBe('PUT');
    expect(JSON.parse(String(init.body))).toEqual(policyBody);
    headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-policy-1');
    expect(headers['X-Store-Id']).toBe('store-1');

    fetchMock.mockResolvedValueOnce(ok({ ...order, received_quantity: 50, status: 'PARTIALLY_RECEIVED' }, 201));
    await opsInventoryApi.receivePurchaseOrder(
      'po-1',
      { quantity: 20, note: ' 第一批 ' },
      'idem-receipt-1',
    );
    [url, init] = fetchMock.mock.calls[3] as [string, RequestInit];
    expect(url).toBe('/api/ops/purchase-orders/po-1/receipts');
    expect(init.method).toBe('POST');
    expect(JSON.parse(String(init.body))).toEqual({ quantity: 20, note: ' 第一批 ' });
    headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-receipt-1');
    expect(headers['X-Store-Id']).toBe('store-1');
  });
});
