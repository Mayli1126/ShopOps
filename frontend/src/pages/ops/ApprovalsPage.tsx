import { useCallback, useMemo } from 'react';
import { Button, Card, Pagination, Select, Space, Tag, Typography } from 'antd';
import { Link, useSearchParams } from 'react-router-dom';
import { approvalsApi } from '@/api/approvals';
import { errorMessage } from '@/api/errors';
import type { ApprovalMode, ApprovalStatus, ApprovalBizType } from '@/api/types';
import { useAuthStore } from '@/auth/authStore';
import { StateView } from '@/components/states/StateView';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import {
  APPROVAL_BIZ_TYPES,
  APPROVAL_BIZ_TYPE_LABELS,
  APPROVAL_MODES,
  APPROVAL_MODE_LABELS,
  APPROVAL_SORT_OPTIONS,
  APPROVAL_STATUSES,
  APPROVAL_STATUS_LABELS,
  approvalBizTypeLabel,
  approvalModeLabel,
  approvalRiskColor,
  approvalRiskLabel,
  approvalStatusColor,
  approvalStatusLabel,
  buildApprovalListParams,
  displayUserName,
  formatApprovalTime,
  parseApprovalListParams,
  type ApprovalListUrlState,
} from './approvalUtils';
import { useApprovalResource } from './useApprovalResource';

const STATUS_OPTIONS = [
  { value: '', label: '全部状态' },
  ...APPROVAL_STATUSES.map((status) => ({ value: status, label: APPROVAL_STATUS_LABELS[status] })),
];
const MODE_OPTIONS = [
  { value: '', label: '全部模式' },
  ...APPROVAL_MODES.map((mode) => ({ value: mode, label: APPROVAL_MODE_LABELS[mode] })),
];
const BIZ_TYPE_OPTIONS = [
  { value: '', label: '全部业务类型' },
  ...APPROVAL_BIZ_TYPES.map((bizType) => ({
    value: bizType,
    label: APPROVAL_BIZ_TYPE_LABELS[bizType],
  })),
];

export function ApprovalsPage() {
  usePageTitle('审批与确认 - ShopOps 运营端', '查看当前店铺的审批/确认单并按权限进行决策。');
  const [searchParams, setSearchParams] = useSearchParams();
  const searchKey = searchParams.toString();
  const currentUser = useAuthStore((state) => state.user);

  const state = useMemo(
    () => parseApprovalListParams(new URLSearchParams(searchKey)),
    [searchKey],
  );

  const resource = useApprovalResource(
    `approvals:${state.status}:${state.mode}:${state.bizType}:${state.page}:${state.pageSize}:${state.sort}`,
    (signal) =>
      approvalsApi.listApprovals(
        {
          status: state.status || undefined,
          mode: state.mode || undefined,
          biz_type: state.bizType || undefined,
          page: state.page,
          page_size: state.pageSize,
          sort: state.sort,
        },
        { signal },
      ),
  );

  const update = useCallback(
    (patch: Partial<ApprovalListUrlState>, options: { resetPage?: boolean } = {}) => {
      const next: ApprovalListUrlState = { ...state, ...patch };
      if (options.resetPage !== false && patch.page === undefined) next.page = 1;
      setSearchParams(buildApprovalListParams(next));
    },
    [setSearchParams, state],
  );

  const resetFilters = useCallback(() => {
    setSearchParams(new URLSearchParams());
  }, [setSearchParams]);

  if (resource.loading && !resource.data) {
    return <StateView kind="loading" description="正在加载审批列表…" />;
  }

  if (resource.error && !resource.data) {
    return (
      <StateView
        kind="error"
        title="审批列表加载失败"
        description={errorMessage(resource.error)}
        error={resource.error instanceof Error ? resource.error : null}
        onRetry={resource.retry}
      />
    );
  }

  const approvals = resource.data?.items ?? [];
  const total = resource.data?.total ?? 0;
  const hasFilters = Boolean(state.status || state.mode || state.bizType);

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="approvals-page">
      <div>
        <Typography.Title level={2}>审批与确认</Typography.Title>
        <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
          仅展示当前选中店铺中后端授权返回的审批/确认单；高风险 APPROVAL 不能自审，平台管理员不进入店铺审批。
        </Typography.Paragraph>
      </div>

      <Space wrap data-testid="approval-filters">
        <Select
          aria-label="筛选审批状态"
          value={state.status || ''}
          options={STATUS_OPTIONS}
          onChange={(status: ApprovalStatus | '') => update({ status })}
          style={{ minWidth: 150 }}
        />
        <Select
          aria-label="筛选审批模式"
          value={state.mode || ''}
          options={MODE_OPTIONS}
          onChange={(mode: ApprovalMode | '') => update({ mode })}
          style={{ minWidth: 190 }}
        />
        <Select
          aria-label="筛选业务类型"
          value={state.bizType || ''}
          options={BIZ_TYPE_OPTIONS}
          onChange={(bizType: ApprovalBizType | '') => update({ bizType })}
          style={{ minWidth: 170 }}
        />
        <Select
          aria-label="排序方式"
          value={state.sort}
          options={[...APPROVAL_SORT_OPTIONS]}
          onChange={(sort: '-created_at' | 'created_at') => update({ sort })}
          style={{ minWidth: 140 }}
        />
        <Button onClick={resetFilters} disabled={!hasFilters && state.page === 1 && state.sort === '-created_at'}>
          重置筛选
        </Button>
      </Space>

      {approvals.length === 0 ? (
        <StateView
          kind="empty"
          title="暂无审批记录"
          description={hasFilters ? '当前筛选条件下没有审批记录。' : '当前店铺暂无审批或确认单。'}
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
          {approvals.map((approval) => (
            <Card key={approval.id} size="small" data-testid={`approval-card-${approval.id}`}>
              <div style={{ display: 'flex', justifyContent: 'space-between', gap: 16, flexWrap: 'wrap' }}>
                <Space direction="vertical" size="small" style={{ flex: 1, minWidth: 260 }}>
                  <Space wrap>
                    <Tag color={approval.approval_mode === 'APPROVAL' ? 'red' : 'blue'}>
                      {approvalModeLabel(approval.approval_mode)}
                    </Tag>
                    <Tag color={approvalStatusColor(approval.status)}>
                      {approvalStatusLabel(approval.status)}
                    </Tag>
                    <Tag color={approvalRiskColor(approval.risk_level)}>
                      {approvalRiskLabel(approval.risk_level)}
                    </Tag>
                    <Typography.Text strong>{approval.action_type}</Typography.Text>
                  </Space>
                  <Typography.Text>{approval.summary || '无摘要'}</Typography.Text>
                  <Space wrap size="middle">
                    <Typography.Text type="secondary">
                      申请人：
                      {displayUserName(approval.requester_name, approval.requester_user_id, currentUser?.id)}
                    </Typography.Text>
                    <Typography.Text type="secondary">
                      业务对象：{approvalBizTypeLabel(approval.biz_type)}
                      {approval.biz_id ? ` / ${approval.biz_id}` : ''}
                    </Typography.Text>
                    <Typography.Text type="secondary">
                      过期时间：{formatApprovalTime(approval.expires_at)}
                    </Typography.Text>
                    {approval.agent_run_id ? (
                      <Typography.Text type="secondary">Agent Run：{approval.agent_run_id}</Typography.Text>
                    ) : null}
                  </Space>
                </Space>
                <Link to={`/ops/approvals/${approval.id}`}>
                  <Button type="primary" data-testid={`view-approval-${approval.id}`}>
                    查看详情
                  </Button>
                </Link>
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
            showTotal={(count) => `共 ${count} 条审批`}
            onChange={(page) => update({ page }, { resetPage: false })}
          />
        </div>
      ) : null}
    </Space>
  );
}
