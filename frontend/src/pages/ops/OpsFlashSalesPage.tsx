import { useCallback, useMemo, useState } from 'react';
import { Alert, Button, Card, Pagination, Select, Space, Tag, Typography } from 'antd';
import { Link, useSearchParams } from 'react-router-dom';
import { errorMessage, isApiError } from '@/api/errors';
import { opsMarketingApi } from '@/api/marketing';
import type { FlashSaleStatus } from '@/api/types';
import { isPlatformAdmin, selectedStoreRole } from '@/auth/access';
import { useAuthStore } from '@/auth/authStore';
import { StateView } from '@/components/states/StateView';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import { formatDateTime, formatPriceCents } from '@/pages/consumer/consumerUtils';
import { useConsumerResource } from '@/pages/consumer/useConsumerResource';
import { FlashSaleFormModal } from './components/FlashSaleFormModal';
import {
  FLASH_SALE_STATUSES,
  FLASH_SALE_STATUS_LABELS,
  MARKETING_SORT_OPTIONS,
  buildOpsFlashSalesParams,
  canManageMarketing,
  flashSaleStatusColor,
  flashSaleStatusLabel,
  parseOpsFlashSalesParams,
  type OpsFlashSalesUrlState,
} from './marketingUtils';

const STATUS_OPTIONS = [
  { value: '', label: '全部状态' },
  ...FLASH_SALE_STATUSES.map((status) => ({
    value: status,
    label: FLASH_SALE_STATUS_LABELS[status],
  })),
];

export function OpsFlashSalesPage() {
  usePageTitle('秒杀管理 - ShopOps 运营端', '管理本店秒杀活动草稿、审批提案、库存与状态。');
  const [searchParams, setSearchParams] = useSearchParams();
  const searchKey = searchParams.toString();
  const user = useAuthStore((state) => state.user);
  const stores = useAuthStore((state) => state.stores);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const storeRole = selectedStoreRole(stores, selectedStoreId);
  const platformAdmin = isPlatformAdmin(user?.platform_role);
  const canWrite = canManageMarketing(storeRole, user?.platform_role);
  const [createOpen, setCreateOpen] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);

  const state = useMemo(
    () => parseOpsFlashSalesParams(new URLSearchParams(searchKey)),
    [searchKey],
  );

  const resource = useConsumerResource(
    platformAdmin
      ? ''
      : `ops-flash-sales:${selectedStoreId ?? ''}:${state.status}:${state.page}:${state.pageSize}:${state.sort}`,
    (signal) =>
      opsMarketingApi.listFlashSales(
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
    (patch: Partial<OpsFlashSalesUrlState>, options: { resetPage?: boolean } = {}) => {
      const next: OpsFlashSalesUrlState = { ...state, ...patch };
      if (options.resetPage !== false && patch.page === undefined) next.page = 1;
      setSearchParams(buildOpsFlashSalesParams(next));
    },
    [setSearchParams, state],
  );

  const resetFilters = useCallback(() => setSearchParams(new URLSearchParams()), [setSearchParams]);

  if (platformAdmin) {
    return (
      <StateView
        kind="forbidden"
        title="平台管理员不进入秒杀管理"
        description="秒杀管理属于店铺业务页面，平台管理员不能进入店铺营销操作。"
      />
    );
  }

  if (resource.loading && !resource.data) {
    return <StateView kind="loading" description="正在加载秒杀活动…" />;
  }

  if (resource.error && !resource.data) {
    if (isApiError(resource.error) && resource.error.httpStatus === 403) {
      return (
        <StateView
          kind="forbidden"
          title="无权查看秒杀活动"
          description="当前账号没有访问该店铺秒杀活动的权限。"
        />
      );
    }
    return (
      <StateView
        kind="error"
        title="秒杀活动加载失败"
        description={errorMessage(resource.error)}
        error={resource.error instanceof Error ? resource.error : null}
        onRetry={resource.retry}
      />
    );
  }

  const activities = resource.data?.items ?? [];
  const total = resource.data?.total ?? 0;
  const hasFilters = Boolean(state.status);

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="ops-flash-sales-page">
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap' }}>
        <div>
          <Typography.Title level={2}>秒杀管理</Typography.Title>
          <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
            仅展示当前选中店铺的秒杀活动；STORE_ADMIN/OPS 可创建/编辑草稿、提交发布/加库存审批提案并执行暂停/恢复/结束，CS/APPROVER 只读。
          </Typography.Paragraph>
        </div>
        <Space wrap>
          {!canWrite ? <Tag>只读</Tag> : null}
          {canWrite ? (
            <Button
              type="primary"
              data-testid="create-flash-sale"
              onClick={() => setCreateOpen(true)}
            >
              新建秒杀活动
            </Button>
          ) : null}
        </Space>
      </div>

      {notice ? (
        <Alert type="success" showIcon message={notice} data-testid="ops-flash-sales-notice" />
      ) : null}

      <Space wrap data-testid="ops-flash-sale-filters">
        <Select
          aria-label="筛选秒杀状态"
          value={state.status || ''}
          options={STATUS_OPTIONS}
          onChange={(status: FlashSaleStatus | '') => update({ status })}
          style={{ minWidth: 150 }}
        />
        <Select
          aria-label="排序方式"
          value={state.sort}
          options={[...MARKETING_SORT_OPTIONS]}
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

      {activities.length === 0 ? (
        <StateView
          kind="empty"
          title="暂无秒杀活动"
          description={hasFilters ? '当前筛选条件下没有秒杀活动。' : '当前店铺暂无秒杀活动。'}
          action={
            hasFilters ? (
              <Button type="primary" onClick={resetFilters}>
                清空筛选
              </Button>
            ) : canWrite ? (
              <Button type="primary" onClick={() => setCreateOpen(true)}>
                新建秒杀活动
              </Button>
            ) : undefined
          }
        />
      ) : (
        <Space direction="vertical" size="middle" style={{ width: '100%' }}>
          {activities.map((activity) => {
            const items = activity.items ?? [];
            const totalStock = items.reduce((sum, item) => sum + (item.activity_stock ?? 0), 0);
            const remainingStock = items.reduce(
              (sum, item) => sum + (item.remaining_stock ?? 0),
              0,
            );
            return (
              <Card key={activity.id} size="small" data-testid={`ops-flash-sale-card-${activity.id}`}>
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
                        color={flashSaleStatusColor(activity.status)}
                        data-testid={`ops-flash-sale-status-${activity.id}`}
                      >
                        {flashSaleStatusLabel(activity.status)}
                      </Tag>
                      <Typography.Text strong>{activity.name}</Typography.Text>
                      {activity.version != null ? (
                        <Tag>版本：v{activity.version}</Tag>
                      ) : null}
                    </Space>
                    <Space wrap size="middle">
                      <Typography.Text type="secondary">
                        开始：{formatDateTime(activity.start_at)}
                      </Typography.Text>
                      <Typography.Text type="secondary">
                        结束：{formatDateTime(activity.end_at)}
                      </Typography.Text>
                      <Typography.Text type="secondary">
                        商品条目：{items.length}
                      </Typography.Text>
                      <Typography.Text type="secondary">
                        总库存：{totalStock} / 剩余：{remainingStock}
                      </Typography.Text>
                    </Space>
                    {items.length > 0 ? (
                      <Space wrap size="middle">
                        {items.slice(0, 3).map((item) => (
                          <Tag key={item.id}>
                            {item.product_title || item.sku_code || `SKU ${item.sku_id}`}：
                            {formatPriceCents(item.sale_price_cents)}（余 {item.remaining_stock}）
                          </Tag>
                        ))}
                      </Space>
                    ) : null}
                    {activity.approval_id ? (
                      <Link
                        to={`/ops/approvals/${activity.approval_id}`}
                        data-testid={`ops-flash-sale-approval-link-${activity.id}`}
                      >
                        查看审批
                      </Link>
                    ) : null}
                  </Space>
                  <Space wrap align="start">
                    <Link to={`/ops/flash-sales/${activity.id}`}>
                      <Button type="primary" data-testid={`view-ops-flash-sale-${activity.id}`}>
                        详情/条目/操作
                      </Button>
                    </Link>
                  </Space>
                </div>
              </Card>
            );
          })}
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
        <FlashSaleFormModal
          mode="create"
          onClose={() => setCreateOpen(false)}
          onSuccess={() => {
            setCreateOpen(false);
            setNotice('秒杀活动草稿已创建，已刷新列表。');
            resource.retry();
          }}
        />
      ) : null}
    </Space>
  );
}
