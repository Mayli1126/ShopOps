import { useCallback, useMemo, useState } from 'react';
import { Alert, Button, Card, Pagination, Select, Space, Tag, Typography } from 'antd';
import { Link, useSearchParams } from 'react-router-dom';
import { errorMessage, isApiError } from '@/api/errors';
import { opsMarketingApi } from '@/api/marketing';
import type { CouponStatus } from '@/api/types';
import { isPlatformAdmin, selectedStoreRole } from '@/auth/access';
import { useAuthStore } from '@/auth/authStore';
import { StateView } from '@/components/states/StateView';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import { formatDateTime } from '@/pages/consumer/consumerUtils';
import { useConsumerResource } from '@/pages/consumer/useConsumerResource';
import { CouponFormModal } from './components/CouponFormModal';
import {
  COUPON_STATUSES,
  COUPON_STATUS_LABELS,
  MARKETING_SORT_OPTIONS,
  buildOpsCouponsParams,
  canManageMarketing,
  couponBenefitText,
  couponRemainingQuantity,
  couponScopeLabel,
  couponStatusColor,
  couponStatusLabel,
  couponThresholdText,
  couponTypeLabel,
  parseOpsCouponsParams,
  type OpsCouponsUrlState,
} from './marketingUtils';

const STATUS_OPTIONS = [
  { value: '', label: '全部状态' },
  ...COUPON_STATUSES.map((status) => ({
    value: status,
    label: COUPON_STATUS_LABELS[status],
  })),
];

export function OpsCouponsPage() {
  usePageTitle('优惠券管理 - ShopOps 运营端', '管理本店优惠券草稿、审批提案、发行量与状态。');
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
    () => parseOpsCouponsParams(new URLSearchParams(searchKey)),
    [searchKey],
  );

  const resource = useConsumerResource(
    platformAdmin
      ? ''
      : `ops-coupons:${selectedStoreId ?? ''}:${state.status}:${state.page}:${state.pageSize}:${state.sort}`,
    (signal) =>
      opsMarketingApi.listCoupons(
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
    (patch: Partial<OpsCouponsUrlState>, options: { resetPage?: boolean } = {}) => {
      const next: OpsCouponsUrlState = { ...state, ...patch };
      if (options.resetPage !== false && patch.page === undefined) next.page = 1;
      setSearchParams(buildOpsCouponsParams(next));
    },
    [setSearchParams, state],
  );

  const resetFilters = useCallback(() => setSearchParams(new URLSearchParams()), [setSearchParams]);

  if (platformAdmin) {
    return (
      <StateView
        kind="forbidden"
        title="平台管理员不进入优惠券管理"
        description="优惠券管理属于店铺业务页面，平台管理员不能进入店铺营销操作。"
      />
    );
  }

  if (resource.loading && !resource.data) {
    return <StateView kind="loading" description="正在加载优惠券…" />;
  }

  if (resource.error && !resource.data) {
    if (isApiError(resource.error) && resource.error.httpStatus === 403) {
      return (
        <StateView
          kind="forbidden"
          title="无权查看优惠券"
          description="当前账号没有访问该店铺优惠券的权限。"
        />
      );
    }
    return (
      <StateView
        kind="error"
        title="优惠券加载失败"
        description={errorMessage(resource.error)}
        error={resource.error instanceof Error ? resource.error : null}
        onRetry={resource.retry}
      />
    );
  }

  const coupons = resource.data?.items ?? [];
  const total = resource.data?.total ?? 0;
  const hasFilters = Boolean(state.status);

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="ops-coupons-page">
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap' }}>
        <div>
          <Typography.Title level={2}>优惠券管理</Typography.Title>
          <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
            仅展示当前选中店铺的优惠券；STORE_ADMIN/OPS 可创建/编辑草稿、提交发布/增发审批提案并执行暂停/恢复/结束，CS/APPROVER 只读。
          </Typography.Paragraph>
        </div>
        <Space wrap>
          {!canWrite ? <Tag>只读</Tag> : null}
          {canWrite ? (
            <Button
              type="primary"
              data-testid="create-coupon"
              onClick={() => setCreateOpen(true)}
            >
              新建优惠券
            </Button>
          ) : null}
        </Space>
      </div>

      {notice ? (
        <Alert type="success" showIcon message={notice} data-testid="ops-coupons-notice" />
      ) : null}

      <Space wrap data-testid="ops-coupon-filters">
        <Select
          aria-label="筛选优惠券状态"
          value={state.status || ''}
          options={STATUS_OPTIONS}
          onChange={(status: CouponStatus | '') => update({ status })}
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

      {coupons.length === 0 ? (
        <StateView
          kind="empty"
          title="暂无优惠券"
          description={hasFilters ? '当前筛选条件下没有优惠券。' : '当前店铺暂无优惠券。'}
          action={
            hasFilters ? (
              <Button type="primary" onClick={resetFilters}>
                清空筛选
              </Button>
            ) : canWrite ? (
              <Button type="primary" onClick={() => setCreateOpen(true)}>
                新建优惠券
              </Button>
            ) : undefined
          }
        />
      ) : (
        <Space direction="vertical" size="middle" style={{ width: '100%' }}>
          {coupons.map((coupon) => (
            <Card key={coupon.id} size="small" data-testid={`ops-coupon-card-${coupon.id}`}>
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
                      color={couponStatusColor(coupon.status)}
                      data-testid={`ops-coupon-status-${coupon.id}`}
                    >
                      {couponStatusLabel(coupon.status)}
                    </Tag>
                    <Tag>{couponTypeLabel(coupon.coupon_type)}</Tag>
                    <Typography.Text strong>{coupon.name}</Typography.Text>
                    {coupon.version != null ? <Tag>版本：v{coupon.version}</Tag> : null}
                  </Space>
                  <Space wrap size="middle">
                    <Typography.Text>{couponThresholdText(coupon.threshold_cents)}</Typography.Text>
                    <Typography.Text>{couponBenefitText(coupon)}</Typography.Text>
                    <Typography.Text type="secondary">
                      适用：{couponScopeLabel(coupon.scope_type)}
                    </Typography.Text>
                  </Space>
                  <Space wrap size="middle">
                    <Typography.Text>发行总量：{coupon.total_quantity}</Typography.Text>
                    <Typography.Text>已领取：{coupon.claimed_quantity}</Typography.Text>
                    <Typography.Text type="secondary">
                      剩余可领：{couponRemainingQuantity(coupon)}
                    </Typography.Text>
                    <Typography.Text type="secondary">
                      每人限领：{coupon.per_user_limit ?? '—'}
                    </Typography.Text>
                  </Space>
                  <Space wrap size="middle">
                    <Typography.Text type="secondary">
                      领取：{formatDateTime(coupon.claim_start_at)} ~{' '}
                      {formatDateTime(coupon.claim_end_at)}
                    </Typography.Text>
                    <Typography.Text type="secondary">
                      使用：{formatDateTime(coupon.use_start_at)} ~{' '}
                      {formatDateTime(coupon.use_end_at)}
                    </Typography.Text>
                  </Space>
                  {coupon.approval_id ? (
                    <Link
                      to={`/ops/approvals/${coupon.approval_id}`}
                      data-testid={`ops-coupon-approval-link-${coupon.id}`}
                    >
                      查看审批
                    </Link>
                  ) : null}
                </Space>
                <Space wrap align="start">
                  <Link to={`/ops/coupons/${coupon.id}`}>
                    <Button type="primary" data-testid={`view-ops-coupon-${coupon.id}`}>
                      详情/条款/操作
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
            showTotal={(count) => `共 ${count} 张优惠券`}
            onChange={(page) => update({ page }, { resetPage: false })}
          />
        </div>
      ) : null}

      {createOpen ? (
        <CouponFormModal
          mode="create"
          onClose={() => setCreateOpen(false)}
          onSuccess={() => {
            setCreateOpen(false);
            setNotice('优惠券草稿已创建，已刷新列表。');
            resource.retry();
          }}
        />
      ) : null}
    </Space>
  );
}
