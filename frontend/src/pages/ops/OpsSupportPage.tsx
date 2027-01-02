import { useCallback, useMemo, useState } from 'react';
import { RobotOutlined } from '@ant-design/icons';
import { Button, Card, Pagination, Select, Space, Tag, Typography } from 'antd';
import { Link, useSearchParams } from 'react-router-dom';
import { errorMessage, isApiError } from '@/api/errors';
import { opsSupportApi } from '@/api/support';
import type {
  SupportIntent,
  SupportPriority,
  SupportTicketStatus,
} from '@/api/types';
import { isPlatformAdmin, selectedStoreRole } from '@/auth/access';
import { useAuthStore } from '@/auth/authStore';
import { StateView } from '@/components/states/StateView';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import { useConsumerResource } from '@/pages/consumer/useConsumerResource';
import { StoreCsSettingsCard } from './components/StoreCsSettingsCard';
import {
  SUPPORT_INTENTS,
  SUPPORT_INTENT_LABELS,
  SUPPORT_PRIORITIES,
  SUPPORT_PRIORITY_LABELS,
  SUPPORT_SORT_OPTIONS,
  SUPPORT_TICKET_STATUSES,
  SUPPORT_TICKET_STATUS_LABELS,
  buildOpsSupportParams,
  parseOpsSupportParams,
  supportIntentLabel,
  supportPriorityColor,
  supportPriorityLabel,
  supportTicketStatusColor,
  supportTicketStatusLabel,
  type OpsSupportListUrlState,
} from './supportUtils';

const STATUS_OPTIONS = [
  { value: '', label: '全部状态' },
  ...SUPPORT_TICKET_STATUSES.map((status) => ({
    value: status,
    label: SUPPORT_TICKET_STATUS_LABELS[status],
  })),
];
const PRIORITY_OPTIONS = [
  { value: '', label: '全部优先级' },
  ...SUPPORT_PRIORITIES.map((priority) => ({
    value: priority,
    label: SUPPORT_PRIORITY_LABELS[priority],
  })),
];
const INTENT_OPTIONS = [
  { value: '', label: '全部问题类型' },
  ...SUPPORT_INTENTS.map((intent) => ({
    value: intent,
    label: SUPPORT_INTENT_LABELS[intent],
  })),
];

export function OpsSupportPage() {
  usePageTitle('客服工单 - ShopOps 运营端', '查看本店客服工单并按权限进入详情处理。');
  const [searchParams, setSearchParams] = useSearchParams();
  const searchKey = searchParams.toString();
  const user = useAuthStore((state) => state.user);
  const stores = useAuthStore((state) => state.stores);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const storeRole = selectedStoreRole(stores, selectedStoreId);
  const platformAdmin = isPlatformAdmin(user?.platform_role);
  const readOnly = storeRole === 'APPROVER';
  const canManageCsSettings = storeRole === 'STORE_ADMIN' || storeRole === 'OPS';
  const [settingsOpen, setSettingsOpen] = useState(false);

  const state = useMemo(
    () => parseOpsSupportParams(new URLSearchParams(searchKey)),
    [searchKey],
  );

  const resource = useConsumerResource(
    platformAdmin
      ? ''
      : `ops-support:${selectedStoreId ?? ''}:${state.status}:${state.priority}:${state.intent}:${state.page}:${state.pageSize}:${state.sort}`,
    (signal) =>
      opsSupportApi.list(
        {
          status: state.status || undefined,
          priority: state.priority || undefined,
          intent: state.intent || undefined,
          page: state.page,
          page_size: state.pageSize,
          sort: state.sort,
        },
        { signal },
      ),
  );

  const update = useCallback(
    (patch: Partial<OpsSupportListUrlState>, options: { resetPage?: boolean } = {}) => {
      const next: OpsSupportListUrlState = { ...state, ...patch };
      if (options.resetPage !== false && patch.page === undefined) next.page = 1;
      setSearchParams(buildOpsSupportParams(next));
    },
    [setSearchParams, state],
  );

  const resetFilters = useCallback(() => setSearchParams(new URLSearchParams()), [setSearchParams]);

  if (platformAdmin) {
    return (
      <StateView
        kind="forbidden"
        title="平台管理员不进入客服工单"
        description="客服工单属于店铺业务页面，平台管理员不能进入店铺客服操作。"
      />
    );
  }

  if (resource.loading && !resource.data) {
    return <StateView kind="loading" description="正在加载客服工单…" />;
  }

  if (resource.error && !resource.data) {
    if (isApiError(resource.error) && resource.error.httpStatus === 403) {
      return (
        <StateView
          kind="forbidden"
          title="无权查看客服工单"
          description="当前账号没有访问该店铺客服工单的权限。"
        />
      );
    }
    return (
      <StateView
        kind="error"
        title="客服工单加载失败"
        description={errorMessage(resource.error)}
        error={resource.error instanceof Error ? resource.error : null}
        onRetry={resource.retry}
      />
    );
  }

  const tickets = resource.data?.items ?? [];
  const total = resource.data?.total ?? 0;
  const hasFilters = Boolean(state.status || state.priority || state.intent);

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="ops-support-page">
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap' }}>
        <div>
          <Typography.Title level={2}>客服工单</Typography.Title>
          <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
            仅展示当前选中店铺的工单；STORE_ADMIN/OPS/CS 可发消息、分配与转人工，STORE_ADMIN/OPS/CS/APPROVER 可解决/关闭，全部店铺角色可只读查看。
          </Typography.Paragraph>
        </div>
        <Space wrap>
          {readOnly ? <Tag>只读（不可发消息/分配/转人工；可解决/关闭）</Tag> : null}
          {selectedStoreId ? (
            <Button
              icon={<RobotOutlined />}
              data-testid="toggle-store-cs-settings"
              onClick={() => setSettingsOpen((v) => !v)}
            >
              {settingsOpen ? '收起 AI 客服设置' : 'AI 客服设置'}
            </Button>
          ) : null}
        </Space>
      </div>

      {settingsOpen && selectedStoreId ? (
        <StoreCsSettingsCard storeId={selectedStoreId} canManage={canManageCsSettings} />
      ) : null}

      <Space wrap data-testid="ops-support-filters">
        <Select
          aria-label="筛选工单状态"
          value={state.status || ''}
          options={STATUS_OPTIONS}
          onChange={(status: SupportTicketStatus | '') => update({ status })}
          style={{ minWidth: 150 }}
        />
        <Select
          aria-label="筛选优先级"
          value={state.priority || ''}
          options={PRIORITY_OPTIONS}
          onChange={(priority: SupportPriority | '') => update({ priority })}
          style={{ minWidth: 140 }}
        />
        <Select
          aria-label="筛选问题类型"
          value={state.intent || ''}
          options={INTENT_OPTIONS}
          onChange={(intent: SupportIntent | '') => update({ intent })}
          style={{ minWidth: 160 }}
        />
        <Select
          aria-label="排序方式"
          value={state.sort}
          options={[...SUPPORT_SORT_OPTIONS]}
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

      {tickets.length === 0 ? (
        <StateView
          kind="empty"
          title="暂无客服工单"
          description={hasFilters ? '当前筛选条件下没有本店工单。' : '当前店铺暂无客服工单。'}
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
          {tickets.map((ticket) => (
            <Card key={ticket.id} size="small" data-testid={`ops-support-card-${ticket.id}`}>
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
                      color={supportTicketStatusColor(ticket.status)}
                      data-testid={`ops-support-status-${ticket.id}`}
                    >
                      {supportTicketStatusLabel(ticket.status)}
                    </Tag>
                    <Tag>{supportIntentLabel(ticket.intent)}</Tag>
                    {ticket.priority ? (
                      <Tag color={supportPriorityColor(ticket.priority)}>
                        {supportPriorityLabel(ticket.priority)}
                      </Tag>
                    ) : null}
                    <Typography.Text strong>工单号：{ticket.id}</Typography.Text>
                  </Space>
                  <Space wrap size="middle">
                    <Typography.Text>关联订单：{ticket.order_id || '未关联'}</Typography.Text>
                    <Typography.Text type="secondary">
                      处理人：{ticket.assignee_id || '未分配'}
                    </Typography.Text>
                    {ticket.last_agent_run_id ? (
                      <Typography.Text type="secondary">
                        Agent Run：{ticket.last_agent_run_id}
                      </Typography.Text>
                    ) : null}
                    {ticket.version != null ? (
                      <Typography.Text type="secondary">版本：{ticket.version}</Typography.Text>
                    ) : null}
                  </Space>
                </Space>
                <Space wrap align="start">
                  <Link to={`/ops/support/${ticket.id}`}>
                    <Button type="primary" data-testid={`view-ops-support-ticket-${ticket.id}`}>
                      查看详情
                    </Button>
                  </Link>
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
            showTotal={(count) => `共 ${count} 张工单`}
            onChange={(page) => update({ page }, { resetPage: false })}
          />
        </div>
      ) : null}
    </Space>
  );
}
