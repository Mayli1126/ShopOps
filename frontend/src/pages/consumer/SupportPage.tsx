import { useCallback, useMemo, useState } from 'react';
import { Alert, Button, Card, Pagination, Select, Space, Tag, Typography } from 'antd';
import { Link, useSearchParams } from 'react-router-dom';
import { errorMessage, isApiError } from '@/api/errors';
import { consumerSupportApi } from '@/api/support';
import { StateView } from '@/components/states/StateView';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import { useConsumerResource } from '@/pages/consumer/useConsumerResource';
import {
  SUPPORT_SORT_OPTIONS,
  buildConsumerSupportParams,
  parseConsumerSupportParams,
  supportIntentLabel,
  supportPriorityColor,
  supportPriorityLabel,
  supportTicketStatusColor,
  supportTicketStatusLabel,
  type ConsumerSupportListUrlState,
} from '@/pages/ops/supportUtils';
import { SupportCreateModal } from './components/SupportCreateModal';

export function SupportPage() {
  usePageTitle('客服支持 - ShopOps 商城', '查看我的客服工单并创建新的咨询工单。');
  const [searchParams, setSearchParams] = useSearchParams();
  const searchKey = searchParams.toString();
  const [createOpen, setCreateOpen] = useState(false);
  const [notice, setNotice] = useState<{ text: string; ticketId?: string } | null>(null);

  const state = useMemo(
    () => parseConsumerSupportParams(new URLSearchParams(searchKey)),
    [searchKey],
  );

  const resource = useConsumerResource(
    `support-tickets:${state.page}:${state.pageSize}:${state.sort}`,
    (signal) =>
      consumerSupportApi.list(
        { page: state.page, page_size: state.pageSize, sort: state.sort },
        { signal },
      ),
  );

  const update = useCallback(
    (patch: Partial<ConsumerSupportListUrlState>) => {
      setSearchParams(buildConsumerSupportParams({ ...state, ...patch }));
    },
    [setSearchParams, state],
  );

  if (resource.loading && !resource.data) {
    return <StateView kind="loading" description="正在加载我的工单…" />;
  }

  if (resource.error && !resource.data) {
    if (isApiError(resource.error) && resource.error.httpStatus === 403) {
      return (
        <StateView
          kind="forbidden"
          title="无权查看客服工单"
          description="只能查看当前登录用户本人的客服工单。"
        />
      );
    }
    return (
      <StateView
        kind="error"
        title="工单列表加载失败"
        description={errorMessage(resource.error)}
        error={resource.error instanceof Error ? resource.error : null}
        onRetry={resource.retry}
      />
    );
  }

  const tickets = resource.data?.items ?? [];
  const total = resource.data?.total ?? 0;

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="support-page">
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap' }}>
        <div>
          <Typography.Title level={2}>客服支持</Typography.Title>
          <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
            仅展示当前登录用户本人的客服工单；可关联本人订单并创建新工单。
          </Typography.Paragraph>
        </div>
        <Button type="primary" data-testid="create-support-ticket" onClick={() => setCreateOpen(true)}>
          创建工单
        </Button>
      </div>

      {notice ? (
        <Alert
          type="success"
          showIcon
          message={notice.text}
          description={
            notice.ticketId ? (
              <Link to={`/support/${notice.ticketId}`} data-testid="support-created-link">
                查看工单详情
              </Link>
            ) : undefined
          }
          data-testid="support-notice"
        />
      ) : null}

      <Space wrap>
        <Select
          aria-label="排序方式"
          value={state.sort}
          options={[...SUPPORT_SORT_OPTIONS]}
          onChange={(sort: '-created_at' | 'created_at') => update({ sort })}
          style={{ minWidth: 140 }}
        />
        <Button
          onClick={() => setSearchParams(new URLSearchParams())}
          disabled={state.page === 1 && state.sort === '-created_at'}
        >
          重置筛选
        </Button>
      </Space>

      {tickets.length === 0 ? (
        <StateView
          kind="empty"
          title="暂无客服工单"
          description="还没有提交过客服工单，可点击“创建工单”发起咨询。"
          action={
            <Button type="primary" onClick={() => setCreateOpen(true)}>
              创建工单
            </Button>
          }
        />
      ) : (
        <Space direction="vertical" size="middle" style={{ width: '100%' }}>
          {tickets.map((ticket) => (
            <Card key={ticket.id} size="small" data-testid={`support-ticket-card-${ticket.id}`}>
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
                      data-testid={`support-ticket-status-${ticket.id}`}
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
                    <Typography.Text type="secondary">
                      关联订单：{ticket.order_id || '未关联'}
                    </Typography.Text>
                    {ticket.version != null ? (
                      <Typography.Text type="secondary">版本：{ticket.version}</Typography.Text>
                    ) : null}
                  </Space>
                </Space>
                <Space wrap align="start">
                  <Link to={`/support/${ticket.id}`}>
                    <Button type="primary" data-testid={`view-support-ticket-${ticket.id}`}>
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
            onChange={(page) => update({ page })}
          />
        </div>
      ) : null}

      {createOpen ? (
        <SupportCreateModal
          onClose={() => setCreateOpen(false)}
          onSuccess={(ticket) => {
            setCreateOpen(false);
            setNotice({ text: '工单已创建，已刷新列表。', ticketId: ticket.id });
            resource.retry();
          }}
        />
      ) : null}
    </Space>
  );
}
