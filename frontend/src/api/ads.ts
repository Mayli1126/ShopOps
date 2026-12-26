import { apiData } from './client';
import type {
  AdAnomalyFinding,
  AdAnomalyType,
  AdCampaign,
  AdCampaignStatus,
  AdImportBatch,
  AdImportMode,
  AdImportStatus,
  AdMetrics,
  FindingStatus,
  PageData,
} from './types';

export interface AdsRequestOptions {
  signal?: AbortSignal;
}

export interface AdCampaignListQuery {
  status?: AdCampaignStatus;
  product_id?: string;
  page?: number;
  page_size?: number;
  sort?: 'created_at' | '-created_at';
}

export interface AdCampaignCreateInput {
  product_id: string;
  name: string;
  budget_cents: number;
  target_roas?: number | null;
  start_at: string;
  end_at?: string | null;
}

export interface CampaignTargetConfig {
  campaign_id?: string;
  target_roas?: number | null;
  effective_target_roas?: number | null;
  source?: string | null;
  version?: number | null;
  updated_at?: string | null;
  [key: string]: unknown;
}

export interface AdPerformanceQuery {
  from?: string;
  to?: string;
  campaign_id?: string;
  product_id?: string;
  metrics?: string;
}

export interface AdFindingListQuery {
  campaign_id?: string;
  status?: FindingStatus;
  anomaly_type?: AdAnomalyType;
  page?: number;
  page_size?: number;
  sort?: 'created_at' | '-created_at';
}

export interface AdImportListQuery {
  status?: AdImportStatus;
  page?: number;
  page_size?: number;
  sort?: 'created_at' | '-created_at';
}

export interface AdImportBatchWithApproval extends AdImportBatch {
  approval_id?: string | null;
}

function positiveInt(value: number | undefined): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 1;
}

function withQuery(path: string, params: URLSearchParams): string {
  const suffix = params.toString();
  return suffix ? `${path}?${suffix}` : path;
}

function addPaging(params: URLSearchParams, page?: number, pageSize?: number, sort?: string): void {
  if (positiveInt(page)) params.set('page', String(page));
  if (positiveInt(pageSize)) params.set('page_size', String(pageSize));
  if (sort === 'created_at' || sort === '-created_at') params.set('sort', sort);
}

export function buildAdCampaignsQuery(query: AdCampaignListQuery = {}): string {
  const params = new URLSearchParams();
  if (query.status) params.set('status', query.status);
  if (query.product_id?.trim()) params.set('product_id', query.product_id.trim());
  addPaging(params, query.page, query.page_size, query.sort);
  return withQuery('/api/ops/ad-campaigns', params);
}

export function buildAdPerformanceQuery(query: AdPerformanceQuery = {}): string {
  const params = new URLSearchParams();
  if (query.from?.trim()) params.set('from', query.from.trim());
  if (query.to?.trim()) params.set('to', query.to.trim());
  if (query.campaign_id?.trim()) params.set('campaign_id', query.campaign_id.trim());
  if (query.product_id?.trim()) params.set('product_id', query.product_id.trim());
  if (query.metrics?.trim()) params.set('metrics', query.metrics.trim());
  return withQuery('/api/ops/ads/performance', params);
}

export function buildAdFindingsQuery(query: AdFindingListQuery = {}): string {
  const params = new URLSearchParams();
  if (query.campaign_id?.trim()) params.set('campaign_id', query.campaign_id.trim());
  if (query.status) params.set('status', query.status);
  if (query.anomaly_type) params.set('anomaly_type', query.anomaly_type);
  addPaging(params, query.page, query.page_size, query.sort);
  return withQuery('/api/ops/ads/anomalies', params);
}

export function buildAdImportsQuery(query: AdImportListQuery = {}): string {
  const params = new URLSearchParams();
  if (query.status) params.set('status', query.status);
  addPaging(params, query.page, query.page_size, query.sort);
  return withQuery('/api/ops/ads/imports', params);
}

const STORE_SCOPED = { storeScoped: true } as const;

export const adsApi = {
  listCampaigns(
    query: AdCampaignListQuery = {},
    options: AdsRequestOptions = {},
  ): Promise<PageData<AdCampaign>> {
    return apiData<PageData<AdCampaign>>(buildAdCampaignsQuery(query), {
      ...STORE_SCOPED,
      signal: options.signal,
    });
  },

  createCampaign(
    body: AdCampaignCreateInput,
    idempotencyKey: string | undefined,
    options: AdsRequestOptions = {},
  ): Promise<AdCampaign> {
    return apiData<AdCampaign>('/api/ops/ad-campaigns', {
      ...STORE_SCOPED,
      method: 'POST',
      body,
      idempotencyKey,
      signal: options.signal,
    });
  },

  getCampaign(id: string, options: AdsRequestOptions = {}): Promise<AdCampaign> {
    return apiData<AdCampaign>(`/api/ops/ad-campaigns/${encodeURIComponent(id)}`, {
      ...STORE_SCOPED,
      signal: options.signal,
    });
  },

  resumeCampaign(
    id: string,
    idempotencyKey: string | undefined,
    options: AdsRequestOptions = {},
  ): Promise<AdCampaign> {
    return apiData<AdCampaign>(`/api/ops/ad-campaigns/${encodeURIComponent(id)}/resume`, {
      ...STORE_SCOPED,
      method: 'POST',
      idempotencyKey,
      signal: options.signal,
    });
  },

  getCampaignTarget(id: string, options: AdsRequestOptions = {}): Promise<CampaignTargetConfig> {
    return apiData<CampaignTargetConfig>(
      `/api/ops/ad-campaigns/${encodeURIComponent(id)}/target`,
      {
        ...STORE_SCOPED,
        signal: options.signal,
      },
    );
  },

  updateCampaignTarget(
    id: string,
    body: { target_roas: number },
    idempotencyKey: string | undefined,
    options: AdsRequestOptions = {},
  ): Promise<CampaignTargetConfig> {
    return apiData<CampaignTargetConfig>(
      `/api/ops/ad-campaigns/${encodeURIComponent(id)}/target`,
      {
        ...STORE_SCOPED,
        method: 'PUT',
        body,
        idempotencyKey,
        signal: options.signal,
      },
    );
  },

  getPerformance(
    query: AdPerformanceQuery = {},
    options: AdsRequestOptions = {},
  ): Promise<AdMetrics> {
    return apiData<AdMetrics>(buildAdPerformanceQuery(query), {
      ...STORE_SCOPED,
      signal: options.signal,
    });
  },

  listFindings(
    query: AdFindingListQuery = {},
    options: AdsRequestOptions = {},
  ): Promise<PageData<AdAnomalyFinding>> {
    return apiData<PageData<AdAnomalyFinding>>(buildAdFindingsQuery(query), {
      ...STORE_SCOPED,
      signal: options.signal,
    });
  },

  uploadImport(
    file: File,
    importMode: AdImportMode,
    idempotencyKey: string,
    options: AdsRequestOptions = {},
  ): Promise<AdImportBatchWithApproval> {
    const form = new FormData();
    form.append('file', file);
    form.append('import_mode', importMode);
    return apiData<AdImportBatchWithApproval>('/api/ops/ads/imports', {
      ...STORE_SCOPED,
      method: 'POST',
      body: form,
      idempotencyKey,
      signal: options.signal,
    });
  },

  listImports(
    query: AdImportListQuery = {},
    options: AdsRequestOptions = {},
  ): Promise<PageData<AdImportBatchWithApproval>> {
    return apiData<PageData<AdImportBatchWithApproval>>(buildAdImportsQuery(query), {
      ...STORE_SCOPED,
      signal: options.signal,
    });
  },

  getImport(
    batchId: string,
    options: AdsRequestOptions = {},
  ): Promise<AdImportBatchWithApproval> {
    return apiData<AdImportBatchWithApproval>(
      `/api/ops/ads/imports/${encodeURIComponent(batchId)}`,
      {
        ...STORE_SCOPED,
        signal: options.signal,
      },
    );
  },

  applyImport(
    batchId: string,
    idempotencyKey: string,
    options: AdsRequestOptions = {},
  ): Promise<AdImportBatchWithApproval> {
    return apiData<AdImportBatchWithApproval>(
      `/api/ops/ads/imports/${encodeURIComponent(batchId)}/apply`,
      {
        ...STORE_SCOPED,
        method: 'POST',
        idempotencyKey,
        signal: options.signal,
      },
    );
  },

  rejectImport(
    batchId: string,
    body: { reason: string },
    idempotencyKey: string | undefined,
    options: AdsRequestOptions = {},
  ): Promise<AdImportBatchWithApproval> {
    return apiData<AdImportBatchWithApproval>(
      `/api/ops/ads/imports/${encodeURIComponent(batchId)}/reject`,
      {
        ...STORE_SCOPED,
        method: 'POST',
        body,
        idempotencyKey,
        signal: options.signal,
      },
    );
  },
};
