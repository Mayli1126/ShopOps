import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { buildMallProductsQuery, catalogApi, isProductNotFoundError, isProductOfflineError } from './catalog';
import { ApiError } from './errors';
import { clearAccessToken, setAccessToken } from '@/auth/tokenMemory';

function ok<T>(data: T): Response {
  return new Response(
    JSON.stringify({ code: 'OK', message: 'success', data, trace_id: 't', request_id: 'r' }),
    { status: 200, headers: { 'Content-Type': 'application/json' } },
  );
}

const page = <T,>(items: T[]) => ({ items, total: items.length, page: 1, page_size: items.length });

describe('catalog API and query builder', () => {
  let fetchMock: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    clearAccessToken();
    fetchMock = vi.fn();
    vi.stubGlobal('fetch', fetchMock);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    clearAccessToken();
  });

  it('builds product query params with trimming, paging, whitelist sort and omissions', () => {
    expect(
      buildMallProductsQuery({
        store_id: ' store-1 ',
        category_id: ' cat-1 ',
        keyword: ' 手机 ',
        page: 2,
        page_size: 20,
        sort: '-created_at',
      }),
    ).toBe(
      '/api/mall/products?store_id=store-1&category_id=cat-1&keyword=%E6%89%8B%E6%9C%BA&page=2&page_size=20&sort=-created_at',
    );
    expect(
      buildMallProductsQuery({
        keyword: '   ',
        page: 0,
        page_size: 101,
        sort: 'price_cents' as never,
      }),
    ).toBe('/api/mall/products');
    expect(buildMallProductsQuery({ sort: 'created_at' })).toContain('sort=created_at');
  });

  it('calls public catalog endpoints without Authorization/X-Store-Id and includes credentials', async () => {
    setAccessToken('access-token');
    fetchMock.mockResolvedValueOnce(ok(page([])));
    await catalogApi.listProducts({ store_id: 'store-1', page: 1, page_size: 20, sort: '-created_at' });

    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toContain('/api/mall/products?');
    expect(url).toContain('store_id=store-1');
    expect(url).toContain('page=1');
    expect(url).toContain('page_size=20');
    expect(url).toContain('sort=-created_at');
    expect(init.credentials).toBe('include');
    const headers = init.headers as Record<string, string>;
    expect(headers.Authorization).toBeUndefined();
    expect(headers['X-Store-Id']).toBeUndefined();
    expect(headers['Idempotency-Key']).toBeUndefined();
  });

  it('lists stores with pagination, categories without pagination, and encodes product id', async () => {
    fetchMock.mockResolvedValueOnce(ok(page([{ id: 'store-1', name: 'A', status: 'ACTIVE' }])));
    await catalogApi.listStores({ page: 2, page_size: 50 });
    expect(fetchMock.mock.calls[0][0]).toBe('/api/mall/stores?page=2&page_size=50');

    fetchMock.mockResolvedValueOnce(ok(page([{ id: 'cat-1', name: '数码', status: 'ACTIVE' }])));
    await catalogApi.listCategories();
    expect(fetchMock.mock.calls[1][0]).toBe('/api/mall/categories');

    fetchMock.mockResolvedValueOnce(ok({ id: 'product/1', store_id: 's', title: 'x', status: 'ONLINE', skus: [] }));
    await catalogApi.getProduct('product/1');
    expect(fetchMock.mock.calls[2][0]).toBe('/api/mall/products/product%2F1');
  });

  it('recognizes offline and not-found catalog errors', () => {
    expect(isProductOfflineError(new ApiError({ code: 'PRODUCT_NOT_ONLINE', httpStatus: 404 }))).toBe(true);
    expect(isProductNotFoundError(new ApiError({ code: 'NOT_FOUND', httpStatus: 404 }))).toBe(true);
    expect(isProductOfflineError(new ApiError({ code: 'NOT_FOUND', httpStatus: 404 }))).toBe(false);
    expect(isProductNotFoundError(new ApiError({ code: 'INTERNAL_ERROR', httpStatus: 500 }))).toBe(false);
  });
});
