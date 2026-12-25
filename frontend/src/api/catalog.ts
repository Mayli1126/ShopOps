import { apiData } from './client';
import { isApiError } from './errors';
import type {
  MallCategory,
  MallProduct,
  MallProductDetail,
  MallStore,
  PageData,
} from './types';

export const MALL_PRODUCT_SORTS = ['-created_at', 'created_at'] as const;
export type MallProductSort = (typeof MALL_PRODUCT_SORTS)[number];

export interface MallProductListQuery {
  store_id?: string;
  category_id?: string;
  keyword?: string;
  page?: number;
  page_size?: number;
  sort?: MallProductSort;
}

export interface CatalogRequestOptions {
  signal?: AbortSignal;
}

export interface MallPageQuery {
  page?: number;
  page_size?: number;
}

function validPage(value: number | undefined): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 1;
}

function validPageSize(value: number | undefined): value is number {
  return (
    typeof value === 'number' &&
    Number.isInteger(value) &&
    value >= 1 &&
    value <= 100
  );
}

export function isMallProductSort(value: unknown): value is MallProductSort {
  return typeof value === 'string' && (MALL_PRODUCT_SORTS as readonly string[]).includes(value);
}

export function buildMallProductsQuery(query: MallProductListQuery = {}): string {
  const params = new URLSearchParams();
  const storeId = query.store_id?.trim();
  const categoryId = query.category_id?.trim();
  const keyword = query.keyword?.trim();
  if (storeId) params.set('store_id', storeId);
  if (categoryId) params.set('category_id', categoryId);
  if (keyword) params.set('keyword', keyword);
  if (validPage(query.page)) params.set('page', String(query.page));
  if (validPageSize(query.page_size)) params.set('page_size', String(query.page_size));
  if (isMallProductSort(query.sort)) params.set('sort', query.sort);
  const suffix = params.toString();
  return suffix ? `/api/mall/products?${suffix}` : '/api/mall/products';
}

function buildPageQuery(path: string, query?: MallPageQuery): string {
  const params = new URLSearchParams();
  if (validPage(query?.page)) params.set('page', String(query.page));
  if (validPageSize(query?.page_size)) params.set('page_size', String(query.page_size));
  const suffix = params.toString();
  return suffix ? `${path}?${suffix}` : path;
}

const PUBLIC_CATALOG_REQUEST = { auth: false, storeScoped: false } as const;

export const catalogApi = {
  listStores(
    query?: MallPageQuery,
    options: CatalogRequestOptions = {},
  ): Promise<PageData<MallStore>> {
    return apiData<PageData<MallStore>>(buildPageQuery('/api/mall/stores', query), {
      ...PUBLIC_CATALOG_REQUEST,
      signal: options.signal,
    });
  },

  listCategories(options: CatalogRequestOptions = {}): Promise<PageData<MallCategory>> {
    return apiData<PageData<MallCategory>>('/api/mall/categories', {
      ...PUBLIC_CATALOG_REQUEST,
      signal: options.signal,
    });
  },

  listProducts(
    query: MallProductListQuery = {},
    options: CatalogRequestOptions = {},
  ): Promise<PageData<MallProduct>> {
    return apiData<PageData<MallProduct>>(buildMallProductsQuery(query), {
      ...PUBLIC_CATALOG_REQUEST,
      signal: options.signal,
    });
  },

  getProduct(id: string, options: CatalogRequestOptions = {}): Promise<MallProductDetail> {
    return apiData<MallProductDetail>(
      `/api/mall/products/${encodeURIComponent(id)}`,
      {
        ...PUBLIC_CATALOG_REQUEST,
        signal: options.signal,
      },
    );
  },
};

export function isProductOfflineError(error: unknown): boolean {
  return isApiError(error) && error.code === 'PRODUCT_NOT_ONLINE';
}

export function isProductNotFoundError(error: unknown): boolean {
  return isApiError(error) && (error.code === 'NOT_FOUND' || error.code === 'PRODUCT_NOT_FOUND');
}

export function isRequestAborted(error: unknown): boolean {
  return isApiError(error) && error.code === 'REQUEST_ABORTED';
}
