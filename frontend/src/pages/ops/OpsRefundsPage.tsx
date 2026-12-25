import { useCallback, useMemo } from 'react';
import { Button, Card, Input, Pagination, Select, Space, Tag, Typography } from 'antd';
import { Link, useSearchParams } from 'react-router-dom';
import { errorMessage, isApiError } from '@/api/errors';
import { refundsApi } from '@/api/refunds';
import type { Refund, RefundStatus, RefundType } from '@/api/types';
import { isPlatformAdmin } from '@/auth/access';
import { useAuthStore } from '@/auth/authStore';
import { StateView } from '@/components/states/StateView';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import { formatDateTime, formatPriceCents } from '@/pages/consumer/consumerUtils';
import {
  REFUND_STATUSES,
  REFUND_STATUS_LABELS,
  REFUND_TYPES,
  REFUND_TYPE_LABELS,
  refundReasonLabel,
  refundStatusColor,
  refundStatusLabel,
  refundTypeLabel,
  returnOrderStatusLabel,
} from '@/pages/consumer/refundUtils';
import { useConsumerResource } from '@/pages/consumer/useConsumerResource';
import {
  OPS_REFUND_SORT_OPTIONS,
  buildOpsRefundsParams,
  parseOpsRefundsParams,
  type OpsRefundsUrlState,
} from './opsRefundUtils';

const STATUS_OPTIONS = [
  { value: '', label: '全部状态' },
  ...REFUND_STATUSES.map((status) => ({ value: status, label: REFUND_STATUS_LABELS[status] })),
];
const TYPE_OPTIONS = [
  { value: '', label: '全部类型' },
  ...REFUND_TYPES.map((type) => ({ value: type, label: REFUND_TYPE_LABELS[type] })),
];

export function OpsRefundsPage() {
  usePageTitle('退款与退货 - ShopOps 运营端', '查看本店退款/退货/质检进度并按权限处理。');
  const [searchParams, setSearchParams] = useSearchParams();
  const searchKey = searchParams.toString();
  const user = useAuthStore((state) => state.user);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const platformAdmin = isPlatformAdmin(user?.platform_role);

  const state = useMemo(
    () => parseOpsRefundsParams(new URLSearchParams(searchKey)),
    [searchKey],
  );

  const resource = useConsumerResource(
    platformAdmin
      ? ''
      : `ops-refunds:${selectedStoreId ?? ''}:${state.status}:${state.refundType}:${state.from}:${state.to}:${state.page}:${state.pageSize}:${state.sort}`,
    (signal) =>
      refundsApi.listOpsRefunds(
        {
          status: state.status || undefined,
          refund_type: state.refundType || undefined,
          from: state.from || undefined,
          to: state.to || undefined,
          page: state.page,
          page_size: state.pageSize,
          sort: state.sort,
        },
        { signal },
      ),
  );

  const update = useCallback(
    (patch: Partial<OpsRefundsUrlState>, options: { resetPage?: boolean } = {}) => {
      const next: OpsRefundsUrlState = { ...state, ...patch };
      if (options.resetPage !== false && patch.page === undefined) next.page = 1;
      setSearchParams(buildOpsRefundsParams(next));
    },
    [setSearchParams, state],
  );

  const resetFilters = useCallback(() => {
    setSearchParams(new URLSearchParams());
  }, [setSearchParams]);

  if (platformAdmin) {
    return (
      <StateView
        kind="forbidden"
        title="平台管理员不进入退款管理"
        description="退款/退货管理属于店铺业务页面，平台管理员不能进入店铺退款操作。"
      />
    );
  }

  if (resource.loading && !resource.data) {
    return <StateView kind="loading" description="正在加载退款列表…" />;
  }

  if (resource.error && !resource.data) {
    if (isApiError(resource.error) && resource.error.httpStatus === 403) {
      return (
        <StateView
          kind="forbidden"
          title="无权查看退款列表"
          description="当前账号没有访问该店铺退款的权限，或选择了未授权的店铺。"
        />
      );
    }
    return (
      <StateView
        kind="error"
        title="退款列表加载失败"
        description={errorMessage(resource.error)}
        error={resource.error instanceof Error ? resource.error : null}
        onRetry={resource.retry}
      />
    );
  }

  const refunds = resource.data?.items ?? [];
  const total = resource.data?.total ?? 0;
  const hasFilters = Boolean(state.status || state.refundType || state.from || state.to);

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="ops-refunds-page">
      <div>
        <Typography.Title level={2}>退款与退货</Typography.Title>
        <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
          仅展示当前选中店铺的退款/退货单；所有店铺成员只读查看，具体收到退货、质检与手工关闭操作按角色权限在详情页提供。
        </Typography.Paragraph>
      </div>

      <Space wrap data-testid="ops-refund-filters">
        <Select
          aria-label="筛选退款状态"
          value={state.status || ''}
          options={STATUS_OPTIONS}
          onChange={(status: RefundStatus | '') => update({ status })}
          style={{ minWidth: 150 }}
        />
        <Select
          aria-label="筛选退款类型"
          value={state.refundType || ''}
          options={TYPE_OPTIONS}
          onChange={(refundType: RefundType | '') => update({ refundType })}
          style={{ minWidth: 150 }}
        />
        <Select
          aria-label="排序方式"
          value={state.sort}
          options={[...OPS_REFUND_SORT_OPTIONS]}
          onChange={(sort: '-created_at' | 'created_at') => update({ sort })}
          style={{ minWidth: 140 }}
        />
        <Input
          key={`from-${state.from}`}
          aria-label="开始时间"
          data-testid="ops-refunds-from"
          placeholder="开始时间（可选）"
          defaultValue={state.from}
          style={{ width: 180 }}
          onBlur={(event) => {
            const value = event.target.value.trim();
            if (value !== state.from) update({ from: value });
          }}
          onPressEnter={(event) => {
            const value = (event.target as HTMLInputElement).value.trim();
            if (value !== state.from) update({ from: value });
          }}
        />
        <Input
          key={`to-${state.to}`}
          aria-label="结束时间"
          data-testid="ops-refunds-to"
          placeholder="结束时间（可选）"
          defaultValue={state.to}
          style={{ width: 180 }}
          onBlur={(event) => {
            const value = event.target.value.trim();
            if (value !== state.to) update({ to: value });
          }}
          onPressEnter={(event) => {
            const value = (event.target as HTMLInputElement).value.trim();
            if (value !== state.to) update({ to: value });
          }}
        />
        <Button
          onClick={resetFilters}
          disabled={
            !hasFilters && state.page === 1 && state.sort === '-created_at'
          }
        >
          重置筛选
        </Button>
      </Space>

      {refunds.length === 0 ? (
        <StateView
          kind="empty"
          title="暂无退款记录"
          description={hasFilters ? '当前筛选条件下没有本店退款记录。' : '当前店铺暂无退款或退货记录。'}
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
          {refunds.map((refund) => (
            <OpsRefundCard key={refund.id} refund={refund} />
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
            showTotal={(count) => `共 ${count} 条退款`}
            onChange={(page) => update({ page }, { resetPage: false })}
          />
        </div>
      ) : null}
    </Space>
  );
}

function OpsRefundCard({ refund }: { refund: Refund }) {
  const returnOrder = refund.return_order ?? null;
  return (
    <Card size="small" data-testid={`ops-refund-card-${refund.id}`}>
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 16, flexWrap: 'wrap' }}>
        <Space direction="vertical" size="small" style={{ flex: 1, minWidth: 260 }}>
          <Space wrap>
            <Tag
              color={refundStatusColor(refund.status)}
              data-testid={`ops-refund-status-${refund.id}`}
            >
              {refundStatusLabel(refund.status)}
            </Tag>
            <Tag>{refundTypeLabel(refund.refund_type)}</Tag>
            <Typography.Text strong>退款单号：{refund.id}</Typography.Text>
          </Space>
          <Space wrap size="middle">
            <Typography.Text>订单号：{refund.order_id}</Typography.Text>
            <Typography.Text>退款金额：{formatPriceCents(refund.amount_cents)}</Typography.Text>
            <Typography.Text type="secondary">
              退款原因：{refundReasonLabel(refund.reason_code)}
            </Typography.Text>
            {refund.created_at ? (
              <Typography.Text type="secondary">
                申请时间：{formatDateTime(refund.created_at)}
              </Typography.Text>
            ) : null}
          </Space>
          {returnOrder ? (
            <Space wrap size="middle">
              <Tag>{returnOrderStatusLabel(returnOrder.status)}</Tag>
              <Typography.Text type="secondary">
                退货物流：{returnOrder.tracking_no || '暂无'}
              </Typography.Text>
            </Space>
          ) : (
            <Typography.Text type="secondary">无退货单（仅退款）</Typography.Text>
          )}
          {refund.approval_id ? (
            <Link
              to={`/ops/approvals/${refund.approval_id}`}
              data-testid={`ops-refund-approval-link-${refund.id}`}
            >
              查看审批
            </Link>
          ) : null}
        </Space>
        <Space wrap align="start">
          <Link to={`/ops/refunds/${refund.id}`}>
            <Button type="primary" data-testid={`view-ops-refund-${refund.id}`}>
              查看详情
            </Button>
          </Link>
        </Space>
      </div>
    </Card>
  );
}
