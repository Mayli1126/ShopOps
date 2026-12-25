import { describe, expect, it } from 'vitest';
import type { MallCategory, MallProductDetail, MallProductSku } from '@/api/types';
import {
  DEFAULT_SORT,
  buildCatalogUrlSearchParams,
  buildCategoryTree,
  formatPriceCents,
  formatSkuSpecs,
  isSkuPurchasable,
  parseCatalogUrlState,
  pickDefaultSku,
} from './catalogUtils';

function spec(value: Record<string, unknown>): Record<string, never> {
  return value as unknown as Record<string, never>;
}

function sku(overrides: Partial<MallProductSku> = {}): MallProductSku {
  return {
    id: 'sku-1',
    product_id: 'product-1',
    sku_code: 'SKU-1',
    spec_json: spec({ 颜色: '黑色', 存储: '256GB' }),
    price_cents: 129900,
    status: 'ACTIVE',
    available: 5,
    ...overrides,
  };
}

describe('catalog utilities', () => {
  it('parses URL state with defaults and clamps invalid values', () => {
    expect(parseCatalogUrlState(new URLSearchParams())).toEqual({
      keyword: '',
      categoryId: '',
      storeId: '',
      page: 1,
      pageSize: 20,
      sort: DEFAULT_SORT,
    });
    expect(
      parseCatalogUrlState(
        new URLSearchParams({
          keyword: ' 手机 ',
          category_id: ' cat-1 ',
          store_id: 'store-1',
          page: '2',
          page_size: '500',
          sort: 'price_cents',
        }),
      ),
    ).toEqual({
      keyword: '手机',
      categoryId: 'cat-1',
      storeId: 'store-1',
      page: 2,
      pageSize: 100,
      sort: '-created_at',
    });
  });

  it('omits empty/default URL params and respects allowed filters', () => {
    const defaults = parseCatalogUrlState(new URLSearchParams());
    expect(buildCatalogUrlSearchParams(defaults, { keyword: true, store: true }).toString()).toBe('');

    const state = {
      keyword: ' 手机 ',
      categoryId: 'cat-1',
      storeId: 'store-1',
      page: 3,
      pageSize: 40,
      sort: 'created_at' as const,
    };
    const params = buildCatalogUrlSearchParams(state, { keyword: true, store: true });
    expect(params.get('keyword')).toBe('手机');
    expect(params.get('store_id')).toBe('store-1');
    expect(params.get('category_id')).toBeNull();
    expect(params.get('page')).toBe('3');
    expect(params.get('page_size')).toBe('40');
    expect(params.get('sort')).toBe('created_at');
  });

  it('formats integer cents without floating point errors', () => {
    expect(formatPriceCents(129900)).toBe('¥1,299.00');
    expect(formatPriceCents(1)).toBe('¥0.01');
    expect(formatPriceCents(0)).toBe('¥0.00');
    expect(formatPriceCents(null)).toBe('暂无价格');
    expect(formatPriceCents(undefined)).toBe('暂无价格');
  });

  it('formats SKU specs and picks a purchasable SKU first', () => {
    expect(formatSkuSpecs({ 颜色: '黑色', 数量: 2, 支持: true, 空: null })).toEqual([
      { label: '颜色', value: '黑色' },
      { label: '数量', value: '2' },
      { label: '支持', value: 'true' },
      { label: '空', value: '' },
    ]);
    expect(formatSkuSpecs(undefined)).toEqual([]);

    const unavailable = sku({ id: 'sku-0', available: 0 });
    const available = sku({ id: 'sku-1', available: 3 });
    expect(isSkuPurchasable(unavailable)).toBe(false);
    expect(isSkuPurchasable({ ...available, status: 'INACTIVE' })).toBe(false);
    const detail: MallProductDetail = {
      id: 'product-1',
      store_id: 'store-1',
      title: '商品',
      status: 'ONLINE',
      skus: [unavailable, available],
    };
    expect(pickDefaultSku(detail)?.id).toBe('sku-1');
    expect(pickDefaultSku({ ...detail, skus: [] })).toBeUndefined();
  });

  it('builds a category tree from the flat ACTIVE category list', () => {
    const categories: MallCategory[] = [
      { id: 'root-2', name: '服饰', parent_id: null, sort_no: 20, status: 'ACTIVE' },
      { id: 'root-1', name: '数码', parent_id: null, sort_no: 10, status: 'ACTIVE' },
      { id: 'child-2', name: '手机', parent_id: 'root-1', sort_no: 2, status: 'ACTIVE' },
      { id: 'child-1', name: '电脑', parent_id: 'root-1', sort_no: 1, status: 'ACTIVE' },
      { id: 'orphan', name: '孤立类目', parent_id: 'missing', sort_no: 30, status: 'ACTIVE' },
    ];
    const tree = buildCategoryTree(categories);
    expect(tree.map((node) => node.id)).toEqual(['root-1', 'root-2', 'orphan']);
    expect(tree[0].children.map((node) => node.id)).toEqual(['child-1', 'child-2']);
  });
});
