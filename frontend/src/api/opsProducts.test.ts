import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  buildOpsProductVersionsQuery,
  buildOpsProductsQuery,
  opsProductsApi,
} from './opsProducts';
import { clearAccessToken, setAccessToken } from '@/auth/tokenMemory';
import { clearRequestStoreId, setRequestStoreId } from '@/auth/storeContext';

function ok<T>(data: T, status = 200): Response {
  return new Response(
    JSON.stringify({ code: 'OK', message: 'success', data, trace_id: 't', request_id: 'r' }),
    { status, headers: { 'Content-Type': 'application/json' } },
  );
}

const product = {
  id: 'product-1',
  store_id: 'store-1',
  spu_code: 'SPU-1',
  title: '测试商品',
  status: 'DRAFT',
  current_version_no: 1,
};
const page = { items: [product], total: 1, page: 1, page_size: 20 };
const version = { product_id: 'product-1', version_no: 1, snapshot_json: {}, source: 'CREATE' };
const compliance = { product_id: 'product-1', version_no: 1, status: 'PASS', issues: [] };

describe('ops products API (D25)', () => {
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

  it('builds products/versions queries with filters and whitelisted sort/paging', () => {
    expect(
      buildOpsProductsQuery({
        status: 'DRAFT',
        category_id: ' cat-1 ',
        keyword: ' 手机 ',
        page: 2,
        page_size: 50,
        sort: 'created_at',
      }),
    ).toBe('/api/ops/products?status=DRAFT&category_id=cat-1&keyword=%E6%89%8B%E6%9C%BA&page=2&page_size=50&sort=created_at');
    expect(buildOpsProductsQuery({ sort: 'updated_at' as never, page: 0 })).toBe(
      '/api/ops/products',
    );
    expect(buildOpsProductVersionsQuery('product-1', { page: 2, page_size: 100 })).toBe(
      '/api/ops/products/product-1/versions?page=2&page_size=100',
    );
    expect(buildOpsProductVersionsQuery('product-1')).toBe(
      '/api/ops/products/product-1/versions',
    );
  });

  it('calls list/get/create/update/compliance/versions with X-Store-Id and keys', async () => {
    fetchMock.mockResolvedValueOnce(ok(page));
    await opsProductsApi.list({ status: 'DRAFT', page: 1, page_size: 20 });
    let [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/ops/products?status=DRAFT&page=1&page_size=20');
    let headers = init.headers as Record<string, string>;
    expect(headers['X-Store-Id']).toBe('store-1');
    expect(headers.Authorization).toBe('Bearer ops-token');

    fetchMock.mockResolvedValueOnce(ok(product));
    await opsProductsApi.get('product-1');
    [url, init] = fetchMock.mock.calls[1] as [string, RequestInit];
    expect(url).toBe('/api/ops/products/product-1');
    expect((init.headers as Record<string, string>)['X-Store-Id']).toBe('store-1');

    const createBody = {
      spu_code: 'SPU-1',
      category_id: '11111111-1111-7111-8111-111111111111',
      title: '测试商品',
      brand: '品牌',
      description: null,
      selling_points: ['卖点一'],
      images: ['/seed/placeholders/digital_phone.svg'],
      skus: [
        {
          sku_code: 'SKU-1',
          spec: { 颜色: '蓝' },
          price_cents: 1999,
          cost_cents: 1000,
          active: true,
        },
      ],
    };
    fetchMock.mockResolvedValueOnce(ok(product, 201));
    await opsProductsApi.create(createBody, 'idem-create-1');
    [url, init] = fetchMock.mock.calls[2] as [string, RequestInit];
    expect(url).toBe('/api/ops/products');
    expect(init.method).toBe('POST');
    expect(JSON.parse(String(init.body))).toEqual(createBody);
    headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-create-1');
    expect(headers['X-Store-Id']).toBe('store-1');

    const updateBody = {
      title: '新标题',
      brand: null,
      description: null,
      selling_points: null,
      images: null,
      skus: [
        {
          sku_id: 'sku-1',
          sku_code: 'SKU-1',
          spec: null,
          price_cents: 2999,
          cost_cents: 1000,
          active: true,
        },
      ],
      expected_version: 3,
    };
    fetchMock.mockResolvedValueOnce(ok({ ...product, title: '新标题', version: 4 }));
    await opsProductsApi.update('product-1', updateBody, 'idem-update-1');
    [url, init] = fetchMock.mock.calls[3] as [string, RequestInit];
    expect(url).toBe('/api/ops/products/product-1');
    expect(init.method).toBe('PUT');
    expect(JSON.parse(String(init.body))).toEqual(updateBody);
    headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-update-1');

    fetchMock.mockResolvedValueOnce(ok(compliance));
    await opsProductsApi.checkCompliance('product-1', 'idem-compliance-1');
    [url, init] = fetchMock.mock.calls[4] as [string, RequestInit];
    expect(url).toBe('/api/ops/products/product-1/compliance');
    expect(init.method).toBe('POST');
    expect(init.body).toBeUndefined();
    headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-compliance-1');
    expect(headers['X-Store-Id']).toBe('store-1');

    fetchMock.mockResolvedValueOnce(ok({ items: [version], total: 1, page: 1, page_size: 100 }));
    await opsProductsApi.listVersions('product-1', { page: 1, page_size: 100 });
    [url, init] = fetchMock.mock.calls[5] as [string, RequestInit];
    expect(url).toBe('/api/ops/products/product-1/versions?page=1&page_size=100');
    expect((init.headers as Record<string, string>)['X-Store-Id']).toBe('store-1');
  });
});
