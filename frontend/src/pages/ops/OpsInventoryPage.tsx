import { useCallback, useMemo, useState } from 'react';
import { DownloadOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Input, Pagination, Select, Space, Tag, Typography, message } from 'antd';
import { Link, useSearchParams } from 'react-router-dom';
import { errorMessage, isApiError } from '@/api/errors';
import { downloadAuthenticatedCsv } from '@/api/exportCsv';
import { opsInventoryApi } from '@/api/opsInventory';
import type { Inventory, InventoryAlertType } from '@/api/types';
import { isPlatformAdmin, selectedStoreRole } from '@/auth/access';
import { useAuthStore } from '@/auth/authStore';
import { StateView } from '@/components/states/StateView';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import { formatDateTime } from '@/pages/consumer/consumerUtils';
import { useConsumerResource } from '@/pages/consumer/useConsumerResource';
import { InventoryDetailDrawer } from './components/InventoryDetailDrawer';
import {
  INVENTORY_ALERT_TYPES,
  INVENTORY_ALERT_TYPE_LABELS,
  OPS_INVENTORY_SORT_OPTIONS,
  buildOpsInventoryParams,
  canManageInventory,
  inventoryAlertTypeColor,
  inventoryAlertTypeLabel,
  parseOpsInventoryParams,
  type OpsInventoryUrlState,
} from './opsInventoryUtils';

const ALERT_TYPE_OPTIONS = [
  { value: '', label: '全部预警类型' },
  ...INVENTORY_ALERT_TYPES.map((type) => ({
    value: type,
    label: INVENTORY_ALERT_TYPE_LABELS[type],
  })),
];

export function OpsInventoryPage() {
  usePageTitle('库存管理 - ShopOps 运营端', '查看本店库存、销量预测、策略与预警投影。');
  const [searchParams, setSearchParams] = useSearchParams();
  const searchKey = searchParams.toString();
  const user = useAuthStore((state) => state.user);
  const stores = useAuthStore((state) => state.stores);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const storeRole = selectedStoreRole(stores, selectedStoreId);
  const platformAdmin = isPlatformAdmin(user?.platform_role);
  const canWrite = canManageInventory(storeRole, user?.platform_role);
  const [selectedSkuId, setSelectedSkuId] = useState<string | null>(null);

  const state = useMemo(
    () => parseOpsInventoryParams(new URLSearchParams(searchKey)),
    [searchKey],
  );

  const resource = useConsumerResource(
    platformAdmin
      ? ''
      : `ops-inventory:${selectedStoreId ?? ''}:${state.alertType}:${state.skuId}:${state.page}:${state.pageSize}:${state.sort}`,
    (signal) =>
      opsInventoryApi.listInventory(
        {
          status: state.alertType || undefined,
          sku_id: state.skuId || undefined,
          page: state.page,
          page_size: state.pageSize,
          sort: state.sort,
        },
        { signal },
      ),
  );

  const update = useCallback(
    (patch: Partial<OpsInventoryUrlState>, options: { resetPage?: boolean } = {}) => {
      const next: OpsInventoryUrlState = { ...state, ...patch };
      if (options.resetPage !== false && patch.page === undefined) next.page = 1;
      setSearchParams(buildOpsInventoryParams(next));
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
        title="平台管理员不进入库存管理"
        description="库存管理属于店铺业务页面，平台管理员不能进入店铺库存操作。"
      />
    );
  }

  if (resource.loading && !resource.data) {
    return <StateView kind="loading" description="正在加载库存列表…" />;
  }

  if (resource.error && !resource.data) {
    if (isApiError(resource.error) && resource.error.httpStatus === 403) {
      return (
        <StateView
          kind="forbidden"
          title="无权查看库存列表"
          description="当前账号没有访问该店铺库存的权限，或选择了未授权的店铺。"
        />
      );
    }
    return (
      <StateView
        kind="error"
        title="库存列表加载失败"
        description={errorMessage(resource.error)}
        error={resource.error instanceof Error ? resource.error : null}
        onRetry={resource.retry}
      />
    );
  }

  const items = resource.data?.items ?? [];
  const total = resource.data?.total ?? 0;
  const hasFilters = Boolean(state.alertType || state.skuId);

  const handleExport = async () => {
    const params = new URLSearchParams();
    if (state.skuId) params.set('sku_id', state.skuId);
    if (state.alertType) params.set('status', state.alertType);
    if (state.sort) params.set('sort', state.sort);
    const suffix = params.toString();
    try {
      await downloadAuthenticatedCsv(
        suffix ? `/api/ops/inventory/export?${suffix}` : '/api/ops/inventory/export',
        'shopops-inventory.csv',
      );
      void message.success('库存 CSV 导出已开始');
    } catch (err) {
      void message.error(errorMessage(err));
    }
  };

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="ops-inventory-page">
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap' }}>
        <div>
          <Typography.Title level={2}>库存管理</Typography.Title>
          <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
            展示本店库存、销量/可售天数/建议补货与有效预警投影；STORE_ADMIN/OPS 可编辑策略并提交库存调整/采购审批提案，CS/APPROVER 只读。
          </Typography.Paragraph>
        </div>
        <Space wrap>
          {!canWrite ? <Tag>只读</Tag> : null}
          <Button icon={<DownloadOutlined />} onClick={() => void handleExport()}>
            导出 CSV
          </Button>
          <Link to="/ops/inventory/alerts">
            <Button data-testid="go-inventory-alerts">库存预警</Button>
          </Link>
        </Space>
      </div>

      <Space wrap data-testid="ops-inventory-filters">
        <Select
          aria-label="筛选预警类型"
          value={state.alertType || ''}
          options={ALERT_TYPE_OPTIONS}
          onChange={(alertType: InventoryAlertType | '') => update({ alertType })}
          style={{ minWidth: 160 }}
        />
        <Input
          key={`sku-${state.skuId}`}
          aria-label="SKU ID"
          data-testid="inventory-filter-sku"
          placeholder="按 SKU ID 查询"
          defaultValue={state.skuId}
          style={{ width: 260 }}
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

      {items.length === 0 ? (
        <StateView
          kind="empty"
          title="暂无库存记录"
          description={hasFilters ? '当前筛选条件下没有本店库存记录。' : '当前店铺暂无库存记录。'}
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
          {items.map((inventory) => (
            <InventoryCard
              key={inventory.sku_id}
              inventory={inventory}
              onOpen={() => setSelectedSkuId(inventory.sku_id)}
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
            showTotal={(count) => `共 ${count} 条库存`}
            onChange={(page) => update({ page }, { resetPage: false })}
          />
        </div>
      ) : null}

      {selectedSkuId ? (
        <InventoryDetailDrawer
          skuId={selectedSkuId}
          canWrite={canWrite}
          onClose={() => setSelectedSkuId(null)}
        />
      ) : null}
    </Space>
  );
}

function InventoryCard({
  inventory,
  onOpen,
}: {
  inventory: Inventory;
  onOpen: () => void;
}) {
  return (
    <Card size="small" data-testid={`inventory-card-${inventory.sku_id}`}>
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 16, flexWrap: 'wrap' }}>
        <Space direction="vertical" size="small" style={{ flex: 1, minWidth: 260 }}>
          <Space wrap>
            <Typography.Text strong>
              {inventory.product_title || `SKU ${inventory.sku_id}`}
            </Typography.Text>
            {inventory.sku_code ? <Tag>SKU：{inventory.sku_code}</Tag> : null}
            {(inventory.alert_types ?? []).length === 0 ? (
              <Tag color="green">无预警</Tag>
            ) : (
              (inventory.alert_types ?? []).map((type) => (
                <Tag key={type} color={inventoryAlertTypeColor(type)}>
                  {inventoryAlertTypeLabel(type)}
                </Tag>
              ))
            )}
          </Space>
          <Space wrap size="middle">
            <Typography.Text>现有库存：{inventory.on_hand}</Typography.Text>
            <Typography.Text>预占：{inventory.reserved}</Typography.Text>
            <Typography.Text>锁定：{inventory.locked}</Typography.Text>
            <Typography.Text>可用：{inventory.available}</Typography.Text>
          </Space>
          <Space wrap size="middle">
            <Typography.Text type="secondary">
              近7天销量：{inventory.paid_qty_7d ?? '—'}
            </Typography.Text>
            <Typography.Text type="secondary">
              近7天净销量：{inventory.net_sales_qty_7d ?? '—'}
            </Typography.Text>
            <Typography.Text type="secondary">
              可售天数：{inventory.sellable_days ?? '—'}
            </Typography.Text>
            <Typography.Text type="secondary">
              建议补货：{inventory.suggested_qty ?? '—'}
            </Typography.Text>
            {inventory.updated_at ? (
              <Typography.Text type="secondary">
                更新时间：{formatDateTime(inventory.updated_at)}
              </Typography.Text>
            ) : null}
          </Space>
          {inventory.sku_id ? (
            <Typography.Text type="secondary">SKU ID：{inventory.sku_id}</Typography.Text>
          ) : null}
        </Space>
        <Space wrap align="start">
          <Button
            type="primary"
            data-testid={`open-inventory-detail-${inventory.sku_id}`}
            onClick={onOpen}
          >
            详情与策略
          </Button>
        </Space>
      </div>
    </Card>
  );
}
