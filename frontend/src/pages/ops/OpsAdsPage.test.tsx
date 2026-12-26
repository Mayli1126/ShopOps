import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { AdAnomalyFinding, AdCampaign, AdMetrics } from '@/api/types';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import type { StoreRole } from '@/types';
import { OpsAdsPage } from './OpsAdsPage';

vi.mock('@/api/ads', () => ({
  adsApi: {
    listCampaigns: vi.fn(),
    createCampaign: vi.fn(),
    getCampaign: vi.fn(),
    resumeCampaign: vi.fn(),
    getCampaignTarget: vi.fn(),
    updateCampaignTarget: vi.fn(),
    getPerformance: vi.fn(),
    listFindings: vi.fn(),
    uploadImport: vi.fn(),
    listImports: vi.fn(),
    getImport: vi.fn(),
    applyImport: vi.fn(),
    rejectImport: vi.fn(),
  },
}));

vi.mock('@/api/opsActions', () => ({
  opsActionsApi: { createProposal: vi.fn() },
}));

vi.mock('@/api/opsProducts', () => ({
  opsProductsApi: {
    list: vi.fn(),
    get: vi.fn(),
    create: vi.fn(),
    update: vi.fn(),
    checkCompliance: vi.fn(),
    listVersions: vi.fn(),
  },
}));

import { adsApi } from '@/api/ads';
import { opsActionsApi } from '@/api/opsActions';
import { opsProductsApi } from '@/api/opsProducts';

const adsMock = vi.mocked(adsApi);
const actionsMock = vi.mocked(opsActionsApi);
const productsMock = vi.mocked(opsProductsApi);

const campaignActive: AdCampaign = {
  id: 'campaign-active',
  store_id: 'store-1',
  product_id: 'product-1',
  name: '春季投放',
  status: 'ACTIVE',
  budget_cents: 10000,
  target_roas: 2.5,
  start_at: '2027-01-01T00:00:00Z',
  end_at: '2027-01-31T23:59:59Z',
  approval_id: 'approval-c1',
  version: 3,
};

const campaignPaused: AdCampaign = {
  ...campaignActive,
  id: 'campaign-paused',
  name: '暂停活动',
  status: 'PAUSED',
  budget_cents: 5000,
  approval_id: null,
  version: 2,
};

const campaignDraft: AdCampaign = {
  ...campaignActive,
  id: 'campaign-draft',
  name: '草稿活动',
  status: 'DRAFT',
  budget_cents: 20000,
  target_roas: null,
  approval_id: null,
  version: 1,
};

const targetConfig = {
  campaign_id: 'campaign-active',
  target_roas: 2.5,
  effective_target_roas: 2.5,
  source: 'CAMPAIGN',
  version: 3,
  updated_at: '2026-12-26T10:00:00Z',
};

const zeroMetrics: AdMetrics = {
  items: [
    {
      campaign_id: 'campaign-active',
      stat_date: '2026-12-26',
      impressions: 0,
      clicks: 0,
      spend_cents: 0,
      conversions: 0,
      revenue_cents: 0,
    },
  ],
  summary: {
    impressions: 0,
    clicks: 0,
    spend_cents: 0,
    conversions: 0,
    revenue_cents: 0,
    ctr: null,
    cpc: null,
    cvr: null,
    roas: null,
    zero_denominators: ['NO_IMPRESSIONS', 'NO_CLICKS', 'NO_SPEND'],
  },
};

const finding: AdAnomalyFinding = {
  id: 'finding-1',
  store_id: 'store-1',
  campaign_id: 'campaign-active',
  anomaly_type: 'LOW_ROAS',
  stat_date: '2026-12-26',
  severity: 'HIGH',
  status: 'OPEN',
  evidence_json: { current_roas: 0.8, threshold: 2.5, note: '联系 13800138000' },
};

function setActor(role: StoreRole | null, platformRole = 'NONE') {
  useAuthStore.setState({
    status: 'authenticated',
    user: { id: 'u-1', username: 'operator', platform_role: platformRole },
    stores: role ? [{ storeId: 'store-1', name: '演示店铺', role }] : [],
    selectedStoreId: role ? 'store-1' : null,
    storeEpoch: 0,
  });
}

function LocationProbe() {
  const location = useLocation();
  return <div data-testid="location">{`${location.pathname}${location.search}`}</div>;
}

function renderPage(entry = '/ops/ads') {
  return render(
    <MemoryRouter
      initialEntries={[entry]}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route
          path="/ops/ads"
          element={
            <>
              <OpsAdsPage />
              <LocationProbe />
            </>
          }
        />
      </Routes>
    </MemoryRouter>,
  );
}

describe('OpsAdsPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    resetAuthStoreForTests();
    setActor('STORE_ADMIN');
    adsMock.listCampaigns.mockResolvedValue({
      items: [campaignActive, campaignPaused, campaignDraft],
      total: 3,
      page: 1,
      page_size: 20,
    });
    adsMock.getCampaign.mockResolvedValue(campaignActive);
    adsMock.getCampaignTarget.mockResolvedValue(targetConfig);
    adsMock.updateCampaignTarget.mockResolvedValue({
      ...targetConfig,
      target_roas: 4.2,
      version: 4,
    });
    adsMock.getPerformance.mockResolvedValue(zeroMetrics);
    adsMock.listFindings.mockResolvedValue({
      items: [finding],
      total: 1,
      page: 1,
      page_size: 20,
    });
    productsMock.list.mockResolvedValue({
      items: [
        {
          id: 'product-1',
          store_id: 'store-1',
          spu_code: 'SPU-1',
          title: '星耀手机',
          status: 'ONLINE',
          current_version_no: 1,
        },
      ],
      total: 1,
      page: 1,
      page_size: 100,
    });
    actionsMock.createProposal.mockResolvedValue({
      approval_id: 'approval-pause',
      status: 'PENDING',
      approval_mode: 'APPROVAL',
    });
  });

  afterEach(() => {
    cleanup();
    resetAuthStoreForTests();
  });

  it('renders campaign cards, restores URL filters and limits write entry by role', async () => {
    renderPage('/ops/ads?status=ACTIVE&product_id=product-1&page=2&sort=created_at');
    expect(await screen.findByTestId('ad-campaign-card-campaign-active')).toBeInTheDocument();
    expect(adsMock.listCampaigns).toHaveBeenCalledWith(
      {
        status: 'ACTIVE',
        product_id: 'product-1',
        page: 2,
        page_size: 20,
        sort: 'created_at',
      },
      expect.anything(),
    );
    expect(screen.getByTestId('location')).toHaveTextContent(
      'status=ACTIVE&product_id=product-1&page=2&sort=created_at',
    );
    const activeCard = screen.getByTestId('ad-campaign-card-campaign-active');
    expect(activeCard).toHaveTextContent('投放中');
    expect(activeCard).toHaveTextContent('预算：¥100.00');
    expect(activeCard).toHaveTextContent('目标 ROAS：2.5');
    expect(activeCard).toHaveTextContent('版本：v3');
    expect(activeCard).toHaveTextContent('开始时间');
    expect(screen.getByTestId('ad-campaign-approval-link-campaign-active')).toHaveAttribute(
      'href',
      '/ops/approvals/approval-c1',
    );
    expect(screen.getByTestId('create-ad-campaign')).toBeInTheDocument();
    expect(screen.getByTestId('go-ad-imports').closest('a')).toHaveAttribute(
      'href',
      '/ops/ads/imports',
    );
    expect(screen.getByTestId('ad-campaign-card-campaign-draft')).toHaveTextContent('目标 ROAS：未配置');
    cleanup();

    setActor('CS');
    renderPage();
    await screen.findByTestId('ad-campaign-card-campaign-active');
    expect(screen.getByText('只读')).toBeInTheDocument();
    expect(screen.queryByTestId('create-ad-campaign')).not.toBeInTheDocument();
    // open detail as read-only
    fireEvent.click(screen.getByTestId('view-ad-campaign-campaign-active'));
    expect(await screen.findByTestId('ad-campaign-detail-drawer')).toBeInTheDocument();
    await screen.findByTestId('ad-campaign-status');
    expect(screen.queryByTestId('ad-propose-pause')).not.toBeInTheDocument();
    expect(screen.queryByTestId('ad-edit-target')).not.toBeInTheDocument();
    cleanup();

    setActor('APPROVER');
    renderPage();
    await screen.findByTestId('ad-campaign-card-campaign-active');
    expect(screen.queryByTestId('create-ad-campaign')).not.toBeInTheDocument();
    cleanup();

    setActor('STORE_ADMIN', 'PLATFORM_ADMIN');
    adsMock.listCampaigns.mockClear();
    renderPage();
    expect(await screen.findByText('平台管理员不进入广告管理')).toBeInTheDocument();
    expect(adsMock.listCampaigns).not.toHaveBeenCalled();
  });

  it('validates and creates a draft with idempotency key retry and refresh', async () => {
    adsMock.createCampaign
      .mockRejectedValueOnce(new ApiError({ code: 'VALIDATION_ERROR', httpStatus: 400 }))
      .mockResolvedValueOnce({ ...campaignDraft, id: 'campaign-created', name: '新活动' });
    renderPage();
    await screen.findByTestId('ad-campaign-card-campaign-active');
    fireEvent.click(screen.getByTestId('create-ad-campaign'));
    expect(await screen.findByTestId('ad-campaign-create-modal')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('ad-campaign-create-submit'));
    expect(await screen.findByTestId('ad-campaign-create-validation-error')).toHaveTextContent(
      '请选择关联商品',
    );
    expect(adsMock.createCampaign).not.toHaveBeenCalled();

    fireEvent.mouseDown(screen.getByRole('combobox', { name: '关联商品' }));
    fireEvent.click(await screen.findByText('星耀手机（SPU-1）'));
    fireEvent.change(screen.getByTestId('ad-campaign-name'), { target: { value: '  新活动  ' } });
    fireEvent.change(screen.getByTestId('ad-campaign-budget'), { target: { value: '200' } });
    fireEvent.change(screen.getByTestId('ad-campaign-target-roas'), { target: { value: '3.5' } });
    fireEvent.change(screen.getByTestId('ad-campaign-start-at'), {
      target: { value: '2027-01-01T00:00:00Z' },
    });
    fireEvent.change(screen.getByTestId('ad-campaign-end-at'), {
      target: { value: '2027-01-31T23:59:59Z' },
    });
    fireEvent.click(screen.getByTestId('ad-campaign-create-submit'));
    fireEvent.click(screen.getByTestId('ad-campaign-create-submit'));
    await waitFor(() => expect(adsMock.createCampaign).toHaveBeenCalledTimes(1));
    const [body, key] = adsMock.createCampaign.mock.calls[0];
    expect(body).toEqual({
      product_id: 'product-1',
      name: '新活动',
      budget_cents: 20000,
      target_roas: 3.5,
      start_at: '2027-01-01T00:00:00Z',
      end_at: '2027-01-31T23:59:59Z',
    });
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(key?.[14]).toBe('7');
    expect(await screen.findByTestId('ad-campaign-create-error')).toHaveTextContent('请求参数');

    fireEvent.click(screen.getByTestId('ad-campaign-create-submit'));
    await waitFor(() => expect(adsMock.createCampaign).toHaveBeenCalledTimes(2));
    expect(adsMock.createCampaign.mock.calls[1][1]).toBe(key);
    await waitFor(() => expect(adsMock.listCampaigns).toHaveBeenCalledTimes(2));
    expect(await screen.findByTestId('ad-campaigns-notice')).toHaveTextContent('广告活动草稿已创建');
    expect(screen.queryByTestId('ad-campaign-create-modal')).not.toBeInTheDocument();
  });

  it('renders campaign detail, performance null markers, findings and sanitized evidence', async () => {
    renderPage();
    await screen.findByTestId('ad-campaign-card-campaign-active');
    fireEvent.click(screen.getByTestId('view-ad-campaign-campaign-active'));
    expect(await screen.findByTestId('ad-campaign-detail-drawer')).toBeInTheDocument();
    expect(await screen.findByTestId('ad-campaign-status')).toHaveTextContent('投放中');
    expect(screen.getByTestId('ad-campaign-approval-link')).toHaveAttribute(
      'href',
      '/ops/approvals/approval-c1',
    );
    expect(adsMock.getPerformance).toHaveBeenCalledWith(
      expect.objectContaining({ campaign_id: 'campaign-active' }),
      expect.anything(),
    );
    expect(await screen.findByTestId('ad-target-card')).toHaveTextContent('活动目标 ROAS：2.5');
    expect(screen.getByTestId('ad-target-card')).toHaveTextContent('生效阈值：2.5');
    expect(screen.getByTestId('ad-target-card')).toHaveTextContent('来源：CAMPAIGN');
    expect(screen.getByTestId('ad-metric-ctr')).toHaveTextContent('CTR：null（NO_IMPRESSIONS）');
    expect(screen.getByTestId('ad-metric-cpc')).toHaveTextContent('CPC：null（NO_CLICKS）');
    expect(screen.getByTestId('ad-metric-cvr')).toHaveTextContent('CVR：null（NO_CLICKS）');
    expect(screen.getByTestId('ad-metric-roas')).toHaveTextContent('ROAS：null（NO_SPEND）');
    expect(screen.getByTestId('ad-zero-markers')).toHaveTextContent('NO_IMPRESSIONS');
    expect(screen.getByTestId('ad-zero-markers')).toHaveTextContent('NO_CLICKS');
    expect(screen.getByTestId('ad-zero-markers')).toHaveTextContent('NO_SPEND');
    expect(await screen.findByTestId('ad-finding-finding-1')).toHaveTextContent('低 ROAS');
    const evidence = screen.getByTestId('ad-finding-evidence-finding-1');
    expect(evidence).toHaveTextContent('current_roas');
    expect(evidence).toHaveTextContent('threshold');
    expect(evidence).toHaveTextContent('138****8000');
    expect(evidence.textContent).not.toContain('13800138000');
    expect(screen.getByTestId('ad-propose-pause')).toBeInTheDocument();
    expect(screen.getByTestId('ad-propose-budget')).toBeInTheDocument();
    expect(screen.getByTestId('ad-edit-target')).toBeInTheDocument();
    expect(screen.queryByTestId('ad-resume-button')).not.toBeInTheDocument();
  });

  it('submits pause/budget proposals, edits target ROAS directly and refreshes', async () => {
    actionsMock.createProposal
      .mockResolvedValueOnce({
        approval_id: 'approval-pause',
        status: 'PENDING',
        approval_mode: 'APPROVAL',
      })
      .mockResolvedValueOnce({
        approval_id: 'approval-budget',
        status: 'PENDING',
        approval_mode: 'APPROVAL',
      });
    renderPage();
    await screen.findByTestId('ad-campaign-card-campaign-active');
    fireEvent.click(screen.getByTestId('view-ad-campaign-campaign-active'));
    await screen.findByTestId('ad-propose-pause');

    // pause proposal
    fireEvent.click(screen.getByTestId('ad-propose-pause'));
    expect(await screen.findByTestId('ad-action-modal')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('ad-action-submit'));
    fireEvent.click(screen.getByTestId('ad-action-submit'));
    await waitFor(() => expect(actionsMock.createProposal).toHaveBeenCalledTimes(1));
    const [pauseBody, pauseKey] = actionsMock.createProposal.mock.calls[0];
    expect(pauseBody).toMatchObject({
      action_type: 'PAUSE_AD_CAMPAIGN',
      approval_mode: 'APPROVAL',
      params: { campaign_id: 'campaign-active' },
    });
    expect(pauseKey[14]).toBe('7');
    await waitFor(() => expect(adsMock.getCampaign).toHaveBeenCalledTimes(2));
    const pauseNotice = await screen.findByTestId('ad-campaign-notice');
    expect(pauseNotice).toHaveTextContent('暂停投放审批提案');
    expect(screen.getByTestId('ad-proposal-approval-link')).toHaveAttribute(
      'href',
      '/ops/approvals/approval-pause',
    );
    expect(screen.queryByTestId('ad-action-modal')).not.toBeInTheDocument();

    // budget proposal
    fireEvent.click(await screen.findByTestId('ad-propose-budget'));
    expect(await screen.findByTestId('ad-action-modal')).toBeInTheDocument();
    fireEvent.change(screen.getByTestId('ad-budget-input'), { target: { value: '100' } });
    fireEvent.click(screen.getByTestId('ad-action-submit'));
    expect(await screen.findByTestId('ad-action-validation-error')).toHaveTextContent(
      '需与当前预算不同',
    );
    fireEvent.change(screen.getByTestId('ad-budget-input'), { target: { value: '150.50' } });
    fireEvent.click(screen.getByTestId('ad-action-submit'));
    await waitFor(() => expect(actionsMock.createProposal).toHaveBeenCalledTimes(2));
    expect(actionsMock.createProposal.mock.calls[1][0]).toMatchObject({
      action_type: 'UPDATE_AD_CAMPAIGN_BUDGET',
      approval_mode: 'APPROVAL',
      params: { campaign_id: 'campaign-active', new_budget_cents: 15050 },
    });
    await waitFor(() => expect(adsMock.getCampaign).toHaveBeenCalledTimes(3));
    expect(await screen.findByTestId('ad-campaign-notice')).toHaveTextContent('预算调整审批提案');

    // target ROAS direct PUT
    fireEvent.click(await screen.findByTestId('ad-edit-target'));
    expect(await screen.findByTestId('ad-target-modal')).toBeInTheDocument();
    fireEvent.change(screen.getByTestId('ad-target-roas-input'), { target: { value: '-1' } });
    fireEvent.click(screen.getByTestId('ad-target-submit'));
    expect(await screen.findByTestId('ad-target-validation-error')).toHaveTextContent('非负数字');
    fireEvent.change(screen.getByTestId('ad-target-roas-input'), { target: { value: '4.2' } });
    fireEvent.click(screen.getByTestId('ad-target-submit'));
    await waitFor(() => expect(adsMock.updateCampaignTarget).toHaveBeenCalledTimes(1));
    const [campaignId, targetBody, targetKey] = adsMock.updateCampaignTarget.mock.calls[0];
    expect(campaignId).toBe('campaign-active');
    expect(targetBody).toEqual({ target_roas: 4.2 });
    expect(targetKey).toMatch(/^[0-9a-f-]{36}$/);
    await waitFor(() => expect(adsMock.getCampaign).toHaveBeenCalledTimes(4));
    expect(await screen.findByTestId('ad-campaign-notice')).toHaveTextContent(
      '已生成异常 finding 保留当时证据',
    );
  });

  it('resumes a paused campaign with same-key retry and switches to anomaly findings tab', async () => {
    adsMock.listCampaigns.mockResolvedValueOnce({
      items: [campaignPaused],
      total: 1,
      page: 1,
      page_size: 20,
    });
    adsMock.getCampaign.mockResolvedValue(campaignPaused);
    adsMock.resumeCampaign
      .mockRejectedValueOnce(new ApiError({ code: 'STATE_CONFLICT', httpStatus: 409 }))
      .mockResolvedValueOnce({ ...campaignPaused, status: 'ACTIVE', version: 3 });
    renderPage();
    await screen.findByTestId('ad-campaign-card-campaign-paused');
    fireEvent.click(screen.getByTestId('view-ad-campaign-campaign-paused'));
    await screen.findByTestId('ad-resume-button');
    fireEvent.click(screen.getByTestId('ad-resume-button'));
    fireEvent.click(screen.getByTestId('ad-resume-button'));
    await waitFor(() => expect(adsMock.resumeCampaign).toHaveBeenCalledTimes(1));
    const [resumeId, resumeKey] = adsMock.resumeCampaign.mock.calls[0];
    expect(resumeId).toBe('campaign-paused');
    expect(resumeKey).toMatch(/^[0-9a-f-]{36}$/);
    expect(await screen.findByTestId('ad-campaign-action-error')).toHaveTextContent(
      '当前业务状态',
    );
    expect(adsMock.getCampaign).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByTestId('ad-resume-button'));
    await waitFor(() => expect(adsMock.resumeCampaign).toHaveBeenCalledTimes(2));
    expect(adsMock.resumeCampaign.mock.calls[1][1]).toBe(resumeKey);
    await waitFor(() => expect(adsMock.getCampaign).toHaveBeenCalledTimes(2));
    expect(await screen.findByTestId('ad-campaign-notice')).toHaveTextContent('已人工恢复投放');
    cleanup();

    // anomalies tab with URL query restoration
    adsMock.listCampaigns.mockResolvedValue({ items: [], total: 0, page: 1, page_size: 20 });
    adsMock.listFindings.mockClear();
    renderPage(
      '/ops/ads?campaign_id=campaign-active&status=OPEN&anomaly_type=LOW_ROAS&page=2&sort=created_at',
    );
    await screen.findByText('暂无广告活动');
    fireEvent.click(screen.getByRole('tab', { name: '异常发现' }));
    expect(await screen.findByTestId('ad-finding-card-finding-1')).toBeInTheDocument();
    expect(adsMock.listFindings).toHaveBeenCalledWith(
      {
        campaign_id: 'campaign-active',
        status: 'OPEN',
        anomaly_type: 'LOW_ROAS',
        page: 2,
        page_size: 20,
        sort: 'created_at',
      },
      expect.anything(),
    );
    expect(screen.getByTestId('ad-finding-card-finding-1')).toHaveTextContent('高 / HIGH');
    expect(screen.getByTestId('ad-finding-card-evidence-finding-1')).toHaveTextContent('138****8000');
  });
});
