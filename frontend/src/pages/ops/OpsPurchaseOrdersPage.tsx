import { useCallback, useMemo, useState } from 'react';
import { Alert, Button, Card, Input, Pagination, Select, Space, Tag, Typography } from 'antd';
import { Link, useSearchParams } from 'react-router-dom';
import { errorMessage, isApiError } from '@/api/errors';
import { opsInventoryApi } from '@/api/opsInventory';
import type { PurchaseOrder, PurchaseOrderStatus } from '@/api/types';
import { isPlatformAdmin, selectedStoreRole } from '@/auth/access';
import { useAuthStore } from '@/auth/authStore';
import { StateView } from '@/components/states/StateView';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import { formatDateTime } from '@/pages/consumer/consumerUtils';
import { useConsumerResource } from '@/pages/consumer/useConsumerResource';
import { ReceivePurchaseOrderModal } from './components/ReceivePurchaseOrderModal';
import {
  OPS_INVENTORY_SORT_OPTIONS,
  PURCHASE_ORDER_STATUSES,
  PURCHASE_ORDER_STATUS_LABELS,
  buildOpsPurchaseOrdersParams,
  canManageInventory,
  canReceivePurchaseOrder,
  parseOpsPurchaseOrdersParams,
  purchaseOrderStatusColor,
  purchaseOrderStatusLabel,
  remainingReceiptQuantity,
  type OpsPurchaseOrdersUrlState,
} from './opsInventoryUtils';

const STATUS_OPTIONS = [
  { value: '', label: '全部状态' },
  ...PURCHASE_ORDER_STATUSES.map((status) => ({
    value: status,
    label: PURCHASE_ORDER_STATUS_LABELS[status],
  })),
];

export function OpsPurchaseOrdersPage() {
  usePageTitle('采购单 - ShopOps 运营端', '查看本店采购单并执行到货确认。');
  const [searchParams, setSearchParams] = useSearchParams();
  const searchKey = searchParams.toString();
  const user = useAuthStore((state) => state.user);
  const stores = useAuthStore((state) => state.stores);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const storeRole = selectedStoreRole(stores, selectedStoreId);
  const platformAdmin = isPlatformAdmin(user?.platform_role);
  const canWrite = canManageInventory(storeRole, user?.platform_role);
  const [receivingOrder, setReceivingOrder] = useState<PurchaseOrder | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  const state = useMemo(
    () => parseOpsPurchaseOrdersParams(new URLSearchParams(searchKey)),
    [searchKey],
  );

  const resource = useConsumerResource(
    platformAdmin
      ? ''
      : `ops-purchase-orders:${selectedStoreId ?? ''}:${state.status}:${state.skuId}:${state.page}:${state.pageSize}:${state.sort}`,
    (signal) =>
      opsInventoryApi.listPurchaseOrders(
        {
          status: state.status || undefined,
          sku_id: state.skuId || undefined,
          page: state.page,
          page_size: state.pageSize,
          sort: state.sort,
        },
        { signal },
      ),
  );

  const update = useCallback(
    (patch: Partial<OpsPurchaseOrdersUrlState>, options: { resetPage?: boolean } = {}) => {
      const next: OpsPurchaseOrdersUrlState = { ...state, ...patch };
      if (options.resetPage !== false && patch.page === undefined) next.page = 1;
      setSearchParams(buildOpsPurchaseOrdersParams(next));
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
        title="平台管理员不进入采购管理"
        description="采购单属于店铺业务页面，平台管理员不能进入店铺采购操作。"
      />
    );
  }

  if (resource.loading && !resource.data) {
    return <StateView kind="loading" description="正在加载采购单…" />;
  }

  if (resource.error && !resource.data) {
    if (isApiError(resource.error) && resource.error.httpStatus === 403) {
      return (
        <StateView
          kind="forbidden"
          title="无权查看采购单"
          description="当前账号没有访问该店铺采购单的权限，或选择了未授权的店铺。"
        />
      );
    }
    return (
      <StateView
        kind="error"
        title="采购单加载失败"
        description={errorMessage(resource.error)}
        error={resource.error instanceof Error ? resource.error : null}
        onRetry={resource.retry}
      />
    );
  }

  const orders = resource.data?.items ?? [];
  const total = resource.data?.total ?? 0;
  const hasFilters = Boolean(state.status || state.skuId);

  return (
    <Space
      direction="vertical"
      size="middle"
      style={{ width: '100%' }}
      data-testid="ops-purchase-orders-page"
    >
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap' }}>
        <div>
          <Typography.Title level={2}>采购单</Typography.Title>
          <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
            采购单仅在 CREATE_PURCHASE_ORDER 审批通过后由后端创建；STORE_ADMIN/OPS 可对 ORDERED/PARTIALLY_RECEIVED 执行到货确认，CS/APPROVER 只读。
          </Typography.Paragraph>
        </div>
        <Space wrap>{!canWrite ? <Tag>只读</Tag> : null}</Space>
      </div>

      {notice ? (
        <Alert type="success" showIcon message={notice} data-testid="purchase-orders-notice" />
      ) : null}

      <Space wrap data-testid="purchase-order-filters">
        <Select
          aria-label="筛选采购单状态"
          value={state.status || ''}
          options={STATUS_OPTIONS}
          onChange={(status: PurchaseOrderStatus | '') => update({ status })}
          style={{ minWidth: 150 }}
        />
        <Input
          key={`sku-${state.skuId}`}
          aria-label="SKU ID"
          data-testid="purchase-order-filter-sku"
          placeholder="按 SKU ID 查询"
          defaultValue={state.skuId}
          style={{ width: 250 }}
          onBlur={(event) => {
            const value = event.target.value.trim();
            if (value !== state.skuId) update({ skuId: value });
          }}
          onPressEnter={(event) => {
            const value = (event.target as HTMLInputElement).value.trim();
            if (value !== state.skuId) update({ skuId: value });
          }}
        />
        <Select
          aria-label="排序方式"
          value={state.sort}
          options={[...OPS_INVENTORY_SORT_OPTIONS]}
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

      {orders.length === 0 ? (
        <StateView
          kind="empty"
          title="暂无采购单"
          description={hasFilters ? '当前筛选条件下没有采购单。' : '当前店铺暂无采购单。'}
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
          {orders.map((order) => (
            <PurchaseOrderCard
              key={order.id}
              order={order}
              canWrite={canWrite}
              onReceive={() => setReceivingOrder(order)}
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
            showTotal={(count) => `共 ${count} 张采购单`}
            onChange={(page) => update({ page }, { resetPage: false })}
          />
        </div>
      ) : null}

      {receivingOrder ? (
        <ReceivePurchaseOrderModal
          order={receivingOrder}
          onClose={() => setReceivingOrder(null)}
          onSuccess={() => {
            setReceivingOrder(null);
            setNotice('到货确认成功，已刷新采购单列表并更新库存。');
            resource.retry();
          }}
        />
      ) : null}
    </Space>
  );
}

function PurchaseOrderCard({
  order,
  canWrite,
  onReceive,
}: {
  order: PurchaseOrder;
  canWrite: boolean;
  onReceive: () => void;
}) {
  const remaining = remainingReceiptQuantity(order);
  const showReceive = canWrite && canReceivePurchaseOrder(order);
  return (
    <Card size="small" data-testid={`purchase-order-card-${order.id}`}>
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 16, flexWrap: 'wrap' }}>
        <Space direction="vertical" size="small" style={{ flex: 1, minWidth: 260 }}>
          <Space wrap>
            <Tag
              color={purchaseOrderStatusColor(order.status)}
              data-testid={`po-status-${order.id}`}
            >
              {purchaseOrderStatusLabel(order.status)}
            </Tag>
            <Typography.Text strong>采购单号：{order.id}</Typography.Text>
            {order.sku_code ? <Tag>SKU：{order.sku_code}</Tag> : null}
          </Space>
          <Space wrap size="middle">
            <Typography.Text>
              {order.product_title || `SKU ${order.sku_id}`}
            </Typography.Text>
            <Typography.Text type="secondary">SKU ID：{order.sku_id}</Typography.Text>
            {order.created_at ? (
              <Typography.Text type="secondary">
                创建时间：{formatDateTime(order.created_at)}
              </Typography.Text>
            ) : null}
          </Space>
          <Space wrap size="middle">
            <Typography.Text>采购数量：{order.quantity}</Typography.Text>
            <Typography.Text>已收数量：{order.received_quantity ?? 0}</Typography.Text>
            <Typography.Text data-testid={`po-remaining-${order.id}`}>
              剩余未到：{remaining}
            </Typography.Text>
            <Typography.Text type="secondary">
              供应商：{order.supplier || '—'}
            </Typography.Text>
            <Typography.Text type="secondary">
              预计到货：{order.expected_at ? formatDateTime(order.expected_at) : '—'}
            </Typography.Text>
          </Space>
          {order.approval_id ? (
            <Link
              to={`/ops/approvals/${order.approval_id}`}
              data-testid={`po-approval-link-${order.id}`}
            >
              查看审批 / 创建来源
            </Link>
          ) : null}
        </Space>
        <Space wrap align="start">
          {showReceive ? (
            <Button
              type="primary"
              data-testid={`receive-po-${order.id}`}
              onClick={onReceive}
            >
              到货确认
            </Button>
          ) : null}
        </Space>
      </div>
    </Card>
  );
}
