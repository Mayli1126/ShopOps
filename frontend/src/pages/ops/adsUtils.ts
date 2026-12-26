import { canWriteStoreBusiness } from '@/auth/access';
import type {
  AdAnomalyType,
  AdCampaignStatus,
  AdImportMode,
  AdImportStatus,
  FindingStatus,
} from '@/api/types';
import type { StoreRole } from '@/types';

export const AD_CAMPAIGN_STATUS_LABELS: Record<AdCampaignStatus, string> = {
  DRAFT: '草稿',
  ACTIVE: '投放中',
  PAUSED: '已暂停',
  ENDED: '已结束',
};

export const AD_CAMPAIGN_STATUS_COLORS: Record<AdCampaignStatus, string> = {
  DRAFT: 'default',
  ACTIVE: 'green',
  PAUSED: 'orange',
  ENDED: 'default',
};

export const AD_IMPORT_STATUS_LABELS: Record<AdImportStatus, string> = {
  UPLOADED: '已上传',
  VALIDATING: '校验中',
  READY: '待应用',
  CONFIRM_PENDING: '待审批确认',
  APPLIED: '已应用',
  REJECTED: '已拒绝',
  FAILED: '失败',
};

export const AD_IMPORT_STATUS_COLORS: Record<AdImportStatus, string> = {
  UPLOADED: 'default',
  VALIDATING: 'cyan',
  READY: 'blue',
  CONFIRM_PENDING: 'orange',
  APPLIED: 'green',
  REJECTED: 'red',
  FAILED: 'red',
};

export const AD_IMPORT_MODE_LABELS: Record<AdImportMode, string> = {
  REJECT_DUPLICATE: '遇重复整批拒绝',
  OVERWRITE: '覆盖已有数据',
  APPEND_NEW_ONLY: '仅追加新行',
};

export const AD_IMPORT_MODE_HINTS: Record<AdImportMode, string> = {
  REJECT_DUPLICATE: 'REJECT_DUPLICATE：遇重复行整批拒绝',
  OVERWRITE: 'OVERWRITE：覆盖已有数据并记录前后变更',
  APPEND_NEW_ONLY: 'APPEND_NEW_ONLY：跳过已有行，仅追加新数据',
};

export const AD_ANOMALY_TYPE_LABELS: Record<AdAnomalyType, string> = {
  NO_CONVERSION_SPEND: '有花费无转化',
  LOW_ROAS: '低 ROAS',
  CTR_DROP: 'CTR 下降',
  CPC_SPIKE: 'CPC 突增',
  OUT_OF_STOCK_AD: '在投商品缺货',
};

export const FINDING_STATUS_LABELS: Record<FindingStatus, string> = {
  OPEN: '待处理',
  ACKNOWLEDGED: '已确认',
  CLOSED: '已关闭',
};

export const FINDING_STATUS_COLORS: Record<FindingStatus, string> = {
  OPEN: 'red',
  ACKNOWLEDGED: 'orange',
  CLOSED: 'default',
};

export const AD_CAMPAIGN_STATUSES = Object.keys(
  AD_CAMPAIGN_STATUS_LABELS,
) as AdCampaignStatus[];
export const AD_IMPORT_STATUSES = Object.keys(AD_IMPORT_STATUS_LABELS) as AdImportStatus[];
export const AD_IMPORT_MODES = Object.keys(AD_IMPORT_MODE_LABELS) as AdImportMode[];
export const AD_ANOMALY_TYPES = Object.keys(AD_ANOMALY_TYPE_LABELS) as AdAnomalyType[];
export const FINDING_STATUSES = Object.keys(FINDING_STATUS_LABELS) as FindingStatus[];

export function adCampaignStatusLabel(status: string): string {
  return AD_CAMPAIGN_STATUS_LABELS[status as AdCampaignStatus] ?? status;
}

export function adCampaignStatusColor(status: string): string {
  return AD_CAMPAIGN_STATUS_COLORS[status as AdCampaignStatus] ?? 'default';
}

export function adImportStatusLabel(status: string): string {
  return AD_IMPORT_STATUS_LABELS[status as AdImportStatus] ?? status;
}

export function adImportStatusColor(status: string): string {
  return AD_IMPORT_STATUS_COLORS[status as AdImportStatus] ?? 'default';
}

export function adImportModeLabel(mode: string): string {
  return AD_IMPORT_MODE_LABELS[mode as AdImportMode] ?? mode;
}

export function adAnomalyTypeLabel(type: string): string {
  return AD_ANOMALY_TYPE_LABELS[type as AdAnomalyType] ?? type;
}

export function findingStatusLabel(status: string): string {
  return FINDING_STATUS_LABELS[status as FindingStatus] ?? status;
}

export function findingStatusColor(status: string): string {
  return FINDING_STATUS_COLORS[status as FindingStatus] ?? 'default';
}

/** D16/D26: STORE_ADMIN/OPS can write ads; CS/APPROVER read-only; platform admin denied. */
export function canManageAds(storeRole: StoreRole | null, platformRole?: string | null): boolean {
  return canWriteStoreBusiness(storeRole, platformRole, ['OPS']);
}

export function canPauseCampaign(status: string): boolean {
  return status === 'ACTIVE';
}

export function canAdjustCampaignBudget(status: string): boolean {
  return status === 'ACTIVE' || status === 'PAUSED';
}

export function canResumeCampaign(status: string): boolean {
  return status === 'PAUSED';
}

export function canApplyImport(status: string): boolean {
  return status === 'READY';
}

export function canRejectImport(status: string): boolean {
  return status === 'READY' || status === 'CONFIRM_PENDING';
}

export const TARGET_ROAS_MAX_LENGTH = 32;
export const IMPORT_REJECT_REASON_MAX_LENGTH = 512;
export const AD_CSV_HEADER =
  'campaign_id,stat_date,impressions,clicks,spend_cents,conversions,revenue_cents';

export function parseRoasInput(raw: string): number | null {
  const trimmed = raw.trim();
  if (!trimmed) return null;
  if (!/^\d+(\.\d+)?$/.test(trimmed)) return null;
  const value = Number(trimmed);
  return Number.isFinite(value) && value >= 0 ? value : null;
}

export function isValidDateTimeText(raw: string): boolean {
  const trimmed = raw.trim();
  if (!trimmed) return false;
  return !Number.isNaN(Date.parse(trimmed));
}

const ZERO_MARKERS = ['NO_IMPRESSIONS', 'NO_CLICKS', 'NO_SPEND'] as const;

function collectMarkerStrings(value: unknown, found: Set<string>, depth = 0): void {
  if (depth > 4 || value == null) return;
  if (typeof value === 'string') {
    if ((ZERO_MARKERS as readonly string[]).includes(value)) found.add(value);
    return;
  }
  if (Array.isArray(value)) {
    for (const entry of value) collectMarkerStrings(entry, found, depth + 1);
    return;
  }
  if (typeof value === 'object') {
    for (const [key, entry] of Object.entries(value as Record<string, unknown>)) {
      if ((ZERO_MARKERS as readonly string[]).includes(key)) found.add(key);
      collectMarkerStrings(entry, found, depth + 1);
    }
  }
}

/** Collect backend zero-denominator markers and mirror them from zero counts for display. */
export function collectZeroDenominatorMarkers(summary: Record<string, unknown>): string[] {
  const found = new Set<string>();
  collectMarkerStrings(summary, found);
  if (summary.impressions === 0) found.add('NO_IMPRESSIONS');
  if (summary.clicks === 0) found.add('NO_CLICKS');
  if (summary.spend_cents === 0) found.add('NO_SPEND');
  return ZERO_MARKERS.filter((marker) => found.has(marker));
}

export const DEFAULT_AD_PAGE = 1;
export const DEFAULT_AD_PAGE_SIZE = 20;
export const DEFAULT_AD_SORT: 'created_at' | '-created_at' = '-created_at';

export const AD_SORT_OPTIONS = [
  { value: '-created_at', label: '最新创建' },
  { value: 'created_at', label: '最早创建' },
] as const;

function parsePositiveInt(value: string | null, fallback: number, max?: number): number {
  if (!value || !/^\d+$/.test(value)) return fallback;
  const parsed = Number(value);
  if (!Number.isSafeInteger(parsed) || parsed < 1) return fallback;
  if (max !== undefined && parsed > max) return max;
  return parsed;
}

function parseSort(value: string | null): 'created_at' | '-created_at' {
  return value === 'created_at' || value === '-created_at' ? value : DEFAULT_AD_SORT;
}

export interface AdCampaignsUrlState {
  status: AdCampaignStatus | '';
  productId: string;
  page: number;
  pageSize: number;
  sort: 'created_at' | '-created_at';
}

export function parseAdCampaignsParams(searchParams: URLSearchParams): AdCampaignsUrlState {
  const status = searchParams.get('status') ?? '';
  return {
    status: (AD_CAMPAIGN_STATUSES as string[]).includes(status)
      ? (status as AdCampaignStatus)
      : '',
    productId: (searchParams.get('product_id') ?? '').trim(),
    page: parsePositiveInt(searchParams.get('page'), DEFAULT_AD_PAGE),
    pageSize: parsePositiveInt(searchParams.get('page_size'), DEFAULT_AD_PAGE_SIZE, 100),
    sort: parseSort(searchParams.get('sort')),
  };
}

export function buildAdCampaignsParams(state: AdCampaignsUrlState): URLSearchParams {
  const params = new URLSearchParams();
  if (state.status) params.set('status', state.status);
  if (state.productId) params.set('product_id', state.productId);
  if (state.page > DEFAULT_AD_PAGE) params.set('page', String(state.page));
  if (state.pageSize !== DEFAULT_AD_PAGE_SIZE) params.set('page_size', String(state.pageSize));
  if (state.sort !== DEFAULT_AD_SORT) params.set('sort', state.sort);
  return params;
}

export interface AdFindingsUrlState {
  campaignId: string;
  status: FindingStatus | '';
  anomalyType: AdAnomalyType | '';
  page: number;
  pageSize: number;
  sort: 'created_at' | '-created_at';
}

export function parseAdFindingsParams(searchParams: URLSearchParams): AdFindingsUrlState {
  const status = searchParams.get('status') ?? '';
  const anomalyType = searchParams.get('anomaly_type') ?? '';
  return {
    campaignId: (searchParams.get('campaign_id') ?? '').trim(),
    status: (FINDING_STATUSES as string[]).includes(status) ? (status as FindingStatus) : '',
    anomalyType: (AD_ANOMALY_TYPES as string[]).includes(anomalyType)
      ? (anomalyType as AdAnomalyType)
      : '',
    page: parsePositiveInt(searchParams.get('page'), DEFAULT_AD_PAGE),
    pageSize: parsePositiveInt(searchParams.get('page_size'), DEFAULT_AD_PAGE_SIZE, 100),
    sort: parseSort(searchParams.get('sort')),
  };
}

export function buildAdFindingsParams(state: AdFindingsUrlState): URLSearchParams {
  const params = new URLSearchParams();
  if (state.campaignId) params.set('campaign_id', state.campaignId);
  if (state.status) params.set('status', state.status);
  if (state.anomalyType) params.set('anomaly_type', state.anomalyType);
  if (state.page > DEFAULT_AD_PAGE) params.set('page', String(state.page));
  if (state.pageSize !== DEFAULT_AD_PAGE_SIZE) params.set('page_size', String(state.pageSize));
  if (state.sort !== DEFAULT_AD_SORT) params.set('sort', state.sort);
  return params;
}

export interface AdImportsUrlState {
  status: AdImportStatus | '';
  page: number;
  pageSize: number;
  sort: 'created_at' | '-created_at';
}

export function parseAdImportsParams(searchParams: URLSearchParams): AdImportsUrlState {
  const status = searchParams.get('status') ?? '';
  return {
    status: (AD_IMPORT_STATUSES as string[]).includes(status)
      ? (status as AdImportStatus)
      : '',
    page: parsePositiveInt(searchParams.get('page'), DEFAULT_AD_PAGE),
    pageSize: parsePositiveInt(searchParams.get('page_size'), DEFAULT_AD_PAGE_SIZE, 100),
    sort: parseSort(searchParams.get('sort')),
  };
}

export function buildAdImportsParams(state: AdImportsUrlState): URLSearchParams {
  const params = new URLSearchParams();
  if (state.status) params.set('status', state.status);
  if (state.page > DEFAULT_AD_PAGE) params.set('page', String(state.page));
  if (state.pageSize !== DEFAULT_AD_PAGE_SIZE) params.set('page_size', String(state.pageSize));
  if (state.sort !== DEFAULT_AD_SORT) params.set('sort', state.sort);
  return params;
}
