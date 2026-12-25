import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { paymentsApi } from './payments';
import { clearAccessToken, setAccessToken } from '@/auth/tokenMemory';
import { clearRequestStoreId, setRequestStoreId } from '@/auth/storeContext';

function ok<T>(data: T, status = 200): Response {
  return new Response(
    JSON.stringify({ code: 'OK', message: 'success', data, trace_id: 't', request_id: 'r' }),
    { status, headers: { 'Content-Type': 'application/json' } },
  );
}

const payment = {
  id: 'payment-1',
  order_id: 'order-1',
  amount_cents: 1000,
  attempt_no: 1,
  status: 'PENDING',
  channel: 'MOCK',
  mock_payment: { available: true, provider: 'mock', outcomes: ['SUCCESS', 'FAILED'] },
};

const mockResponse = {
  callback_id: 'callback-1',
  order_id: 'order-1',
  payment_id: 'payment-1',
  attempt_no: 1,
  payment_status: 'SUCCEEDED',
  order_status: 'PAID',
  outcome: 'PROCESSED',
};

describe('payments API (D22)', () => {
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

  it('pays/retries an order with empty body, explicit idempotency key and no X-Store-Id', async () => {
    fetchMock.mockResolvedValueOnce(ok(payment));
    const result = await paymentsApi.payOrder('order-1', 'idem-pay-0001');
    expect(result).toEqual(payment);

    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/mall/orders/order-1/pay');
    expect(init.method).toBe('POST');
    expect(init.credentials).toBe('include');
    expect(JSON.parse(String(init.body))).toEqual({});
    const headers = init.headers as Record<string, string>;
    expect(headers.Authorization).toBe('Bearer consumer-token');
    expect(headers['Idempotency-Key']).toBe('idem-pay-0001');
    expect(headers['X-Store-Id']).toBeUndefined();
  });

  it('triggers mock callback with outcome and idempotency key without calling provider callbacks', async () => {
    fetchMock.mockResolvedValueOnce(ok(mockResponse));
    const result = await paymentsApi.triggerMockCallback('order-1', 'SUCCESS', 'idem-mock-0001');
    expect(result).toEqual(mockResponse);

    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/mall/orders/order-1/pay/mock-callback');
    expect(init.method).toBe('POST');
    expect(JSON.parse(String(init.body))).toEqual({ outcome: 'SUCCESS' });
    const headers = init.headers as Record<string, string>;
    expect(headers.Authorization).toBe('Bearer consumer-token');
    expect(headers['Idempotency-Key']).toBe('idem-mock-0001');
    expect(headers['X-Store-Id']).toBeUndefined();
    expect(url).not.toContain('/api/callbacks/payments');
  });
});
