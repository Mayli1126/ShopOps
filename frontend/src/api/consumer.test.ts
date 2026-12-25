import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { buildOrderListQuery, consumerApi } from './consumer';
import { clearAccessToken, setAccessToken } from '@/auth/tokenMemory';

function ok<T>(data: T, status = 200): Response {
  return new Response(
    JSON.stringify({ code: 'OK', message: 'success', data, trace_id: 't', request_id: 'r' }),
    { status, headers: { 'Content-Type': 'application/json' } },
  );
}

const page = <T,>(items: T[], total = items.length) => ({
  items,
  total,
  page: 1,
  page_size: items.length,
});

const cart = { store_id: 'store-1', items: [] };
const address = {
  id: 'addr-1',
  recipient: '张三',
  phone: '13800138000',
  province: '浙江省',
  city: '杭州市',
  detail: '西湖区 1 号',
};
const order = {
  id: 'order-1',
  order_source: 'NORMAL',
  status: 'PENDING_PAYMENT',
  payable_cents: 100,
};

describe('consumer API', () => {
  let fetchMock: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    clearAccessToken();
    setAccessToken('consumer-token');
    fetchMock = vi.fn();
    vi.stubGlobal('fetch', fetchMock);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    clearAccessToken();
  });

  it('calls cart endpoints with bearer auth, storeScoped false and expected bodies', async () => {
    fetchMock.mockResolvedValueOnce(ok(cart));
    await consumerApi.getCart('store-1');
    let [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/mall/cart?store_id=store-1');
    expect((init.headers as Record<string, string>).Authorization).toBe('Bearer consumer-token');
    expect((init.headers as Record<string, string>)['X-Store-Id']).toBeUndefined();
    expect(init.credentials).toBe('include');

    fetchMock.mockResolvedValueOnce(ok({ id: 'item-1', sku_id: 'sku-1', quantity: 2, selected: true }, 201));
    await consumerApi.addCartItem({ store_id: 'store-1', sku_id: 'sku-1', quantity: 2 });
    [url, init] = fetchMock.mock.calls[1] as [string, RequestInit];
    expect(url).toBe('/api/mall/cart/items');
    expect(init.method).toBe('POST');
    expect(JSON.parse(String(init.body))).toEqual({ store_id: 'store-1', sku_id: 'sku-1', quantity: 2 });

    fetchMock.mockResolvedValueOnce(ok({ id: 'item-1', sku_id: 'sku-1', quantity: 3, selected: false }));
    await consumerApi.updateCartItem('item-1', { quantity: 3, selected: false });
    [url, init] = fetchMock.mock.calls[2] as [string, RequestInit];
    expect(url).toBe('/api/mall/cart/items/item-1');
    expect(init.method).toBe('PATCH');
    expect(JSON.parse(String(init.body))).toEqual({ quantity: 3, selected: false });

    fetchMock.mockResolvedValueOnce(ok({ id: 'item-1', status: 'ACCEPTED' }));
    await consumerApi.removeCartItem('item-1');
    [url, init] = fetchMock.mock.calls[3] as [string, RequestInit];
    expect(url).toBe('/api/mall/cart/items/item-1');
    expect(init.method).toBe('DELETE');
  });

  it('supports address list pagination and CRUD/default operations', async () => {
    fetchMock.mockResolvedValueOnce(ok(page([address])));
    await consumerApi.listAddresses({ page: 2, page_size: 50 });
    expect(fetchMock.mock.calls[0][0]).toBe('/api/mall/addresses?page=2&page_size=50');

    fetchMock.mockResolvedValueOnce(ok(address, 201));
    await consumerApi.createAddress({
      recipient: '张三',
      phone: '13800138000',
      province: '浙江省',
      city: '杭州市',
      detail: '西湖区 1 号',
      is_default: true,
    });
    let [, init] = fetchMock.mock.calls[1] as [string, RequestInit];
    expect(init.method).toBe('POST');
    expect(JSON.parse(String(init.body)).is_default).toBe(true);

    fetchMock.mockResolvedValueOnce(ok({ ...address, recipient: '李四' }));
    await consumerApi.updateAddress('addr-1', { recipient: '李四' });
    [, init] = fetchMock.mock.calls[2] as [string, RequestInit];
    expect(init.method).toBe('PATCH');
    expect(fetchMock.mock.calls[2][0]).toBe('/api/mall/addresses/addr-1');

    fetchMock.mockResolvedValueOnce(ok({ ...address, is_default: true }));
    await consumerApi.setDefaultAddress('addr-1');
    [, init] = fetchMock.mock.calls[3] as [string, RequestInit];
    expect(init.method).toBe('POST');
    expect(fetchMock.mock.calls[3][0]).toBe('/api/mall/addresses/addr-1/default');

    fetchMock.mockResolvedValueOnce(ok({ id: 'addr-1', status: 'ACCEPTED' }));
    await consumerApi.deleteAddress('addr-1');
    [, init] = fetchMock.mock.calls[4] as [string, RequestInit];
    expect(init.method).toBe('DELETE');
    expect(fetchMock.mock.calls[4][0]).toBe('/api/mall/addresses/addr-1');
  });

  it('calls preview, idempotent order create/cancel and order address update', async () => {
    const payload = { store_id: 'store-1', address_id: 'addr-1', cart_item_ids: ['item-1'] };

    fetchMock.mockResolvedValueOnce(
      ok({ total_item_cents: 100, discount_cents: 0, freight_cents: 0, payable_cents: 100 }),
    );
    await consumerApi.previewCheckout(payload);
    let [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/mall/checkout/preview');
    expect(init.method).toBe('POST');
    expect(JSON.parse(String(init.body))).toEqual(payload);

    fetchMock.mockResolvedValueOnce(ok(order, 201));
    await consumerApi.createOrder(payload, 'idem-order-123');
    [url, init] = fetchMock.mock.calls[1] as [string, RequestInit];
    expect(url).toBe('/api/mall/orders');
    expect((init.headers as Record<string, string>)['Idempotency-Key']).toBe('idem-order-123');
    expect(JSON.parse(String(init.body))).toEqual(payload);

    fetchMock.mockResolvedValueOnce(ok({ ...order, status: 'CANCELLED' }));
    await consumerApi.cancelOrder('order-1', {}, 'idem-cancel-123');
    [url, init] = fetchMock.mock.calls[2] as [string, RequestInit];
    expect(url).toBe('/api/mall/orders/order-1/cancel');
    expect((init.headers as Record<string, string>)['Idempotency-Key']).toBe('idem-cancel-123');
    expect(JSON.parse(String(init.body))).toEqual({});

    fetchMock.mockResolvedValueOnce(ok(order));
    await consumerApi.updateOrderAddress('order-1', 'addr-2');
    [url, init] = fetchMock.mock.calls[3] as [string, RequestInit];
    expect(url).toBe('/api/mall/orders/order-1/address');
    expect(init.method).toBe('PATCH');
    expect(JSON.parse(String(init.body))).toEqual({ address_id: 'addr-2' });
  });

  it('lists own orders with status/page/size/sort and fetches detail', async () => {
    expect(
      buildOrderListQuery({ status: 'PENDING_PAYMENT', page: 2, page_size: 10, sort: 'created_at' }),
    ).toBe('/api/mall/orders?status=PENDING_PAYMENT&page=2&page_size=10&sort=created_at');
    expect(buildOrderListQuery({ status: '  ', page: 0, sort: 'bad' as never })).toBe('/api/mall/orders');

    fetchMock.mockResolvedValueOnce(ok(page([order])));
    await consumerApi.listOrders({ status: 'PAID', page: 1, page_size: 20, sort: '-created_at' });
    expect(fetchMock.mock.calls[0][0]).toBe(
      '/api/mall/orders?status=PAID&page=1&page_size=20&sort=-created_at',
    );

    fetchMock.mockResolvedValueOnce(ok(order));
    await consumerApi.getOrder('order-1');
    expect(fetchMock.mock.calls[1][0]).toBe('/api/mall/orders/order-1');
  });
});
