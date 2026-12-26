import { useCallback, useMemo, useRef, useState } from 'react';
import { Alert, Button, Card, Input, Pagination, Select, Space, Tag, Typography } from 'antd';
import { Link, useSearchParams } from 'react-router-dom';
import { errorMessage, isApiError } from '@/api/errors';
import { opsInventoryApi } from '@/api/opsInventory';
import type {
  InventoryAlert,
  InventoryAlertStatus,
  InventoryAlertType,
} from '@/api/types';
import { isPlatformAdmin, selectedStoreRole } from '@/auth/access';
import { useAuthStore } from '@/auth/authStore';
import { StateView } from '@/components/states/StateView';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import { formatDateTime } from '@/pages/consumer/consumerUtils';
import { useConsumerResource } from '@/pages/consumer/useConsumerResource';
import { AlertCloseModal } from './components/AlertCloseModal';
import {
  INVENTORY_ALERT_STATUSES,
  INVENTORY_ALERT_STATUS_LABELS,
  INVENTORY_ALERT_TYPES,
  INVENTORY_ALERT_TYPE_LABELS,
  OPS_INVENTORY_SORT_OPTIONS,
  buildOpsInventoryAlertsParams,
  canAckAlert,
  canCloseAlert,
  canManageInventory,
  formatAlertEvidence,
  inventoryAlertStatusColor,
  inventoryAlertStatusLabel,
  inventoryAlertTypeColor,
  inventoryAlertTypeLabel,
  parseOpsInventoryAlertsParams,
  type OpsInventoryAlertsUrlState,
} from './opsInventoryUtils';
import { severityColor, severityLabel } from './opsProductUtils';

const STATUS_OPTIONS = [
  { value: '', label: '全部状态' },
  ...INVENTORY_ALERT_STATUSES.map((status) => ({
    value: status,
    label: INVENTORY_ALERT_STATUS_LABELS[status],
  })),
];
const TYPE_OPTIONS = [
  { value: '', label: '全部预警类型' },
  ...INVENTORY_ALERT_TYPES.map((type) => ({
    value: type,
    label: INVENTORY_ALERT_TYPE_LABELS[type],
  })),
];

function AckAlertButton({
  alertId,
  onAcked,
  onError,
}: {
  alertId: string;
  onAcked: (alert: InventoryAlert) => void;
  onError: (error: unknown) => void;
}) {
  const caughtRef = useRef<unknown>(null);
  const action = useIdempotentAction(`ops:inventory-alert:ack:${alertId}`, async (key) => {
    try {
      return await opsInventoryApi.ackAlert(alertId, key);
    } catch (caught) {
      caughtRef.current = caught;
      throw caught;
    }
  });

  const run = async () => {
    if (action.pending) return;
    caughtRef.current = null;
    const result = await action.run();
    if (result) {
      onAcked(result);
    } else if (caughtRef.current) {
      onError(caughtRef.current);
    }
  };

  return (
    <Button
      size="small"
      loading={action.pending}
      disabled={action.pending}
      data-testid={`ack-alert-${alertId}`}
      onClick={() => void run()}
    >
      确认预警
    </Button>
  );
}

export function OpsInventoryAlertsPage() {
  usePageTitle('库存预警 - ShopOps 运营端', '查看本店库存预警、证据并确认或人工关闭。');
  const [searchParams, setSearchParams] = useSearchParams();
  const searchKey = searchParams.toString();
  const user = useAuthStore((state) => state.user);
  const stores = useAuthStore((state) => state.stores);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const storeRole = selectedStoreRole(stores, selectedStoreId);
  const platformAdmin = isPlatformAdmin(user?.platform_role);
  const canWrite = canManageInventory(storeRole, user?.platform_role);

  const [closingAlert, setClosingAlert] = useState<InventoryAlert | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [actionError, setActionError] = useState<unknown>(null);

  const state = useMemo(
    () => parseOpsInventoryAlertsParams(new URLSearchParams(searchKey)),
    [searchKey],
  );

  const resource = useConsumerResource(
    platformAdmin
      ? ''
      : `ops-inventory-alerts:${selectedStoreId ?? ''}:${state.status}:${state.alertType}:${state.skuId}:${state.page}:${state.pageSize}:${state.sort}`,
    (signal) =>
      opsInventoryApi.listAlerts(
        {
          status: state.status || undefined,
          alert_type: state.alertType || undefined,
          sku_id: state.skuId || undefined,
          page: state.page,
          page_size: state.pageSize,
          sort: state.sort,
        },
        { signal },
      ),
  );

  const update = useCallback(
    (patch: Partial<OpsInventoryAlertsUrlState>, options: { resetPage?: boolean } = {}) => {
      const next: OpsInventoryAlertsUrlState = { ...state, ...patch };
      if (options.resetPage !== false && patch.page === undefined) next.page = 1;
      setSearchParams(buildOpsInventoryAlertsParams(next));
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
        description="库存预警属于店铺业务页面，平台管理员不能进入店铺库存操作。"
      />
    );
  }

  if (resource.loading && !resource.data) {
    return <StateView kind="loading" description="正在加载库存预警…" />;
  }

  if (resource.error && !resource.data) {
    if (isApiError(resource.error) && resource.error.httpStatus === 403) {
      return (
        <StateView
          kind="forbidden"
          title="无权查看库存预警"
          description="当前账号没有访问该店铺库存预警的权限，或选择了未授权的店铺。"
        />
      );
    }
    return (
      <StateView
        kind="error"
        title="库存预警加载失败"
        description={errorMessage(resource.error)}
        error={resource.error instanceof Error ? resource.error : null}
        onRetry={resource.retry}
      />
    );
  }

  const alerts = resource.data?.items ?? [];
  const total = resource.data?.total ?? 0;
  const hasFilters = Boolean(state.status || state.alertType || state.skuId);

  const handleAcked = () => {
    setActionError(null);
    setNotice('预警已确认，已刷新列表。');
    resource.retry();
  };

  const handleClosed = () => {
    setClosingAlert(null);
    setActionError(null);
    setNotice('预警已关闭，已刷新列表。');
    resource.retry();
  };

  return (
    <Space
      direction="vertical"
      size="middle"
      style={{ width: '100%' }}
      data-testid="ops-inventory-alerts-page"
    >
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap' }}>
        <div>
          <Typography.Title level={2}>库存预警</Typography.Title>
          <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
            仅展示当前选中店铺的库存预警与证据；STORE_ADMIN/OPS 可确认（OPEN→ACKNOWLEDGED）或人工关闭（需原因≤255），CS/APPROVER 只读，CLOSED 不可再操作。
          </Typography.Paragraph>
        </div>
        <Space wrap>
          {!canWrite ? <Tag>只读</Tag> : null}
          <Link to="/ops/inventory">
            <Button>返回库存管理</Button>
          </Link>
        </Space>
      </div>

      {notice ? (
        <Alert type="success" showIcon message={notice} data-testid="inventory-alerts-notice" />
      ) : null}
      {actionError ? (
        <Alert
          type="error"
          showIcon
          message="预警操作失败"
          description={errorMessage(actionError)}
          data-testid="inventory-alert-action-error"
        />
      ) : null}

      <Space wrap data-testid="inventory-alert-filters">
        <Select
          aria-label="筛选预警状态"
          value={state.status || ''}
          options={STATUS_OPTIONS}
          onChange={(status: InventoryAlertStatus | '') => update({ status })}
          style={{ minWidth: 150 }}
        />
        <Select
          aria-label="筛选预警类型"
          value={state.alertType || ''}
          options={TYPE_OPTIONS}
          onChange={(alertType: InventoryAlertType | '') => update({ alertType })}
          style={{ minWidth: 160 }}
        />
        <Input
          key={`sku-${state.skuId}`}
          aria-label="SKU ID"
          data-testid="alert-filter-sku"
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

      {alerts.length === 0 ? (
        <StateView
          kind="empty"
          title="暂无库存预警"
          description={hasFilters ? '当前筛选条件下没有库存预警。' : '当前店铺暂无库存预警。'}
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
          {alerts.map((alert) => {
            const showAck = canWrite && canAckAlert(alert.status);
            const showClose = canWrite && canCloseAlert(alert.status);
            return (
              <Card key={alert.id} size="small" data-testid={`inventory-alert-card-${alert.id}`}>
                <Space direction="vertical" size="small" style={{ width: '100%' }}>
                  <div
                    style={{
                      display: 'flex',
                      justifyContent: 'space-between',
                      gap: 16,
                      flexWrap: 'wrap',
                    }}
                  >
                    <Space wrap>
                      <Tag
                        color={inventoryAlertStatusColor(alert.status)}
                        data-testid={`alert-status-${alert.id}`}
                      >
                        {inventoryAlertStatusLabel(alert.status)}
                      </Tag>
                      <Tag color={inventoryAlertTypeColor(alert.alert_type)}>
                        {inventoryAlertTypeLabel(alert.alert_type)}
                      </Tag>
                      <Tag color={severityColor(alert.severity)}>
                        严重度：{severityLabel(alert.severity)} / {alert.severity}
                      </Tag>
                      <Typography.Text strong>SKU：{alert.sku_id}</Typography.Text>
                    </Space>
                    <Space wrap>
                      {showAck ? (
                        <AckAlertButton
                          alertId={alert.id}
                          onAcked={handleAcked}
                          onError={(caught) => setActionError(caught)}
                        />
                      ) : null}
                      {showClose ? (
                        <Button
                          size="small"
                          danger
                          data-testid={`close-alert-${alert.id}`}
                          onClick={() => setClosingAlert(alert)}
                        >
                          人工关闭
                        </Button>
                      ) : null}
                    </Space>
                  </div>
                  <Space wrap size="middle">
                    {alert.opened_at ? (
                      <Typography.Text type="secondary">
                        触发时间：{formatDateTime(alert.opened_at)}
                      </Typography.Text>
                    ) : null}
                    {alert.acknowledged_at ? (
                      <Typography.Text type="secondary">
                        确认时间：{formatDateTime(alert.acknowledged_at)}
                      </Typography.Text>
                    ) : null}
                    {alert.closed_at ? (
                      <Typography.Text type="secondary">
                        关闭时间：{formatDateTime(alert.closed_at)}
                      </Typography.Text>
                    ) : null}
                    {alert.close_reason ? (
                      <Typography.Text type="secondary">
                        关闭原因：{alert.close_reason}
                      </Typography.Text>
                    ) : null}
                  </Space>
                  <div>
                    <Typography.Text strong>证据</Typography.Text>
                    <pre
                      data-testid={`alert-evidence-${alert.id}`}
                      style={{
                        margin: '4px 0 0',
                        padding: 8,
                        background: '#fafafa',
                        borderRadius: 6,
                        whiteSpace: 'pre-wrap',
                        wordBreak: 'break-word',
                        maxHeight: 200,
                        overflow: 'auto',
                      }}
                    >
                      {formatAlertEvidence(alert.evidence_json ?? {})}
                    </pre>
                  </div>
                </Space>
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
            showTotal={(count) => `共 ${count} 条预警`}
            onChange={(page) => update({ page }, { resetPage: false })}
          />
        </div>
      ) : null}

      {closingAlert ? (
        <AlertCloseModal
          alert={closingAlert}
          onClose={() => setClosingAlert(null)}
          onSuccess={handleClosed}
        />
      ) : null}
    </Space>
  );
}
