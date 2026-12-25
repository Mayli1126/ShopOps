import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { buildOpsRefundsQuery, refundsApi } from './refunds';
import { clearAccessToken, setAccessToken } from '@/auth/tokenMemory';
import { clearRequestStoreId, setRequestStoreId } from '@/auth/storeContext';

function ok<T>(data: T, status = 200): Response {
  return new Response(
    JSON.stringify({ code: 'OK', message: 'success', data, trace_id: 't', request_id: 'r' }),
    { status, headers: { 'Content-Type': 'application/json' } },
  );
}

const refund = {
  id: 'refund-1',
  order_id: 'order-1',
  refund_type: 'RETURN_REFUND',
  status: 'AWAITING_RETURN',
  amount_cents: 1000,
};
const page = { items: [refund], total: 1, page: 1, page_size: 20 };
const returnOrder = {
  id: 'return-1',
  refund_id: 'refund-1',
  status: 'CREATED',
};

describe('refunds API (D24)', () => {
  let fetchMock: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    clearAccessToken();
    clearRequestStoreId();
    setAccessToken('consumer-token');
    setRequestStoreId('store-1');
    fetchMock = vi.fn();
    vi.stubGlobal('fetch', fetchMock);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    clearAccessToken();
    clearRequestStoreId();
  });

  it('builds ops refunds query with whitelisted sort and positive paging only', () => {
    expect(
      buildOpsRefundsQuery({
        from: ' 2026-12-01T00:00:00Z ',
        to: '2026-12-31T23:59:59Z',
        status: 'PENDING_APPROVAL',
        refund_type: 'RETURN_REFUND',
        page: 2,
        page_size: 20,
        sort: 'created_at',
      }),
    ).toBe(
      '/api/ops/refunds?from=2026-12-01T00%3A00%3A00Z&to=2026-12-31T23%3A59%3A59Z&status=PENDING_APPROVAL&refund_type=RETURN_REFUND&page=2&page_size=20&sort=created_at',
    );
    expect(buildOpsRefundsQuery({ page: 0, page_size: -1, sort: 'updated_at' as never })).toBe(
      '/api/ops/refunds',
    );
  });

  it('submits consumer refund request/cancel/return-shipment without X-Store-Id and with explicit keys', async () => {
    fetchMock.mockResolvedValueOnce(ok(refund, 202));
    await refundsApi.createRefundRequest(
      'order-1',
      {
        refund_type: 'RETURN_REFUND',
        items: [{ order_item_id: 'item-1' }],
        reason_code: 'QUALITY_ISSUE',
        reason_text: ' 有瑕疵 ',
      },
      'idem-refund-create-1',
    );
    let [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/mall/orders/order-1/refund-requests');
    expect(init.method).toBe('POST');
    expect(JSON.parse(String(init.body))).toEqual({
      refund_type: 'RETURN_REFUND',
      items: [{ order_item_id: 'item-1' }],
      reason_code: 'QUALITY_ISSUE',
      reason_text: ' 有瑕疵 ',
    });
    let headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-refund-create-1');
    expect(headers['X-Store-Id']).toBeUndefined();
    expect(headers.Authorization).toBe('Bearer consumer-token');

    fetchMock.mockResolvedValueOnce(ok(refund));
    await refundsApi.getRefund('refund-1');
    [url, init] = fetchMock.mock.calls[1] as [string, RequestInit];
    expect(url).toBe('/api/mall/refunds/refund-1');
    headers = init.headers as Record<string, string>;
    expect(headers['X-Store-Id']).toBeUndefined();

    fetchMock.mockResolvedValueOnce(ok(refund));
    await refundsApi.cancelRefund('refund-1', 'idem-refund-cancel-1');
    [url, init] = fetchMock.mock.calls[2] as [string, RequestInit];
    expect(url).toBe('/api/mall/refunds/refund-1/cancel');
    expect(init.method).toBe('POST');
    expect(init.body).toBeUndefined();
    headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-refund-cancel-1');
    expect(headers['X-Store-Id']).toBeUndefined();

    fetchMock.mockResolvedValueOnce(ok(returnOrder));
    await refundsApi.submitReturnShipment(
      'refund-1',
      { tracking_no: 'RET-1' },
      'idem-refund-return-1',
    );
    [url, init] = fetchMock.mock.calls[3] as [string, RequestInit];
    expect(url).toBe('/api/mall/refunds/refund-1/return-shipment');
    expect(init.method).toBe('POST');
    expect(JSON.parse(String(init.body))).toEqual({ tracking_no: 'RET-1' });
    headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-refund-return-1');
    expect(headers['X-Store-Id']).toBeUndefined();
  });

  it('lists/gets ops refunds with X-Store-Id and processes return-received/inspection/manual-close with keys', async () => {
    fetchMock.mockResolvedValueOnce(ok(page));
    await refundsApi.listOpsRefunds({ status: 'AWAITING_RETURN', page: 1, page_size: 20 });
    let [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/ops/refunds?status=AWAITING_RETURN&page=1&page_size=20');
    let headers = init.headers as Record<string, string>;
    expect(headers['X-Store-Id']).toBe('store-1');
    expect(headers.Authorization).toBe('Bearer consumer-token');

    fetchMock.mockResolvedValueOnce(ok(refund));
    await refundsApi.getOpsRefund('refund-1');
    [url, init] = fetchMock.mock.calls[1] as [string, RequestInit];
    expect(url).toBe('/api/ops/refunds/refund-1');
    expect((init.headers as Record<string, string>)['X-Store-Id']).toBe('store-1');

    fetchMock.mockResolvedValueOnce(ok(returnOrder));
    await refundsApi.receiveOpsReturn('refund-1', 'idem-return-received-1');
    [url, init] = fetchMock.mock.calls[2] as [string, RequestInit];
    expect(url).toBe('/api/ops/refunds/refund-1/return-received');
    expect(init.method).toBe('POST');
    expect(init.body).toBeUndefined();
    headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-return-received-1');
    expect(headers['X-Store-Id']).toBe('store-1');

    fetchMock.mockResolvedValueOnce(ok(refund));
    await refundsApi.inspectOpsReturn(
      'refund-1',
      { result: 'PASS', notes: '外观正常', evidence: { photos: ['/seed/a.svg'] } },
      'idem-inspection-1',
    );
    [url, init] = fetchMock.mock.calls[3] as [string, RequestInit];
    expect(url).toBe('/api/ops/refunds/refund-1/inspection');
    expect(init.method).toBe('POST');
    expect(JSON.parse(String(init.body))).toEqual({
      result: 'PASS',
      notes: '外观正常',
      evidence: { photos: ['/seed/a.svg'] },
    });
    headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-inspection-1');
    expect(headers['X-Store-Id']).toBe('store-1');

    fetchMock.mockResolvedValueOnce(ok(refund));
    await refundsApi.manualCloseOpsRefund(
      'refund-1',
      { reason: ' 人工确认关闭 ' },
      'idem-manual-close-1',
    );
    [url, init] = fetchMock.mock.calls[4] as [string, RequestInit];
    expect(url).toBe('/api/ops/refunds/refund-1/manual-close');
    expect(init.method).toBe('POST');
    expect(JSON.parse(String(init.body))).toEqual({ reason: ' 人工确认关闭 ' });
    headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-manual-close-1');
    expect(headers['X-Store-Id']).toBe('store-1');
  });
});
