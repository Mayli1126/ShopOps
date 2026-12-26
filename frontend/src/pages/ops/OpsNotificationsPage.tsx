import { useCallback, useMemo } from 'react';
import { Alert, Button, Card, Pagination, Select, Space, Tag, Typography } from 'antd';
import { useSearchParams } from 'react-router-dom';
import { errorMessage, isApiError } from '@/api/errors';
import { opsNotificationsApi } from '@/api/notifications';
import type { Notification, NotificationStatus } from '@/api/types';
import { isPlatformAdmin } from '@/auth/access';
import { useAuthStore } from '@/auth/authStore';
import { StateView } from '@/components/states/StateView';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import { useConsumerResource } from '@/pages/consumer/useConsumerResource';
import {
  NOTIFICATION_STATUSES,
  NOTIFICATION_STATUS_LABELS,
  SUPPORT_SORT_OPTIONS,
  buildNotificationListParams,
  notificationStatusColor,
  notificationStatusLabel,
  parseNotificationListParams,
  type NotificationListUrlState,
} from './supportUtils';

const STATUS_OPTIONS = [
  { value: '', label: '全部状态' },
  ...NOTIFICATION_STATUSES.map((status) => ({
    value: status,
    label: NOTIFICATION_STATUS_LABELS[status],
  })),
];

function OpsMarkReadButton({
  notificationId,
  onRead,
}: {
  notificationId: string;
  onRead: () => void | Promise<void>;
}) {
  const action = useIdempotentAction(`ops:notifications:read:${notificationId}`, (key) =>
    opsNotificationsApi.markRead(notificationId, key),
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
        data-testid={`ops-mark-read-${notificationId}`}
        onClick={() => void run()}
      >
        标记已读
      </Button>
      {action.error ? (
        <Alert
          type="error"
          showIcon
          message={errorMessage(action.error)}
          data-testid={`ops-mark-read-error-${notificationId}`}
        />
      ) : null}
    </Space>
  );
}

export function OpsNotificationsPage() {
  usePageTitle('内部通知 - ShopOps 运营端', '查看本店内部通知并标记已读。');
  const [searchParams, setSearchParams] = useSearchParams();
  const searchKey = searchParams.toString();
  const user = useAuthStore((state) => state.user);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const platformAdmin = isPlatformAdmin(user?.platform_role);

  const state = useMemo(
    () => parseNotificationListParams(new URLSearchParams(searchKey)),
    [searchKey],
  );

  const resource = useConsumerResource(
    platformAdmin
      ? ''
      : `ops-notifications:${selectedStoreId ?? ''}:${state.status}:${state.page}:${state.pageSize}:${state.sort}`,
    (signal) =>
      opsNotificationsApi.list(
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

  if (platformAdmin) {
    return (
      <StateView
        kind="forbidden"
        title="平台管理员不进入内部通知"
        description="内部通知属于店铺业务页面，平台管理员不能查看店铺内部通知。"
      />
    );
  }

  if (resource.loading && !resource.data) {
    return <StateView kind="loading" description="正在加载内部通知…" />;
  }

  if (resource.error && !resource.data) {
    if (isApiError(resource.error) && resource.error.httpStatus === 403) {
      return (
        <StateView
          kind="forbidden"
          title="无权查看内部通知"
          description="当前账号没有访问该店铺内部通知的权限。"
        />
      );
    }
    return (
      <StateView
        kind="error"
        title="内部通知加载失败"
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
      data-testid="ops-notifications-page"
    >
      <div>
        <Typography.Title level={2}>内部通知</Typography.Title>
        <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
          展示当前选中店铺的内部通知（audience=STORE_OPS）；通知不替代业务状态，所有店铺角色可标记已读。
        </Typography.Paragraph>
      </div>

      <Space wrap data-testid="ops-notification-filters">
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
          title="暂无内部通知"
          description={hasFilters ? '当前筛选条件下没有内部通知。' : '当前店铺暂无内部通知。'}
        />
      ) : (
        <Space direction="vertical" size="middle" style={{ width: '100%' }}>
          {notifications.map((notification) => (
            <OpsNotificationCard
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

function OpsNotificationCard({
  notification,
  onRead,
}: {
  notification: Notification;
  onRead: () => void | Promise<void>;
}) {
  const canMarkRead = notification.status !== 'READ';
  return (
    <Card size="small" data-testid={`ops-notification-card-${notification.id}`}>
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 16, flexWrap: 'wrap' }}>
        <Space direction="vertical" size="small" style={{ flex: 1, minWidth: 240 }}>
          <Space wrap>
            <Tag
              color={notificationStatusColor(notification.status)}
              data-testid={`ops-notification-status-${notification.id}`}
            >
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
          <OpsMarkReadButton notificationId={notification.id} onRead={onRead} />
        ) : null}
      </div>
    </Card>
  );
}
