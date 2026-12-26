import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  adsApi,
  buildAdCampaignsQuery,
  buildAdFindingsQuery,
  buildAdImportsQuery,
  buildAdPerformanceQuery,
} from './ads';
import { clearAccessToken, setAccessToken } from '@/auth/tokenMemory';
import { clearRequestStoreId, setRequestStoreId } from '@/auth/storeContext';

function ok<T>(data: T, status = 200): Response {
  return new Response(
    JSON.stringify({ code: 'OK', message: 'success', data, trace_id: 't', request_id: 'r' }),
    { status, headers: { 'Content-Type': 'application/json' } },
  );
}

const campaign = {
  id: 'campaign-1',
  store_id: 'store-1',
  product_id: 'product-1',
  name: '活动一',
  status: 'ACTIVE',
  budget_cents: 10000,
  version: 2,
};
const batch = {
  id: 'batch-1',
  store_id: 'store-1',
  file_sha256: 'a'.repeat(64),
  import_mode: 'OVERWRITE',
  status: 'READY',
};
const page = <T,>(item: T) => ({ items: [item], total: 1, page: 1, page_size: 20 });

describe('ads API (D26)', () => {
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

  it('builds campaign/performance/finding/import queries with whitelisted params', () => {
    expect(
      buildAdCampaignsQuery({ status: 'ACTIVE', product_id: ' product-1 ', page: 2, page_size: 50, sort: 'created_at' }),
    ).toBe('/api/ops/ad-campaigns?status=ACTIVE&product_id=product-1&page=2&page_size=50&sort=created_at');
    expect(buildAdCampaignsQuery({ sort: 'updated_at' as never, page: 0 })).toBe('/api/ops/ad-campaigns');
    expect(
      buildAdPerformanceQuery({
        from: '2026-12-01T00:00:00Z',
        to: '2026-12-31T23:59:59Z',
        campaign_id: 'campaign-1',
        product_id: 'product-1',
        metrics: 'impressions,ctr',
      }),
    ).toBe('/api/ops/ads/performance?from=2026-12-01T00%3A00%3A00Z&to=2026-12-31T23%3A59%3A59Z&campaign_id=campaign-1&product_id=product-1&metrics=impressions%2Cctr');
    expect(
      buildAdFindingsQuery({ campaign_id: 'campaign-1', status: 'OPEN', anomaly_type: 'LOW_ROAS', page: 2, sort: 'created_at' }),
    ).toBe('/api/ops/ads/anomalies?campaign_id=campaign-1&status=OPEN&anomaly_type=LOW_ROAS&page=2&sort=created_at');
    expect(buildAdImportsQuery({ status: 'READY', page: 1, sort: '-created_at' })).toBe(
      '/api/ops/ads/imports?status=READY&page=1&sort=-created_at',
    );
  });

  it('lists/creates/gets/resumes campaigns and reads/updates target ROAS with store scope and keys', async () => {
    fetchMock.mockResolvedValueOnce(ok(page(campaign)));
    await adsApi.listCampaigns({ status: 'ACTIVE' });
    let [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/ops/ad-campaigns?status=ACTIVE');
    let headers = init.headers as Record<string, string>;
    expect(headers['X-Store-Id']).toBe('store-1');
    expect(headers.Authorization).toBe('Bearer ops-token');

    fetchMock.mockResolvedValueOnce(ok({ ...campaign, status: 'DRAFT' }, 201));
    const createBody = {
      product_id: 'product-1',
      name: '活动一',
      budget_cents: 10000,
      target_roas: 2.5,
      start_at: '2027-01-01T00:00:00Z',
      end_at: null,
    };
    await adsApi.createCampaign(createBody, 'idem-ad-create-1');
    [url, init] = fetchMock.mock.calls[1] as [string, RequestInit];
    expect(url).toBe('/api/ops/ad-campaigns');
    expect(init.method).toBe('POST');
    expect(JSON.parse(String(init.body))).toEqual(createBody);
    headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-ad-create-1');
    expect(headers['X-Store-Id']).toBe('store-1');

    fetchMock.mockResolvedValueOnce(ok(campaign));
    await adsApi.getCampaign('campaign-1');
    [url, init] = fetchMock.mock.calls[2] as [string, RequestInit];
    expect(url).toBe('/api/ops/ad-campaigns/campaign-1');
    expect((init.headers as Record<string, string>)['X-Store-Id']).toBe('store-1');

    fetchMock.mockResolvedValueOnce(ok({ ...campaign, status: 'ACTIVE' }));
    await adsApi.resumeCampaign('campaign-1', 'idem-resume-1');
    [url, init] = fetchMock.mock.calls[3] as [string, RequestInit];
    expect(url).toBe('/api/ops/ad-campaigns/campaign-1/resume');
    expect(init.method).toBe('POST');
    expect(init.body).toBeUndefined();
    headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-resume-1');
    expect(headers['X-Store-Id']).toBe('store-1');

    fetchMock.mockResolvedValueOnce(ok({ campaign_id: 'campaign-1', target_roas: 2.5 }));
    await adsApi.getCampaignTarget('campaign-1');
    [url, init] = fetchMock.mock.calls[4] as [string, RequestInit];
    expect(url).toBe('/api/ops/ad-campaigns/campaign-1/target');
    expect((init.headers as Record<string, string>)['X-Store-Id']).toBe('store-1');

    fetchMock.mockResolvedValueOnce(ok({ campaign_id: 'campaign-1', target_roas: 3.2 }));
    await adsApi.updateCampaignTarget('campaign-1', { target_roas: 3.2 }, 'idem-target-1');
    [url, init] = fetchMock.mock.calls[5] as [string, RequestInit];
    expect(url).toBe('/api/ops/ad-campaigns/campaign-1/target');
    expect(init.method).toBe('PUT');
    expect(JSON.parse(String(init.body))).toEqual({ target_roas: 3.2 });
    headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-target-1');
    expect(headers['X-Store-Id']).toBe('store-1');
  });

  it('reads performance/findings and uploads/applies/rejects imports with multipart and keys', async () => {
    fetchMock.mockResolvedValueOnce(
      ok({ items: [], summary: { impressions: 0, ctr: null } }),
    );
    await adsApi.getPerformance({ campaign_id: 'campaign-1', metrics: 'ctr' });
    let [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/ops/ads/performance?campaign_id=campaign-1&metrics=ctr');
    expect((init.headers as Record<string, string>)['X-Store-Id']).toBe('store-1');

    fetchMock.mockResolvedValueOnce(ok(page({ id: 'finding-1', campaign_id: 'campaign-1' })));
    await adsApi.listFindings({ campaign_id: 'campaign-1', status: 'OPEN', anomaly_type: 'LOW_ROAS' });
    [url, init] = fetchMock.mock.calls[1] as [string, RequestInit];
    expect(url).toBe('/api/ops/ads/anomalies?campaign_id=campaign-1&status=OPEN&anomaly_type=LOW_ROAS');

    const file = new File(['campaign_id,stat_date\n'], 'ads.csv', { type: 'text/csv' });
    fetchMock.mockResolvedValueOnce(ok(batch, 201));
    await adsApi.uploadImport(file, 'OVERWRITE', 'idem-upload-1');
    [url, init] = fetchMock.mock.calls[2] as [string, RequestInit];
    expect(url).toBe('/api/ops/ads/imports');
    expect(init.method).toBe('POST');
    expect(init.body).toBeInstanceOf(FormData);
    const form = init.body as FormData;
    expect(form.get('import_mode')).toBe('OVERWRITE');
    expect((form.get('file') as File).name).toBe('ads.csv');
    let headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-upload-1');
    expect(headers['X-Store-Id']).toBe('store-1');
    expect(headers['Content-Type']).toBeUndefined();

    fetchMock.mockResolvedValueOnce(ok(page(batch)));
    await adsApi.listImports({ status: 'READY' });
    [url] = fetchMock.mock.calls[3] as [string, RequestInit];
    expect(url).toBe('/api/ops/ads/imports?status=READY');

    fetchMock.mockResolvedValueOnce(ok(batch));
    await adsApi.getImport('batch-1');
    [url, init] = fetchMock.mock.calls[4] as [string, RequestInit];
    expect(url).toBe('/api/ops/ads/imports/batch-1');
    expect((init.headers as Record<string, string>)['X-Store-Id']).toBe('store-1');

    fetchMock.mockResolvedValueOnce(ok({ ...batch, status: 'APPLIED' }));
    await adsApi.applyImport('batch-1', 'idem-apply-1');
    [url, init] = fetchMock.mock.calls[5] as [string, RequestInit];
    expect(url).toBe('/api/ops/ads/imports/batch-1/apply');
    expect(init.method).toBe('POST');
    expect(init.body).toBeUndefined();
    headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-apply-1');
    expect(headers['X-Store-Id']).toBe('store-1');

    fetchMock.mockResolvedValueOnce(ok({ ...batch, status: 'REJECTED' }));
    await adsApi.rejectImport('batch-1', { reason: ' 数据有误 ' }, 'idem-reject-1');
    [url, init] = fetchMock.mock.calls[6] as [string, RequestInit];
    expect(url).toBe('/api/ops/ads/imports/batch-1/reject');
    expect(init.method).toBe('POST');
    expect(JSON.parse(String(init.body))).toEqual({ reason: ' 数据有误 ' });
    headers = init.headers as Record<string, string>;
    expect(headers['Idempotency-Key']).toBe('idem-reject-1');
  });
});
