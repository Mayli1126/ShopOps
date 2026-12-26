import { useRef, useState } from 'react';
import { Alert, Button, Card, Drawer, Input, Space, Table, Tag, Typography } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { Link } from 'react-router-dom';
import { adsApi, type CampaignTargetConfig } from '@/api/ads';
import { errorMessage, isApiError } from '@/api/errors';
import type {
  ActionProposalResponse,
  AdAnomalyFinding,
  AdCampaign,
  AdMetricItem,
  AdMetrics,
} from '@/api/types';
import { StateView } from '@/components/states/StateView';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { useConsumerResource } from '@/pages/consumer/useConsumerResource';
import { formatDateTime, formatPriceCents } from '@/pages/consumer/consumerUtils';
import { formatSanitizedJson } from '../approvalUtils';
import { severityColor, severityLabel } from '../opsProductUtils';
import {
  adAnomalyTypeLabel,
  adCampaignStatusColor,
  adCampaignStatusLabel,
  canAdjustCampaignBudget,
  canPauseCampaign,
  canResumeCampaign,
  collectZeroDenominatorMarkers,
  findingStatusColor,
  findingStatusLabel,
} from '../adsUtils';
import { AdCampaignActionModal, type AdCampaignActionKind } from './AdCampaignActionModal';
import { AdTargetRoasModal } from './AdTargetRoasModal';

export interface AdCampaignDetailDrawerProps {
  campaignId: string;
  canWrite: boolean;
  onClose: () => void;
}

function displayMetric(value: unknown, money = false): string {
  if (value === null) return 'null';
  if (value === undefined) return '—';
  if (money && typeof value === 'number') return formatPriceCents(value);
  if (typeof value === 'object') return JSON.stringify(value);
  return String(value);
}

function ratioMetric(summary: Record<string, unknown>, key: string, marker: string | null): string {
  const value = summary[key];
  if (value === null) return marker ? `null（${marker}）` : 'null';
  if (value === undefined) return '—';
  return String(value);
}

function targetValue(value: unknown): string {
  if (value === null) return '未配置';
  if (value === undefined) return '—';
  if (typeof value === 'object') return JSON.stringify(value);
  return String(value);
}

export function AdCampaignDetailDrawer({
  campaignId,
  canWrite,
  onClose,
}: AdCampaignDetailDrawerProps) {
  const [actionKind, setActionKind] = useState<AdCampaignActionKind | null>(null);
  const [targetOpen, setTargetOpen] = useState(false);
  const [notice, setNotice] = useState<{ text: string; approvalId?: string } | null>(null);
  const [actionError, setActionError] = useState<unknown>(null);
  const [perfDraft, setPerfDraft] = useState({ from: '', to: '', productId: '', metrics: '' });
  const [perfApplied, setPerfApplied] = useState({ from: '', to: '', productId: '', metrics: '' });
  const caughtResumeRef = useRef<unknown>(null);

  const campaignResource = useConsumerResource<AdCampaign>(
    `ad-campaign:${campaignId}`,
    (signal) => adsApi.getCampaign(campaignId, { signal }),
  );
  const targetResource = useConsumerResource<CampaignTargetConfig>(
    `ad-target:${campaignId}`,
    (signal) => adsApi.getCampaignTarget(campaignId, { signal }),
  );
  const findingsResource = useConsumerResource<AdAnomalyFinding[]>(
    `ad-campaign-findings:${campaignId}`,
    async (signal) => {
      const page = await adsApi.listFindings(
        { campaign_id: campaignId, page: 1, page_size: 20 },
        { signal },
      );
      return page.items ?? [];
    },
  );
  const performanceResource = useConsumerResource<AdMetrics>(
    `ad-performance:${campaignId}:${perfApplied.from}:${perfApplied.to}:${perfApplied.productId}:${perfApplied.metrics}`,
    (signal) =>
      adsApi.getPerformance(
        {
          campaign_id: campaignId,
          from: perfApplied.from || undefined,
          to: perfApplied.to || undefined,
          product_id: perfApplied.productId || undefined,
          metrics: perfApplied.metrics || undefined,
        },
        { signal },
      ),
  );

  const resumeAction = useIdempotentAction(`ops:ad:resume:${campaignId}`, async (key) => {
    try {
      return await adsApi.resumeCampaign(campaignId, key);
    } catch (caught) {
      caughtResumeRef.current = caught;
      throw caught;
    }
  });

  const refreshAll = () => {
    campaignResource.retry();
    targetResource.retry();
    findingsResource.retry();
    performanceResource.retry();
  };

  const runResume = async () => {
    if (resumeAction.pending) return;
    caughtResumeRef.current = null;
    const result = await resumeAction.run();
    if (result) {
      setActionError(null);
      setNotice({ text: '已人工恢复投放（PAUSED→ACTIVE），已刷新活动详情。' });
      refreshAll();
    } else if (caughtResumeRef.current) {
      setActionError(caughtResumeRef.current);
    }
  };

  const campaign = campaignResource.data;

  const handleActionSuccess = (kind: AdCampaignActionKind, result: ActionProposalResponse) => {
    const label = kind === 'pause' ? '暂停投放' : '预算调整';
    setActionKind(null);
    setActionError(null);
    setNotice({
      text: `已提交${label}审批提案，已刷新活动详情；最终状态以审批中心为准。`,
      approvalId: result.approval_id,
    });
    refreshAll();
    void kind;
  };

  const metricColumns: ColumnsType<AdMetricItem> = [
    { title: '日期', dataIndex: 'stat_date', key: 'stat_date' },
    { title: '活动 ID', dataIndex: 'campaign_id', key: 'campaign_id' },
    { title: '曝光', dataIndex: 'impressions', key: 'impressions' },
    { title: '点击', dataIndex: 'clicks', key: 'clicks' },
    {
      title: '花费',
      key: 'spend',
      render: (_: unknown, item) => formatPriceCents(item.spend_cents),
    },
    { title: '转化', dataIndex: 'conversions', key: 'conversions' },
    {
      title: '收入',
      key: 'revenue',
      render: (_: unknown, item) => formatPriceCents(item.revenue_cents),
    },
  ];

  const summary = performanceResource.data?.summary ?? {};
  const markers = collectZeroDenominatorMarkers(summary);
  const cpcValue = summary.cpc !== undefined ? summary.cpc : summary.cpc_cents;

  return (
    <Drawer
      open
      title="广告活动详情与指标"
      width={780}
      onClose={onClose}
      destroyOnHidden
    >
      <Space
        direction="vertical"
        size="middle"
        style={{ width: '100%' }}
        data-testid="ad-campaign-detail-drawer"
      >
        {campaignResource.loading && !campaign ? (
          <StateView kind="loading" description="正在加载广告活动详情…" />
        ) : campaignResource.error && !campaign ? (
          isApiError(campaignResource.error) && campaignResource.error.httpStatus === 404 ? (
            <StateView
              kind="not-found"
              title="广告活动不存在"
              description="广告活动不存在或对当前账号不可见。"
            />
          ) : isApiError(campaignResource.error) && campaignResource.error.httpStatus === 403 ? (
            <StateView
              kind="forbidden"
              title="无权查看该广告活动"
              description="当前账号没有查看该店铺广告活动的权限。"
            />
          ) : (
            <StateView
              kind="error"
              title="广告活动详情加载失败"
              description={errorMessage(campaignResource.error)}
              error={campaignResource.error instanceof Error ? campaignResource.error : null}
              onRetry={campaignResource.retry}
            />
          )
        ) : campaign ? (
          <>
            {notice ? (
              <Alert
                type="success"
                showIcon
                message={notice.text}
                description={
                  notice.approvalId ? (
                    <Link
                      to={`/ops/approvals/${notice.approvalId}`}
                      data-testid="ad-proposal-approval-link"
                    >
                      前往审批中心查看（{notice.approvalId}）
                    </Link>
                  ) : undefined
                }
                data-testid="ad-campaign-notice"
              />
            ) : null}
            {actionError ? (
              <Alert
                type="error"
                showIcon
                message="广告活动操作失败"
                description={errorMessage(actionError)}
                data-testid="ad-campaign-action-error"
              />
            ) : null}

            <Card title="活动信息" size="small">
              <Space direction="vertical" size="small" style={{ width: '100%' }}>
                <Space wrap>
                  <Typography.Text strong>{campaign.name}</Typography.Text>
                  <Tag
                    color={adCampaignStatusColor(campaign.status)}
                    data-testid="ad-campaign-status"
                  >
                    {adCampaignStatusLabel(campaign.status)}
                  </Tag>
                  {!canWrite ? <Tag>只读</Tag> : null}
                </Space>
                <Space wrap size="middle">
                  <Typography.Text>活动 ID：{campaign.id}</Typography.Text>
                  {campaign.product_id ? (
                    <Typography.Text>商品 ID：{campaign.product_id}</Typography.Text>
                  ) : null}
                  <Typography.Text>
                    预算：{formatPriceCents(campaign.budget_cents)}
                  </Typography.Text>
                  <Typography.Text>
                    目标 ROAS：{targetValue(campaign.target_roas)}
                  </Typography.Text>
                  {campaign.version != null ? (
                    <Typography.Text>版本：{campaign.version}</Typography.Text>
                  ) : null}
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
                      data-testid="ad-campaign-approval-link"
                    >
                      查看关联审批
                    </Link>
                  ) : null}
                </Space>
                {canWrite ? (
                  <Space wrap>
                    {canPauseCampaign(campaign.status) ? (
                      <Button
                        danger
                        data-testid="ad-propose-pause"
                        onClick={() => setActionKind('pause')}
                      >
                        暂停投放提案
                      </Button>
                    ) : null}
                    {canAdjustCampaignBudget(campaign.status) ? (
                      <Button
                        data-testid="ad-propose-budget"
                        onClick={() => setActionKind('budget')}
                      >
                        预算调整提案
                      </Button>
                    ) : null}
                    {canResumeCampaign(campaign.status) ? (
                      <Button
                        type="primary"
                        data-testid="ad-resume-button"
                        loading={resumeAction.pending}
                        disabled={resumeAction.pending}
                        onClick={() => void runResume()}
                      >
                        恢复投放
                      </Button>
                    ) : null}
                    <Button data-testid="ad-edit-target" onClick={() => setTargetOpen(true)}>
                      编辑目标 ROAS
                    </Button>
                  </Space>
                ) : null}
              </Space>
            </Card>

            <Card title="目标 ROAS 配置" size="small" data-testid="ad-target-card">
              {targetResource.loading && !targetResource.data ? (
                <Typography.Text type="secondary">正在加载目标 ROAS 配置…</Typography.Text>
              ) : targetResource.error && !targetResource.data ? (
                <Alert
                  type="error"
                  showIcon
                  message="目标 ROAS 配置加载失败"
                  description={errorMessage(targetResource.error)}
                  action={
                    <Button size="small" onClick={targetResource.retry}>
                      重试
                    </Button>
                  }
                  data-testid="ad-target-load-error"
                />
              ) : targetResource.data ? (
                <Space wrap size="middle">
                  <Typography.Text>
                    活动目标 ROAS：{targetValue(targetResource.data.target_roas)}
                  </Typography.Text>
                  <Typography.Text>
                    生效阈值：{targetValue(targetResource.data.effective_target_roas)}
                  </Typography.Text>
                  <Typography.Text type="secondary">
                    来源：{targetValue(targetResource.data.source)}
                  </Typography.Text>
                  <Typography.Text type="secondary">
                    版本：{targetValue(targetResource.data.version)}
                  </Typography.Text>
                  <Typography.Text type="secondary">
                    更新时间：{formatDateTime(targetResource.data.updated_at)}
                  </Typography.Text>
                </Space>
              ) : (
                <Typography.Text type="secondary">暂无目标 ROAS 配置。</Typography.Text>
              )}
            </Card>

            <Card title="广告指标" size="small" data-testid="ad-performance-card">
              <Space direction="vertical" size="small" style={{ width: '100%' }}>
                <Alert
                  type="info"
                  showIcon
                  message="数据为模拟平台上报口径，不与内部订单 GMV 自动对账；CTR/CPC/CVR/ROAS 分母为 0 时返回 null 并标记，不伪造归因。"
                />
                <Space wrap data-testid="ad-performance-filters">
                  <Input
                    aria-label="指标开始时间"
                    data-testid="ad-perf-from"
                    placeholder="from（ISO，可选）"
                    value={perfDraft.from}
                    onChange={(event) =>
                      setPerfDraft((current) => ({ ...current, from: event.target.value }))
                    }
                    style={{ width: 190 }}
                  />
                  <Input
                    aria-label="指标结束时间"
                    data-testid="ad-perf-to"
                    placeholder="to（ISO，可选）"
                    value={perfDraft.to}
                    onChange={(event) =>
                      setPerfDraft((current) => ({ ...current, to: event.target.value }))
                    }
                    style={{ width: 190 }}
                  />
                  <Input
                    aria-label="指标商品 ID"
                    data-testid="ad-perf-product"
                    placeholder="product_id（可选）"
                    value={perfDraft.productId}
                    onChange={(event) =>
                      setPerfDraft((current) => ({ ...current, productId: event.target.value }))
                    }
                    style={{ width: 180 }}
                  />
                  <Input
                    aria-label="指标列表"
                    data-testid="ad-perf-metrics"
                    placeholder="metrics（可选，逗号分隔）"
                    value={perfDraft.metrics}
                    onChange={(event) =>
                      setPerfDraft((current) => ({ ...current, metrics: event.target.value }))
                    }
                    style={{ width: 200 }}
                  />
                  <Button
                    data-testid="ad-perf-query"
                    onClick={() =>
                      setPerfApplied({
                        from: perfDraft.from.trim(),
                        to: perfDraft.to.trim(),
                        productId: perfDraft.productId.trim(),
                        metrics: perfDraft.metrics.trim(),
                      })
                    }
                  >
                    查询指标
                  </Button>
                </Space>
                {performanceResource.loading && !performanceResource.data ? (
                  <Typography.Text type="secondary">正在加载广告指标…</Typography.Text>
                ) : performanceResource.error && !performanceResource.data ? (
                  <Alert
                    type="error"
                    showIcon
                    message="广告指标加载失败"
                    description={errorMessage(performanceResource.error)}
                    action={
                      <Button size="small" onClick={performanceResource.retry}>
                        重试
                      </Button>
                    }
                    data-testid="ad-performance-error"
                  />
                ) : performanceResource.data ? (
                  <Space direction="vertical" size="small" style={{ width: '100%' }}>
                    <Space wrap data-testid="ad-zero-markers">
                      <Typography.Text>分母为 0 标记：</Typography.Text>
                      {markers.length === 0 ? (
                        <Typography.Text type="secondary">无</Typography.Text>
                      ) : (
                        markers.map((marker) => (
                          <Tag key={marker} color="orange">
                            {marker}
                          </Tag>
                        ))
                      )}
                    </Space>
                    <Space wrap size="middle" data-testid="ad-performance-summary">
                      <Typography.Text>曝光：{displayMetric(summary.impressions)}</Typography.Text>
                      <Typography.Text>点击：{displayMetric(summary.clicks)}</Typography.Text>
                      <Typography.Text>
                        花费：{displayMetric(summary.spend_cents, true)}
                      </Typography.Text>
                      <Typography.Text>
                        转化：{displayMetric(summary.conversions)}
                      </Typography.Text>
                      <Typography.Text>
                        收入：{displayMetric(summary.revenue_cents, true)}
                      </Typography.Text>
                      <Typography.Text data-testid="ad-metric-ctr">
                        CTR：{ratioMetric(summary, 'ctr', summary.impressions === 0 ? 'NO_IMPRESSIONS' : null)}
                      </Typography.Text>
                      <Typography.Text data-testid="ad-metric-cpc">
                        CPC：
                        {ratioMetric(
                          { cpc: cpcValue },
                          'cpc',
                          summary.clicks === 0 ? 'NO_CLICKS' : null,
                        )}
                      </Typography.Text>
                      <Typography.Text data-testid="ad-metric-cvr">
                        CVR：{ratioMetric(summary, 'cvr', summary.clicks === 0 ? 'NO_CLICKS' : null)}
                      </Typography.Text>
                      <Typography.Text data-testid="ad-metric-roas">
                        ROAS：{ratioMetric(summary, 'roas', summary.spend_cents === 0 ? 'NO_SPEND' : null)}
                      </Typography.Text>
                    </Space>
                    <div data-testid="ad-performance-items">
                      <Table<AdMetricItem>
                        rowKey={(item) => `${item.campaign_id}-${item.stat_date}`}
                        size="small"
                        columns={metricColumns}
                        dataSource={performanceResource.data.items ?? []}
                        pagination={false}
                        locale={{ emptyText: '所选范围内暂无广告指标明细' }}
                        scroll={{ x: 620 }}
                      />
                    </div>
                  </Space>
                ) : null}
              </Space>
            </Card>

            <Card title="活动异常发现" size="small" data-testid="ad-campaign-findings">
              {findingsResource.loading && !findingsResource.data ? (
                <Typography.Text type="secondary">正在加载广告异常发现…</Typography.Text>
              ) : findingsResource.error && !findingsResource.data ? (
                <Alert
                  type="error"
                  showIcon
                  message="广告异常发现加载失败"
                  description={errorMessage(findingsResource.error)}
                  action={
                    <Button size="small" onClick={findingsResource.retry}>
                      重试
                    </Button>
                  }
                  data-testid="ad-findings-error"
                />
              ) : (findingsResource.data ?? []).length === 0 ? (
                <Typography.Text type="secondary">暂无广告异常发现。</Typography.Text>
              ) : (
                <Space direction="vertical" size="small" style={{ width: '100%' }}>
                  {(findingsResource.data ?? []).map((finding) => (
                    <div
                      key={finding.id}
                      data-testid={`ad-finding-${finding.id}`}
                      style={{ padding: 8, border: '1px solid #f0f0f0', borderRadius: 6 }}
                    >
                      <Space direction="vertical" size={4} style={{ width: '100%' }}>
                        <Space wrap>
                          <Tag color={severityColor(finding.severity)}>
                            {severityLabel(finding.severity)} / {finding.severity}
                          </Tag>
                          <Tag>{adAnomalyTypeLabel(finding.anomaly_type)}</Tag>
                          <Tag color={findingStatusColor(finding.status)}>
                            {findingStatusLabel(finding.status)}
                          </Tag>
                          {finding.stat_date ? (
                            <Typography.Text type="secondary">
                              日期：{finding.stat_date}
                            </Typography.Text>
                          ) : null}
                        </Space>
                        <pre
                          data-testid={`ad-finding-evidence-${finding.id}`}
                          style={{
                            margin: 0,
                            padding: 8,
                            background: '#fafafa',
                            borderRadius: 6,
                            whiteSpace: 'pre-wrap',
                            wordBreak: 'break-word',
                            maxHeight: 160,
                            overflow: 'auto',
                          }}
                        >
                          {formatSanitizedJson(finding.evidence_json ?? {})}
                        </pre>
                      </Space>
                    </div>
                  ))}
                </Space>
              )}
            </Card>
          </>
        ) : null}

        {actionKind && campaign ? (
          <AdCampaignActionModal
            kind={actionKind}
            campaign={campaign}
            onClose={() => setActionKind(null)}
            onSuccess={(result) => handleActionSuccess(actionKind, result)}
          />
        ) : null}
        {targetOpen && campaign ? (
          <AdTargetRoasModal
            campaign={campaign}
            target={targetResource.data}
            onClose={() => setTargetOpen(false)}
            onSuccess={() => {
              setTargetOpen(false);
              setActionError(null);
              setNotice({
                text: '目标 ROAS 已保存并写审计；已生成异常 finding 保留当时证据。',
              });
              targetResource.retry();
              campaignResource.retry();
              findingsResource.retry();
            }}
          />
        ) : null}
      </Space>
    </Drawer>
  );
}
