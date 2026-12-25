import type { MallCategory, MallProductDetail, MallProductSku } from '@/api/types';

export const DEFAULT_PAGE = 1;
export const DEFAULT_PAGE_SIZE = 20;
export const MAX_PAGE_SIZE = 100;
export const DEFAULT_SORT = '-created_at' as const;

export type CatalogSort = 'created_at' | '-created_at';

export interface CatalogUrlState {
  keyword: string;
  categoryId: string;
  storeId: string;
  page: number;
  pageSize: number;
  sort: CatalogSort;
}

export const SORT_OPTIONS: Array<{ value: CatalogSort; label: string }> = [
  { value: '-created_at', label: '最新优先' },
  { value: 'created_at', label: '最早优先' },
];

export function isCatalogSort(value: unknown): value is CatalogSort {
  return value === 'created_at' || value === '-created_at';
}

function parsePositiveInt(value: string | null, fallback: number, max?: number): number {
  if (!value) return fallback;
  if (!/^\d+$/.test(value)) return fallback;
  const parsed = Number(value);
  if (!Number.isSafeInteger(parsed) || parsed < 1) return fallback;
  if (max !== undefined && parsed > max) return max;
  return parsed;
}

export function parseCatalogUrlState(searchParams: URLSearchParams): CatalogUrlState {
  const sortParam = searchParams.get('sort');
  return {
    keyword: (searchParams.get('keyword') ?? '').trim(),
    categoryId: (searchParams.get('category_id') ?? '').trim(),
    storeId: (searchParams.get('store_id') ?? '').trim(),
    page: parsePositiveInt(searchParams.get('page'), DEFAULT_PAGE),
    pageSize: parsePositiveInt(searchParams.get('page_size'), DEFAULT_PAGE_SIZE, MAX_PAGE_SIZE),
    sort: isCatalogSort(sortParam) ? sortParam : DEFAULT_SORT,
  };
}

export function buildCatalogUrlSearchParams(
  state: CatalogUrlState,
  allowed: { keyword?: boolean; category?: boolean; store?: boolean } = {},
): URLSearchParams {
  const params = new URLSearchParams();
  if (allowed.keyword && state.keyword.trim()) params.set('keyword', state.keyword.trim());
  if (allowed.category && state.categoryId) params.set('category_id', state.categoryId);
  if (allowed.store && state.storeId) params.set('store_id', state.storeId);
  if (state.page > DEFAULT_PAGE) params.set('page', String(state.page));
  if (state.pageSize !== DEFAULT_PAGE_SIZE) params.set('page_size', String(state.pageSize));
  if (state.sort !== DEFAULT_SORT) params.set('sort', state.sort);
  return params;
}

export function formatPriceCents(cents?: number | null): string {
  if (typeof cents !== 'number' || !Number.isFinite(cents) || cents < 0) return '暂无价格';
  const safe = Math.round(cents);
  const yuan = Math.floor(safe / 100);
  const fen = safe % 100;
  const grouped = String(yuan).replace(/\B(?=(\d{3})+(?!\d))/g, ',');
  return `¥${grouped}.${String(fen).padStart(2, '0')}`;
}

export interface SpecEntry {
  label: string;
  value: string;
}

function displayValue(value: unknown): string {
  if (value === null || value === undefined) return '';
  if (typeof value === 'string') return value;
  if (typeof value === 'number' || typeof value === 'boolean') return String(value);
  try {
    return JSON.stringify(value);
  } catch {
    return String(value);
  }
}

export function formatSkuSpecs(specJson?: unknown): SpecEntry[] {
  if (!specJson || typeof specJson !== 'object' || Array.isArray(specJson)) return [];
  return Object.entries(specJson as Record<string, unknown>).map(([label, value]) => ({
    label,
    value: displayValue(value),
  }));
}

export function isSkuPurchasable(sku: MallProductSku): boolean {
  return sku.status === 'ACTIVE' && sku.available > 0;
}

export function pickDefaultSku(detail: MallProductDetail): MallProductSku | undefined {
  const skus = detail.skus ?? [];
  return skus.find(isSkuPurchasable) ?? skus[0];
}

export interface CategoryNode extends MallCategory {
  children: CategoryNode[];
}

export function buildCategoryTree(categories: MallCategory[]): CategoryNode[] {
  const nodes = new Map<string, CategoryNode>();
  for (const category of categories) {
    nodes.set(category.id, { ...category, children: [] });
  }
  const roots: CategoryNode[] = [];
  for (const category of categories) {
    const node = nodes.get(category.id);
    if (!node) continue;
    const parent = category.parent_id ? nodes.get(category.parent_id) : undefined;
    if (parent && parent.id !== node.id) parent.children.push(node);
    else roots.push(node);
  }
  const sorter = (a: CategoryNode, b: CategoryNode) =>
    (a.sort_no ?? Number.MAX_SAFE_INTEGER) - (b.sort_no ?? Number.MAX_SAFE_INTEGER) ||
    a.name.localeCompare(b.name, 'zh-CN');
  const sortTree = (items: CategoryNode[]) => {
    items.sort(sorter);
    for (const item of items) sortTree(item.children);
  };
  sortTree(roots);
  return roots;
}

export function isProductOnline(detail: MallProductDetail | null | undefined): boolean {
  return detail?.status === 'ONLINE';
}
