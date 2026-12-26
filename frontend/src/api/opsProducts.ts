import { apiData } from './client';
import type {
  ComplianceResult,
  OpsProductDetail,
  PageData,
  Product,
  ProductDraftSku,
  ProductStatus,
  ProductVersion,
} from './types';

export interface OpsProductRequestOptions {
  signal?: AbortSignal;
}

export interface OpsProductListQuery {
  status?: ProductStatus;
  category_id?: string;
  keyword?: string;
  page?: number;
  page_size?: number;
  sort?: 'created_at' | '-created_at';
}

export interface OpsProductVersionQuery {
  page?: number;
  page_size?: number;
}

export interface ProductSkuInput extends ProductDraftSku {
  sku_id?: string;
  spec?: Record<string, unknown> | null;
  active: boolean;
}

export interface ProductCreateInput {
  spu_code: string;
  category_id: string;
  title: string;
  brand: string | null;
  description: string | null;
  selling_points?: string[] | null;
  images?: string[] | null;
  skus: ProductSkuInput[];
}

export interface ProductUpdateInput {
  title?: string;
  brand?: string | null;
  description?: string | null;
  selling_points?: string[] | null;
  images?: string[] | null;
  skus?: ProductSkuInput[];
  expected_version?: number;
}

function positiveInt(value: number | undefined): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 1;
}

export function buildOpsProductsQuery(query: OpsProductListQuery = {}): string {
  const params = new URLSearchParams();
  if (query.status) params.set('status', query.status);
  if (query.category_id?.trim()) params.set('category_id', query.category_id.trim());
  if (query.keyword?.trim()) params.set('keyword', query.keyword.trim());
  if (positiveInt(query.page)) params.set('page', String(query.page));
  if (positiveInt(query.page_size)) params.set('page_size', String(query.page_size));
  if (query.sort === 'created_at' || query.sort === '-created_at') params.set('sort', query.sort);
  const suffix = params.toString();
  return suffix ? `/api/ops/products?${suffix}` : '/api/ops/products';
}

export function buildOpsProductVersionsQuery(id: string, query: OpsProductVersionQuery = {}): string {
  const params = new URLSearchParams();
  if (positiveInt(query.page)) params.set('page', String(query.page));
  if (positiveInt(query.page_size)) params.set('page_size', String(query.page_size));
  const suffix = params.toString();
  const path = `/api/ops/products/${encodeURIComponent(id)}/versions`;
  return suffix ? `${path}?${suffix}` : path;
}

const STORE_SCOPED = { storeScoped: true } as const;

export const opsProductsApi = {
  list(
    query: OpsProductListQuery = {},
    options: OpsProductRequestOptions = {},
  ): Promise<PageData<Product>> {
    return apiData<PageData<Product>>(buildOpsProductsQuery(query), {
      ...STORE_SCOPED,
      signal: options.signal,
    });
  },

  create(
    body: ProductCreateInput,
    idempotencyKey: string | undefined,
    options: OpsProductRequestOptions = {},
  ): Promise<Product> {
    return apiData<Product>('/api/ops/products', {
      ...STORE_SCOPED,
      method: 'POST',
      body,
      idempotencyKey,
      signal: options.signal,
    });
  },

  get(id: string, options: OpsProductRequestOptions = {}): Promise<OpsProductDetail> {
    return apiData<OpsProductDetail>(`/api/ops/products/${encodeURIComponent(id)}`, {
      ...STORE_SCOPED,
      signal: options.signal,
    });
  },

  update(
    id: string,
    body: ProductUpdateInput,
    idempotencyKey: string | undefined,
    options: OpsProductRequestOptions = {},
  ): Promise<Product> {
    return apiData<Product>(`/api/ops/products/${encodeURIComponent(id)}`, {
      ...STORE_SCOPED,
      method: 'PUT',
      body,
      idempotencyKey,
      signal: options.signal,
    });
  },

  checkCompliance(
    id: string,
    idempotencyKey: string | undefined,
    options: OpsProductRequestOptions = {},
  ): Promise<ComplianceResult> {
    return apiData<ComplianceResult>(
      `/api/ops/products/${encodeURIComponent(id)}/compliance`,
      {
        ...STORE_SCOPED,
        method: 'POST',
        idempotencyKey,
        signal: options.signal,
      },
    );
  },

  listVersions(
    id: string,
    query: OpsProductVersionQuery = {},
    options: OpsProductRequestOptions = {},
  ): Promise<PageData<ProductVersion>> {
    return apiData<PageData<ProductVersion>>(buildOpsProductVersionsQuery(id, query), {
      ...STORE_SCOPED,
      signal: options.signal,
    });
  },
};
