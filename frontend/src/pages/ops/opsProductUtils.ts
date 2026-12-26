import { canWriteStoreBusiness } from '@/auth/access';
import type {
  ComplianceStatus,
  Product,
  ProductSkuStatus,
  ProductStatus,
  ProductVersion,
  ProductVersionSource,
  Severity,
} from '@/api/types';
import type { StoreRole } from '@/types';

export const PRODUCT_STATUS_LABELS: Record<ProductStatus, string> = {
  DRAFT: '草稿',
  PENDING_REVIEW: '待审批',
  APPROVED: '已批准',
  PUBLISHING: '发布中',
  ONLINE: '已上架',
  PUBLISH_FAILED: '发布失败',
  REJECTED: '已拒绝',
  OFFLINE: '已下架',
  DELETED: '已删除',
};

export const PRODUCT_STATUS_COLORS: Record<ProductStatus, string> = {
  DRAFT: 'default',
  PENDING_REVIEW: 'orange',
  APPROVED: 'blue',
  PUBLISHING: 'cyan',
  ONLINE: 'green',
  PUBLISH_FAILED: 'red',
  REJECTED: 'red',
  OFFLINE: 'default',
  DELETED: 'default',
};

export const PRODUCT_SKU_STATUS_LABELS: Record<ProductSkuStatus, string> = {
  ACTIVE: '启用',
  INACTIVE: '停用',
};

export const PRODUCT_VERSION_SOURCE_LABELS: Record<ProductVersionSource, string> = {
  CREATE: '创建草稿',
  DRAFT_EDIT: '草稿编辑',
  SUBMIT: '提交发布',
  PRICE_CHANGE: '审批改价',
  ROLLBACK: '版本回滚',
};

export const COMPLIANCE_STATUS_LABELS: Record<ComplianceStatus, string> = {
  PASS: '合规通过',
  FAIL: '合规不通过',
};

export const COMPLIANCE_STATUS_COLORS: Record<ComplianceStatus, string> = {
  PASS: 'green',
  FAIL: 'red',
};

export const OPS_SEVERITY_LABELS: Record<Severity, string> = {
  LOW: '低',
  MEDIUM: '中',
  HIGH: '高',
};

export const OPS_SEVERITY_COLORS: Record<Severity, string> = {
  LOW: 'green',
  MEDIUM: 'orange',
  HIGH: 'red',
};

export const PRODUCT_STATUSES = Object.keys(PRODUCT_STATUS_LABELS) as ProductStatus[];

export function productStatusLabel(status: string): string {
  return PRODUCT_STATUS_LABELS[status as ProductStatus] ?? status;
}

export function productStatusColor(status: string): string {
  return PRODUCT_STATUS_COLORS[status as ProductStatus] ?? 'default';
}

export function productSkuStatusLabel(status: string): string {
  return PRODUCT_SKU_STATUS_LABELS[status as ProductSkuStatus] ?? status;
}

export function productVersionSourceLabel(source: string): string {
  return PRODUCT_VERSION_SOURCE_LABELS[source as ProductVersionSource] ?? source;
}

export function complianceStatusLabel(status?: string | null): string {
  if (!status) return '未检查';
  return COMPLIANCE_STATUS_LABELS[status as ComplianceStatus] ?? status;
}

export function complianceStatusColor(status?: string | null): string {
  if (!status) return 'default';
  return COMPLIANCE_STATUS_COLORS[status as ComplianceStatus] ?? 'default';
}

export function severityLabel(severity?: string | null): string {
  if (!severity) return '—';
  return OPS_SEVERITY_LABELS[severity as Severity] ?? severity;
}

export function severityColor(severity?: string | null): string {
  if (!severity) return 'default';
  return OPS_SEVERITY_COLORS[severity as Severity] ?? 'default';
}

/** D16/D25: STORE_ADMIN/OPS write; CS/APPROVER read-only; platform admin denied. */
export function canManageProducts(
  storeRole: StoreRole | null,
  platformRole?: string | null,
): boolean {
  return canWriteStoreBusiness(storeRole, platformRole, ['OPS']);
}

/** D25 PUT/compliance allowed states. */
export function canEditProductStatus(status: string): boolean {
  return (
    status === 'DRAFT' ||
    status === 'PENDING_REVIEW' ||
    status === 'APPROVED' ||
    status === 'REJECTED' ||
    status === 'OFFLINE' ||
    status === 'PUBLISH_FAILED'
  );
}

export function canCheckProductComplianceStatus(status: string): boolean {
  return canEditProductStatus(status);
}

export function canProposePublish(
  product: Pick<Product, 'status' | 'compliance_status'>,
): boolean {
  return (
    (product.status === 'DRAFT' ||
      product.status === 'OFFLINE' ||
      product.status === 'PUBLISH_FAILED') &&
    product.compliance_status === 'PASS'
  );
}

export function publishProposalBlockReason(
  product: Pick<Product, 'status' | 'compliance_status'>,
): string | null {
  if (canProposePublish(product)) return null;
  if (product.status === 'ONLINE') return '商品已上架，无需重复提交发布';
  if (product.status === 'PENDING_REVIEW') return '商品待审批中，请查看当前审批';
  if (product.status === 'APPROVED') return '商品已批准，等待发布执行';
  if (product.status === 'PUBLISHING') return '商品发布中，请稍后刷新';
  if (product.status === 'DELETED') return '商品已删除';
  if (product.status === 'REJECTED') return '请先编辑草稿后重新提交发布';
  return '需先完成合规检查并通过（PASS）';
}

export function canProposePriceChange(product: Pick<Product, 'status'>): boolean {
  return product.status === 'ONLINE';
}

export function canProposeOffline(product: Pick<Product, 'status'>): boolean {
  return product.status === 'ONLINE';
}

export function canProposeRollback(product: Pick<Product, 'status'>): boolean {
  return product.status === 'ONLINE' || product.status === 'OFFLINE';
}

export const DEFAULT_OPS_PRODUCT_PAGE = 1;
export const DEFAULT_OPS_PRODUCT_PAGE_SIZE = 20;
export const DEFAULT_OPS_PRODUCT_SORT: 'created_at' | '-created_at' = '-created_at';

export interface OpsProductsUrlState {
  status: ProductStatus | '';
  categoryId: string;
  keyword: string;
  page: number;
  pageSize: number;
  sort: 'created_at' | '-created_at';
}

function parsePositiveInt(value: string | null, fallback: number, max?: number): number {
  if (!value || !/^\d+$/.test(value)) return fallback;
  const parsed = Number(value);
  if (!Number.isSafeInteger(parsed) || parsed < 1) return fallback;
  if (max !== undefined && parsed > max) return max;
  return parsed;
}

export function parseOpsProductsParams(searchParams: URLSearchParams): OpsProductsUrlState {
  const status = searchParams.get('status') ?? '';
  const sort = searchParams.get('sort');
  return {
    status: (PRODUCT_STATUSES as string[]).includes(status) ? (status as ProductStatus) : '',
    categoryId: (searchParams.get('category_id') ?? '').trim(),
    keyword: (searchParams.get('keyword') ?? '').trim(),
    page: parsePositiveInt(searchParams.get('page'), DEFAULT_OPS_PRODUCT_PAGE),
    pageSize: parsePositiveInt(
      searchParams.get('page_size'),
      DEFAULT_OPS_PRODUCT_PAGE_SIZE,
      100,
    ),
    sort: sort === 'created_at' || sort === '-created_at' ? sort : DEFAULT_OPS_PRODUCT_SORT,
  };
}

export function buildOpsProductsParams(state: OpsProductsUrlState): URLSearchParams {
  const params = new URLSearchParams();
  if (state.status) params.set('status', state.status);
  if (state.categoryId) params.set('category_id', state.categoryId);
  if (state.keyword) params.set('keyword', state.keyword);
  if (state.page > DEFAULT_OPS_PRODUCT_PAGE) params.set('page', String(state.page));
  if (state.pageSize !== DEFAULT_OPS_PRODUCT_PAGE_SIZE) {
    params.set('page_size', String(state.pageSize));
  }
  if (state.sort !== DEFAULT_OPS_PRODUCT_SORT) params.set('sort', state.sort);
  return params;
}

export const PRODUCT_SORT_OPTIONS = [
  { value: '-created_at', label: '最新创建' },
  { value: 'created_at', label: '最早创建' },
] as const;

const UUID_PATTERN = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export function isUuid(value: string): boolean {
  return UUID_PATTERN.test(value.trim());
}

/** Parse a non-negative yuan input with at most 2 decimals into integer cents. */
export function parseYuanToCents(raw: string): number | null {
  const trimmed = raw.trim();
  if (!/^\d+(\.\d{1,2})?$/.test(trimmed)) return null;
  const [yuanPart, decimalPart = ''] = trimmed.split('.');
  const yuan = Number(yuanPart);
  const cents = Number(decimalPart.padEnd(2, '0'));
  const total = yuan * 100 + cents;
  return Number.isSafeInteger(total) && total >= 0 ? total : null;
}

export function centsToYuanInput(cents?: number | null): string {
  if (cents == null || !Number.isFinite(cents)) return '';
  return (cents / 100).toFixed(2);
}

/** Parse optional JSON object text; empty input yields null. Arrays/primitives are rejected. */
export function parseJsonObjectText(
  text: string,
): { value: Record<string, unknown> | null; error?: string } {
  const trimmed = text.trim();
  if (!trimmed) return { value: null };
  try {
    const parsed = JSON.parse(trimmed) as unknown;
    if (typeof parsed !== 'object' || parsed === null || Array.isArray(parsed)) {
      return { value: null, error: '必须是 JSON 对象' };
    }
    return { value: parsed as Record<string, unknown> };
  } catch {
    return { value: null, error: '必须是合法的 JSON 对象' };
  }
}

export function parseLines(text: string): string[] {
  return text
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter((line) => line.length > 0);
}

export function sortProductVersionsDesc(versions: ProductVersion[] = []): ProductVersion[] {
  return [...versions].sort((a, b) => {
    if (a.version_no !== b.version_no) return b.version_no - a.version_no;
    const timeA = a.created_at ?? '';
    const timeB = b.created_at ?? '';
    return timeB.localeCompare(timeA);
  });
}

export function formatSnapshotJson(value: unknown): string {
  if (value == null) return '无';
  try {
    return JSON.stringify(value, null, 2);
  } catch {
    return String(value);
  }
}
