import { useCallback, useMemo } from 'react';
import { Alert, Button, Card, Pagination, Select, Space, Tag, Typography } from 'antd';
import { useSearchParams } from 'react-router-dom';
import { errorMessage, isApiError } from '@/api/errors';
import { notificationsApi } from '@/api/notifications';
import type { Notification, NotificationStatus } from '@/api/types';
import { StateView } from '@/components/states/StateView';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import {
  NOTIFICATION_STATUSES,
  NOTIFICATION_STATUS_LABELS,
  SUPPORT_SORT_OPTIONS,
  buildNotificationListParams,
  notificationStatusColor,
  notificationStatusLabel,
  parseNotificationListParams,
  type NotificationListUrlState,
} from '@/pages/ops/supportUtils';
import { useConsumerResource } from './useConsumerResource';

const STATUS_OPTIONS = [
  { value: '', label: '全部状态' },
  ...NOTIFICATION_STATUSES.map((status) => ({
    value: status,
    label: NOTIFICATION_STATUS_LABELS[status],
  })),
];

function MarkReadButton({
  notificationId,
  onRead,
}: {
  notificationId: string;
  onRead: () => void | Promise<void>;
}) {
  const action = useIdempotentAction(`notifications:read:${notificationId}`, (key) =>
    notificationsApi.markRead(notificationId, key),
  );

  const run = async () => {
    if (action.pending) return;
    const result = await action.run();
    if (result) await onRead();
  };

  return (
    <Space direction="vertical" size="small" align="start">
      <Button
        size="small"
        loading={action.pending}
        disabled={action.pending}
        data-testid={`mark-read-${notificationId}`}
        onClick={() => void run()}
      >
        标记已读
      </Button>
      {action.error ? (
        <Alert
          type="error"
          showIcon
          message={errorMessage(action.error)}
          data-testid={`mark-read-error-${notificationId}`}
        />
      ) : null}
    </Space>
  );
}

export function NotificationsPage() {
  usePageTitle('消息通知 - ShopOps 商城', '查看本人通知并标记已读。');
  const [searchParams, setSearchParams] = useSearchParams();
  const searchKey = searchParams.toString();

  const state = useMemo(
    () => parseNotificationListParams(new URLSearchParams(searchKey)),
    [searchKey],
  );

  const resource = useConsumerResource(
    `notifications:${state.status}:${state.page}:${state.pageSize}:${state.sort}`,
    (signal) =>
      notificationsApi.list(
        {
          status: state.status || undefined,
          page: state.page,
          page_size: state.pageSize,
          sort: state.sort,
        },
        { signal },
      ),
  );

  const update = useCallback(
    (patch: Partial<NotificationListUrlState>, options: { resetPage?: boolean } = {}) => {
      const next: NotificationListUrlState = { ...state, ...patch };
      if (options.resetPage !== false && patch.page === undefined) next.page = 1;
      setSearchParams(buildNotificationListParams(next));
    },
    [setSearchParams, state],
  );

  if (resource.loading && !resource.data) {
    return <StateView kind="loading" description="正在加载通知…" />;
  }

  if (resource.error && !resource.data) {
    if (isApiError(resource.error) && resource.error.httpStatus === 403) {
      return (
        <StateView
          kind="forbidden"
          title="无权查看通知"
          description="只能查看当前登录用户本人的通知。"
        />
      );
    }
    return (
      <StateView
        kind="error"
        title="通知列表加载失败"
        description={errorMessage(resource.error)}
        error={resource.error instanceof Error ? resource.error : null}
        onRetry={resource.retry}
      />
    );
  }

  const notifications = resource.data?.items ?? [];
  const total = resource.data?.total ?? 0;
  const hasFilters = Boolean(state.status);

  return (
    <Space
      direction="vertical"
      size="middle"
      style={{ width: '100%' }}
      data-testid="notifications-page"
    >
      <div>
        <Typography.Title level={2}>消息通知</Typography.Title>
        <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
          仅展示当前登录用户本人的通知；通知不替代订单/退款等业务状态。
        </Typography.Paragraph>
      </div>

      <Space wrap data-testid="notification-filters">
        <Select
          aria-label="筛选通知状态"
          value={state.status || ''}
          options={STATUS_OPTIONS}
          onChange={(status: NotificationStatus | '') => update({ status })}
          style={{ minWidth: 150 }}
        />
        <Select
          aria-label="排序方式"
          value={state.sort}
          options={[...SUPPORT_SORT_OPTIONS]}
          onChange={(sort: '-created_at' | 'created_at') => update({ sort })}
          style={{ minWidth: 140 }}
        />
        <Button
          onClick={() => setSearchParams(new URLSearchParams())}
          disabled={!hasFilters && state.page === 1 && state.sort === '-created_at'}
        >
          重置筛选
        </Button>
      </Space>

      {notifications.length === 0 ? (
        <StateView
          kind="empty"
          title="暂无通知"
          description={hasFilters ? '当前筛选条件下没有通知。' : '暂时没有消息通知。'}
        />
      ) : (
        <Space direction="vertical" size="middle" style={{ width: '100%' }}>
          {notifications.map((notification) => (
            <NotificationCard
              key={notification.id}
              notification={notification}
              onRead={() => resource.retry()}
            />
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
            showTotal={(count) => `共 ${count} 条通知`}
            onChange={(page) => update({ page }, { resetPage: false })}
          />
        </div>
      ) : null}
    </Space>
  );
}

function NotificationCard({
  notification,
  onRead,
}: {
  notification: Notification;
  onRead: () => void | Promise<void>;
}) {
  const canMarkRead = notification.status !== 'READ';
  return (
    <Card size="small" data-testid={`notification-card-${notification.id}`}>
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 16, flexWrap: 'wrap' }}>
        <Space direction="vertical" size="small" style={{ flex: 1, minWidth: 240 }}>
          <Space wrap>
            <Tag color={notificationStatusColor(notification.status)}>
              {notificationStatusLabel(notification.status)}
            </Tag>
            <Tag>{notification.notification_type}</Tag>
            <Typography.Text strong>{notification.title}</Typography.Text>
          </Space>
          <Typography.Paragraph style={{ marginBottom: 0, whiteSpace: 'pre-wrap' }}>
            {notification.content}
          </Typography.Paragraph>
          <Space wrap size="middle">
            {notification.created_at ? (
              <Typography.Text type="secondary">
                创建时间：{notification.created_at}
              </Typography.Text>
            ) : null}
            {notification.read_at ? (
              <Typography.Text type="secondary">
                已读时间：{notification.read_at}
              </Typography.Text>
            ) : null}
          </Space>
        </Space>
        {canMarkRead ? (
          <MarkReadButton notificationId={notification.id} onRead={onRead} />
        ) : null}
      </div>
    </Card>
  );
}
