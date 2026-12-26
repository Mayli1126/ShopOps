import { useCallback, useMemo, useState } from 'react';
import { Alert, Button, Card, Input, Pagination, Select, Space, Tabs, Tag, Typography } from 'antd';
import { Link, useSearchParams } from 'react-router-dom';
import { adsApi } from '@/api/ads';
import { errorMessage, isApiError } from '@/api/errors';
import type {
  AdAnomalyType,
  AdCampaign,
  AdCampaignStatus,
  FindingStatus,
} from '@/api/types';
import { isPlatformAdmin, selectedStoreRole } from '@/auth/access';
import { useAuthStore } from '@/auth/authStore';
import { StateView } from '@/components/states/StateView';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import { formatDateTime, formatPriceCents } from '@/pages/consumer/consumerUtils';
import { useConsumerResource } from '@/pages/consumer/useConsumerResource';
import { formatSanitizedJson } from './approvalUtils';
import { severityColor, severityLabel } from './opsProductUtils';
import { AdCampaignCreateModal } from './components/AdCampaignCreateModal';
import { AdCampaignDetailDrawer } from './components/AdCampaignDetailDrawer';
import {
  AD_ANOMALY_TYPES,
  AD_ANOMALY_TYPE_LABELS,
  AD_CAMPAIGN_STATUSES,
  AD_CAMPAIGN_STATUS_LABELS,
  AD_SORT_OPTIONS,
  FINDING_STATUSES,
  FINDING_STATUS_LABELS,
  adAnomalyTypeLabel,
  adCampaignStatusColor,
  adCampaignStatusLabel,
  buildAdCampaignsParams,
  buildAdFindingsParams,
  canManageAds,
  findingStatusColor,
  findingStatusLabel,
  parseAdCampaignsParams,
  parseAdFindingsParams,
  type AdCampaignsUrlState,
  type AdFindingsUrlState,
} from './adsUtils';

const CAMPAIGN_STATUS_OPTIONS = [
  { value: '', label: '全部状态' },
  ...AD_CAMPAIGN_STATUSES.map((status) => ({
    value: status,
    label: AD_CAMPAIGN_STATUS_LABELS[status],
  })),
];

const FINDING_STATUS_OPTIONS = [
  { value: '', label: '全部状态' },
  ...FINDING_STATUSES.map((status) => ({
    value: status,
    label: FINDING_STATUS_LABELS[status],
  })),
];

const FINDING_TYPE_OPTIONS = [
  { value: '', label: '全部异常类型' },
  ...AD_ANOMALY_TYPES.map((type) => ({
    value: type,
    label: AD_ANOMALY_TYPE_LABELS[type],
  })),
];

function AdsCampaignsTab({ canWrite }: { canWrite: boolean }) {
  const [searchParams, setSearchParams] = useSearchParams();
  const searchKey = searchParams.toString();
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const [selectedCampaignId, setSelectedCampaignId] = useState<string | null>(null);
  const [createOpen, setCreateOpen] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);

  const state = useMemo(
    () => parseAdCampaignsParams(new URLSearchParams(searchKey)),
    [searchKey],
  );

  const resource = useConsumerResource(
    `ad-campaigns:${selectedStoreId ?? ''}:${state.status}:${state.productId}:${state.page}:${state.pageSize}:${state.sort}`,
    (signal) =>
      adsApi.listCampaigns(
        {
          status: state.status || undefined,
          product_id: state.productId || undefined,
          page: state.page,
          page_size: state.pageSize,
          sort: state.sort,
        },
        { signal },
      ),
  );

  const update = useCallback(
    (patch: Partial<AdCampaignsUrlState>, options: { resetPage?: boolean } = {}) => {
      const next: AdCampaignsUrlState = { ...state, ...patch };
      if (options.resetPage !== false && patch.page === undefined) next.page = 1;
      setSearchParams(buildAdCampaignsParams(next));
    },
    [setSearchParams, state],
  );

  const resetFilters = useCallback(() => setSearchParams(new URLSearchParams()), [setSearchParams]);

  if (resource.loading && !resource.data) {
    return <StateView kind="loading" description="正在加载广告活动…" />;
  }
  if (resource.error && !resource.data) {
    if (isApiError(resource.error) && resource.error.httpStatus === 403) {
      return (
        <StateView
          kind="forbidden"
          title="无权查看广告活动"
          description="当前账号没有访问该店铺广告活动的权限。"
        />
      );
    }
    return (
      <StateView
        kind="error"
        title="广告活动加载失败"
        description={errorMessage(resource.error)}
        error={resource.error instanceof Error ? resource.error : null}
        onRetry={resource.retry}
      />
    );
  }

  const campaigns = resource.data?.items ?? [];
  const total = resource.data?.total ?? 0;
  const hasFilters = Boolean(state.status || state.productId);

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }}>
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap' }}>
        <Space wrap data-testid="ad-campaign-filters">
          <Select
            aria-label="筛选广告活动状态"
            value={state.status || ''}
            options={CAMPAIGN_STATUS_OPTIONS}
            onChange={(status: AdCampaignStatus | '') => update({ status })}
            style={{ minWidth: 150 }}
          />
          <Input
            key={`product-${state.productId}`}
            aria-label="商品 ID"
            data-testid="ad-filter-product"
            placeholder="按商品 ID 查询"
            defaultValue={state.productId}
            style={{ width: 250 }}
            onBlur={(event) => {
              const value = event.target.value.trim();
              if (value !== state.productId) update({ productId: value });
            }}
            onPressEnter={(event) => {
              const value = (event.target as HTMLInputElement).value.trim();
              if (value !== state.productId) update({ productId: value });
            }}
          />
          <Select
            aria-label="排序方式"
            value={state.sort}
            options={[...AD_SORT_OPTIONS]}
            onChange={(sort: '-created_at' | 'created_at') => update({ sort })}
            style={{ minWidth: 140 }}
          />
          <Button
            onClick={resetFilters}
            disabled={!hasFilters && state.page === 1 && state.sort === '-created_at'}
          >
            重置筛选
          </Button>
        </Space>
        {canWrite ? (
          <Button
            type="primary"
            data-testid="create-ad-campaign"
            onClick={() => setCreateOpen(true)}
          >
            新建广告活动草稿
          </Button>
        ) : null}
      </div>

      {notice ? (
        <Alert type="success" showIcon message={notice} data-testid="ad-campaigns-notice" />
      ) : null}

      {campaigns.length === 0 ? (
        <StateView
          kind="empty"
          title="暂无广告活动"
          description={hasFilters ? '当前筛选条件下没有本店广告活动。' : '当前店铺暂无广告活动。'}
          action={
            hasFilters ? (
              <Button type="primary" onClick={resetFilters}>
                清空筛选
              </Button>
            ) : canWrite ? (
              <Button type="primary" onClick={() => setCreateOpen(true)}>
                新建广告活动草稿
              </Button>
            ) : undefined
          }
        />
      ) : (
        <Space direction="vertical" size="middle" style={{ width: '100%' }}>
          {campaigns.map((campaign) => (
            <Card key={campaign.id} size="small" data-testid={`ad-campaign-card-${campaign.id}`}>
              <div
                style={{
                  display: 'flex',
                  justifyContent: 'space-between',
                  gap: 16,
                  flexWrap: 'wrap',
                }}
              >
                <Space direction="vertical" size="small" style={{ flex: 1, minWidth: 260 }}>
                  <Space wrap>
                    <Tag
                      color={adCampaignStatusColor(campaign.status)}
                      data-testid={`ad-campaign-status-${campaign.id}`}
                    >
                      {adCampaignStatusLabel(campaign.status)}
                    </Tag>
                    <Typography.Text strong>{campaign.name}</Typography.Text>
                    {campaign.version != null ? <Tag>版本：v{campaign.version}</Tag> : null}
                  </Space>
                  <Space wrap size="middle">
                    <Typography.Text type="secondary">活动 ID：{campaign.id}</Typography.Text>
                    {campaign.product_id ? (
                      <Typography.Text type="secondary">
                        商品 ID：{campaign.product_id}
                      </Typography.Text>
                    ) : null}
                    <Typography.Text>
                      预算：{formatPriceCents(campaign.budget_cents)}
                    </Typography.Text>
                    <Typography.Text>
                      目标 ROAS：{campaign.target_roas == null ? '未配置' : campaign.target_roas}
                    </Typography.Text>
                  </Space>
                  <Space wrap size="middle">
                    <Typography.Text type="secondary">
                      开始时间：{formatDateTime(campaign.start_at)}
                    </Typography.Text>
                    <Typography.Text type="secondary">
                      结束时间：{formatDateTime(campaign.end_at)}
                    </Typography.Text>
                    {campaign.approval_id ? (
                      <Link
                        to={`/ops/approvals/${campaign.approval_id}`}
                        data-testid={`ad-campaign-approval-link-${campaign.id}`}
                      >
                        查看审批
                      </Link>
                    ) : null}
                  </Space>
                </Space>
                <Space wrap align="start">
                  <Button
                    type="primary"
                    data-testid={`view-ad-campaign-${campaign.id}`}
                    onClick={() => setSelectedCampaignId(campaign.id)}
                  >
                    详情/指标/异常
                  </Button>
                </Space>
              </div>
            </Card>
          ))}
        </Space>
      )}

      {total > 0 ? (
        <div style={{ display: 'flex', justifyContent: 'center' }}>
          <Pagination
            current={state.page}
            pageSize={state.pageSize}
            total={total}
            showSizeChanger={false}
            showTotal={(count) => `共 ${count} 个活动`}
            onChange={(page) => update({ page }, { resetPage: false })}
          />
        </div>
      ) : null}

      {createOpen ? (
        <AdCampaignCreateModal
          onClose={() => setCreateOpen(false)}
          onSuccess={() => {
            setCreateOpen(false);
            setNotice('广告活动草稿已创建，已刷新列表。');
            resource.retry();
          }}
        />
      ) : null}

      {selectedCampaignId ? (
        <AdCampaignDetailDrawer
          campaignId={selectedCampaignId}
          canWrite={canWrite}
          onClose={() => {
            setSelectedCampaignId(null);
            resource.retry();
          }}
        />
      ) : null}
    </Space>
  );
}

function AdsAnomaliesTab() {
  const [searchParams, setSearchParams] = useSearchParams();
  const searchKey = searchParams.toString();
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);

  const state = useMemo(
    () => parseAdFindingsParams(new URLSearchParams(searchKey)),
    [searchKey],
  );

  const resource = useConsumerResource(
    `ad-findings:${selectedStoreId ?? ''}:${state.campaignId}:${state.status}:${state.anomalyType}:${state.page}:${state.pageSize}:${state.sort}`,
    (signal) =>
      adsApi.listFindings(
        {
          campaign_id: state.campaignId || undefined,
          status: state.status || undefined,
          anomaly_type: state.anomalyType || undefined,
          page: state.page,
          page_size: state.pageSize,
          sort: state.sort,
        },
        { signal },
      ),
  );

  const update = useCallback(
    (patch: Partial<AdFindingsUrlState>, options: { resetPage?: boolean } = {}) => {
      const next: AdFindingsUrlState = { ...state, ...patch };
      if (options.resetPage !== false && patch.page === undefined) next.page = 1;
      setSearchParams(buildAdFindingsParams(next));
    },
    [setSearchParams, state],
  );

  const resetFilters = useCallback(() => setSearchParams(new URLSearchParams()), [setSearchParams]);

  if (resource.loading && !resource.data) {
    return <StateView kind="loading" description="正在加载广告异常发现…" />;
  }
  if (resource.error && !resource.data) {
    if (isApiError(resource.error) && resource.error.httpStatus === 403) {
      return (
        <StateView
          kind="forbidden"
          title="无权查看广告异常"
          description="当前账号没有访问该店铺广告异常的权限。"
        />
      );
    }
    return (
      <StateView
        kind="error"
        title="广告异常发现加载失败"
        description={errorMessage(resource.error)}
        error={resource.error instanceof Error ? resource.error : null}
        onRetry={resource.retry}
      />
    );
  }

  const findings = resource.data?.items ?? [];
  const total = resource.data?.total ?? 0;
  const hasFilters = Boolean(state.campaignId || state.status || state.anomalyType);

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }}>
      <Space wrap data-testid="ad-finding-filters">
        <Input
          key={`campaign-${state.campaignId}`}
          aria-label="活动 ID"
          data-testid="ad-finding-filter-campaign"
          placeholder="按活动 ID 查询"
          defaultValue={state.campaignId}
          style={{ width: 250 }}
          onBlur={(event) => {
            const value = event.target.value.trim();
            if (value !== state.campaignId) update({ campaignId: value });
          }}
          onPressEnter={(event) => {
            const value = (event.target as HTMLInputElement).value.trim();
            if (value !== state.campaignId) update({ campaignId: value });
          }}
        />
        <Select
          aria-label="筛选发现状态"
          value={state.status || ''}
          options={FINDING_STATUS_OPTIONS}
          onChange={(status: FindingStatus | '') => update({ status })}
          style={{ minWidth: 140 }}
        />
        <Select
          aria-label="筛选异常类型"
          value={state.anomalyType || ''}
          options={FINDING_TYPE_OPTIONS}
          onChange={(anomalyType: AdAnomalyType | '') => update({ anomalyType })}
          style={{ minWidth: 160 }}
        />
        <Select
          aria-label="排序方式"
          value={state.sort}
          options={[...AD_SORT_OPTIONS]}
          onChange={(sort: '-created_at' | 'created_at') => update({ sort })}
          style={{ minWidth: 140 }}
        />
        <Button
          onClick={resetFilters}
          disabled={!hasFilters && state.page === 1 && state.sort === '-created_at'}
        >
          重置筛选
        </Button>
      </Space>

      {findings.length === 0 ? (
        <StateView
          kind="empty"
          title="暂无广告异常发现"
          description={hasFilters ? '当前筛选条件下没有广告异常发现。' : '当前店铺暂无广告异常发现。'}
          action={
            hasFilters ? (
              <Button type="primary" onClick={resetFilters}>
                清空筛选
              </Button>
            ) : undefined
          }
        />
      ) : (
        <Space direction="vertical" size="middle" style={{ width: '100%' }}>
          {findings.map((finding) => (
            <Card key={finding.id} size="small" data-testid={`ad-finding-card-${finding.id}`}>
              <Space direction="vertical" size="small" style={{ width: '100%' }}>
                <Space wrap>
                  <Tag color={severityColor(finding.severity)}>
                    {severityLabel(finding.severity)} / {finding.severity}
                  </Tag>
                  <Tag>{adAnomalyTypeLabel(finding.anomaly_type)}</Tag>
                  <Tag color={findingStatusColor(finding.status)}>
                    {findingStatusLabel(finding.status)}
                  </Tag>
                  <Typography.Text strong>活动：{finding.campaign_id}</Typography.Text>
                  {finding.stat_date ? (
                    <Typography.Text type="secondary">日期：{finding.stat_date}</Typography.Text>
                  ) : null}
                </Space>
                <pre
                  data-testid={`ad-finding-card-evidence-${finding.id}`}
                  style={{
                    margin: 0,
                    padding: 8,
                    background: '#fafafa',
                    borderRadius: 6,
                    whiteSpace: 'pre-wrap',
                    wordBreak: 'break-word',
                    maxHeight: 200,
                    overflow: 'auto',
                  }}
                >
                  {formatSanitizedJson(finding.evidence_json ?? {})}
                </pre>
              </Space>
            </Card>
          ))}
        </Space>
      )}

      {total > 0 ? (
        <div style={{ display: 'flex', justifyContent: 'center' }}>
          <Pagination
            current={state.page}
            pageSize={state.pageSize}
            total={total}
            showSizeChanger={false}
            showTotal={(count) => `共 ${count} 条异常发现`}
            onChange={(page) => update({ page }, { resetPage: false })}
          />
        </div>
      ) : null}
    </Space>
  );
}

export function OpsAdsPage() {
  usePageTitle('广告分析 - ShopOps 运营端', '查看广告活动、指标、异常发现与导入批次。');
  const user = useAuthStore((state) => state.user);
  const stores = useAuthStore((state) => state.stores);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const storeRole = selectedStoreRole(stores, selectedStoreId);
  const platformAdmin = isPlatformAdmin(user?.platform_role);
  const canWrite = canManageAds(storeRole, user?.platform_role);
  const [activeTab, setActiveTab] = useState<'campaigns' | 'anomalies'>('campaigns');

  if (platformAdmin) {
    return (
      <StateView
        kind="forbidden"
        title="平台管理员不进入广告管理"
        description="广告分析属于店铺业务页面，平台管理员不能进入店铺广告操作。"
      />
    );
  }

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="ops-ads-page">
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap' }}>
        <div>
          <Typography.Title level={2}>广告分析</Typography.Title>
          <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
            广告指标为模拟平台上报口径，不与内部订单 GMV 对账；STORE_ADMIN/OPS 可创建草稿、暂停/预算提案、恢复投放与调整目标 ROAS，CS/APPROVER 只读。
          </Typography.Paragraph>
        </div>
        <Space wrap>
          {!canWrite ? <Tag>只读</Tag> : null}
          <Link to="/ops/ads/imports">
            <Button data-testid="go-ad-imports">广告导入批次</Button>
          </Link>
        </Space>
      </div>
      <Tabs
        activeKey={activeTab}
        onChange={(key) => setActiveTab(key as 'campaigns' | 'anomalies')}
        items={[
          {
            key: 'campaigns',
            label: '活动列表',
            children: <AdsCampaignsTab canWrite={canWrite} />,
          },
          {
            key: 'anomalies',
            label: '异常发现',
            children: <AdsAnomaliesTab />,
          },
        ]}
      />
    </Space>
  );
}
