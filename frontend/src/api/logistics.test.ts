import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { logisticsApi } from './logistics';
import { clearAccessToken, setAccessToken } from '@/auth/tokenMemory';
import { clearRequestStoreId, setRequestStoreId } from '@/auth/storeContext';

function ok<T>(data: T, status = 200): Response {
  return new Response(
    JSON.stringify({ code: 'OK', message: 'success', data, trace_id: 't', request_id: 'r' }),
    { status, headers: { 'Content-Type': 'application/json' } },
  );
}

const logistics = {
  id: 'logistics-1',
  order_id: 'order-1',
  tracking_no: 'TRACK-1',
  status: 'SHIPPED',
  events: [],
};

describe('consumer logistics API (D23)', () => {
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

  it('gets order logistics with bearer auth and no X-Store-Id', async () => {
    fetchMock.mockResolvedValueOnce(ok(logistics));
    await logisticsApi.getOrderLogistics('order-1');
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/mall/orders/order-1/logistics');
    const headers = init.headers as Record<string, string>;
    expect(headers.Authorization).toBe('Bearer consumer-token');
    expect(headers['X-Store-Id']).toBeUndefined();
  });

  it('confirms receipt with idempotency key and no body', async () => {
    fetchMock.mockResolvedValueOnce(ok({ id: 'order-1', order_source: 'NORMAL', status: 'COMPLETED', payable_cents: 100 }));
    await logisticsApi.confirmReceipt('order-1', 'idem-confirm-1');
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/mall/orders/order-1/confirm-receipt');
    expect(init.method).toBe('POST');
    expect(init.body).toBeUndefined();
    const headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-confirm-1');
    expect(headers['X-Store-Id']).toBeUndefined();
  });

  it('creates review with order_item_id/rating/content/images and idempotency key', async () => {
    fetchMock.mockResolvedValueOnce(
      ok({ id: 'review-1', order_item_id: 'item-1', rating: 5 }, 201),
    );
    await logisticsApi.createReview(
      'order-1',
      {
        order_item_id: 'item-1',
        rating: 5,
        content: '很好',
        images: ['/seed/placeholders/digital_phone.svg'],
      },
      'idem-review-1',
    );
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/mall/orders/order-1/reviews');
    expect(init.method).toBe('POST');
    expect(JSON.parse(String(init.body))).toEqual({
      order_item_id: 'item-1',
      rating: 5,
      content: '很好',
      images: ['/seed/placeholders/digital_phone.svg'],
    });
    const headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-review-1');
    expect(headers['X-Store-Id']).toBeUndefined();
  });
});
