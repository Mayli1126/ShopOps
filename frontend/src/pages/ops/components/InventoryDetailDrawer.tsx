import { useState } from 'react';
import { Alert, Button, Card, Drawer, Space, Tag, Typography } from 'antd';
import { Link } from 'react-router-dom';
import { errorMessage, isApiError } from '@/api/errors';
import { opsInventoryApi } from '@/api/opsInventory';
import type {
  ActionProposalResponse,
  Inventory,
  InventoryPolicy,
} from '@/api/types';
import { StateView } from '@/components/states/StateView';
import { formatDateTime, formatSkuSpecs } from '@/pages/consumer/consumerUtils';
import { useConsumerResource } from '@/pages/consumer/useConsumerResource';
import {
  DEFAULT_INVENTORY_POLICY,
  inventoryAlertTypeColor,
  inventoryAlertTypeLabel,
} from '../opsInventoryUtils';
import { InventoryAdjustModal } from './InventoryAdjustModal';
import { InventoryPolicyModal } from './InventoryPolicyModal';
import { PurchaseOrderProposalModal } from './PurchaseOrderProposalModal';

export interface InventoryDetailDrawerProps {
  skuId: string;
  canWrite: boolean;
  onClose: () => void;
}

function Metric({ label, value }: { label: string; value: string | number }) {
  return (
    <Typography.Text>
      {label}：{value}
    </Typography.Text>
  );
}

export function InventoryDetailDrawer({
  skuId,
  canWrite,
  onClose,
}: InventoryDetailDrawerProps) {
  const [policyOpen, setPolicyOpen] = useState(false);
  const [adjustOpen, setAdjustOpen] = useState(false);
  const [purchaseOpen, setPurchaseOpen] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);
  const [proposalNotice, setProposalNotice] = useState<{
    label: string;
    approvalId: string;
  } | null>(null);

  const detailResource = useConsumerResource<Inventory>(
    `inventory-detail:${skuId}`,
    (signal) => opsInventoryApi.getInventory(skuId, { signal }),
  );
  const policyResource = useConsumerResource<InventoryPolicy | null>(
    `inventory-policy:${skuId}`,
    async (signal) => {
      const page = await opsInventoryApi.listPolicies(
        { sku_id: skuId, page: 1, page_size: 20 },
        { signal },
      );
      const items = page.items ?? [];
      return items.find((item) => item.sku_id === skuId) ?? items[0] ?? null;
    },
  );

  const handlePolicySaved = () => {
    setPolicyOpen(false);
    setProposalNotice(null);
    setNotice('库存策略已保存，已刷新库存与策略。');
    policyResource.retry();
    detailResource.retry();
  };

  const handleProposalSuccess = (
    label: string,
    result: ActionProposalResponse,
  ) => {
    setAdjustOpen(false);
    setPurchaseOpen(false);
    setNotice(null);
    setProposalNotice({ label, approvalId: result.approval_id });
    detailResource.retry();
    policyResource.retry();
  };

  const inventory = detailResource.data;
  const policy = policyResource.data;
  const effectivePolicy = policy ?? DEFAULT_INVENTORY_POLICY;

  return (
    <Drawer
      open
      title="库存详情与策略"
      width={680}
      onClose={onClose}
      destroyOnHidden
    >
      <Space
        direction="vertical"
        size="middle"
        style={{ width: '100%' }}
        data-testid="inventory-detail-drawer"
      >
        {notice ? (
          <Alert type="success" showIcon message={notice} data-testid="inventory-detail-notice" />
        ) : null}
        {proposalNotice ? (
          <Alert
            type="success"
            showIcon
            message={`已提交${proposalNotice.label}，已刷新库存与策略；最终执行结果以审批中心为准。`}
            description={
              <Space wrap>
                <Typography.Text>审批单 ID：{proposalNotice.approvalId}</Typography.Text>
                <Link
                  to={`/ops/approvals/${proposalNotice.approvalId}`}
                  data-testid="inventory-proposal-approval-link"
                >
                  前往审批中心查看
                </Link>
              </Space>
            }
            data-testid="inventory-proposal-notice"
          />
        ) : null}

        {detailResource.loading && !inventory ? (
          <StateView kind="loading" description="正在加载库存详情…" />
        ) : detailResource.error && !inventory ? (
          isApiError(detailResource.error) && detailResource.error.httpStatus === 404 ? (
            <StateView
              kind="not-found"
              title="库存记录不存在"
              description="未找到该 SKU 的库存记录。"
            />
          ) : isApiError(detailResource.error) && detailResource.error.httpStatus === 403 ? (
            <StateView
              kind="forbidden"
              title="无权查看该库存"
              description="当前账号没有查看该店铺库存的权限。"
            />
          ) : (
            <StateView
              kind="error"
              title="库存详情加载失败"
              description={errorMessage(detailResource.error)}
              error={detailResource.error instanceof Error ? detailResource.error : null}
              onRetry={detailResource.retry}
            />
          )
        ) : inventory ? (
          <>
            <Card title="库存信息" size="small" data-testid="inventory-detail-info">
              <Space direction="vertical" size="small" style={{ width: '100%' }}>
                <Space wrap size="middle">
                  <Typography.Text strong>
                    {inventory.product_title || `SKU ${inventory.sku_id}`}
                  </Typography.Text>
                  {inventory.sku_code ? <Tag>SKU：{inventory.sku_code}</Tag> : null}
                  {inventory.version != null ? <Tag>版本：{inventory.version}</Tag> : null}
                  {inventory.updated_at ? (
                    <Typography.Text type="secondary">
                      更新时间：{formatDateTime(inventory.updated_at)}
                    </Typography.Text>
                  ) : null}
                </Space>
                {inventory.spec_json ? (
                  <Space wrap>
                    {formatSkuSpecs(inventory.spec_json).map((spec) => (
                      <Tag key={spec.label}>
                        {spec.label}：{spec.value}
                      </Tag>
                    ))}
                  </Space>
                ) : null}
                <Space wrap size="middle">
                  <span data-testid="inventory-detail-on-hand">
                    <Metric label="现有库存 on_hand" value={inventory.on_hand} />
                  </span>
                  <span data-testid="inventory-detail-reserved">
                    <Metric label="预占 reserved" value={inventory.reserved} />
                  </span>
                  <span data-testid="inventory-detail-locked">
                    <Metric label="锁定 locked" value={inventory.locked} />
                  </span>
                  <span data-testid="inventory-detail-available">
                    <Metric label="可用 available" value={inventory.available} />
                  </span>
                </Space>
                <Space wrap size="middle">
                  {inventory.paid_qty_7d != null ? (
                    <Metric label="近7天销量" value={inventory.paid_qty_7d} />
                  ) : null}
                  {inventory.net_sales_qty_7d != null ? (
                    <Metric label="近7天净销量" value={inventory.net_sales_qty_7d} />
                  ) : null}
                  {inventory.avg_daily_net_sales_7d != null ? (
                    <Metric label="日均净销量" value={inventory.avg_daily_net_sales_7d} />
                  ) : null}
                  {inventory.sellable_days != null ? (
                    <Metric label="可售天数" value={inventory.sellable_days} />
                  ) : null}
                  {inventory.suggested_qty != null ? (
                    <Metric label="建议补货" value={inventory.suggested_qty} />
                  ) : null}
                  {inventory.on_order_qty != null ? (
                    <Metric label="在途数量" value={inventory.on_order_qty} />
                  ) : null}
                  {inventory.target_stock != null ? (
                    <Metric label="目标库存" value={inventory.target_stock} />
                  ) : null}
                </Space>
                <Space wrap>
                  <Typography.Text>有效预警：</Typography.Text>
                  {(inventory.alert_types ?? []).length === 0 ? (
                    <Typography.Text type="secondary">无</Typography.Text>
                  ) : (
                    (inventory.alert_types ?? []).map((type) => (
                      <Tag key={type} color={inventoryAlertTypeColor(type)}>
                        {inventoryAlertTypeLabel(type)}
                      </Tag>
                    ))
                  )}
                </Space>
              </Space>
            </Card>

            <Card title="库存策略" size="small" data-testid="inventory-policy-card">
              <Space direction="vertical" size="small" style={{ width: '100%' }}>
                {policyResource.loading && !policy ? (
                  <Typography.Text type="secondary">正在加载库存策略…</Typography.Text>
                ) : policyResource.error && !policy ? (
                  <Alert
                    type="error"
                    showIcon
                    message="库存策略加载失败"
                    description={errorMessage(policyResource.error)}
                    action={
                      <Button size="small" onClick={policyResource.retry}>
                        重试
                      </Button>
                    }
                    data-testid="inventory-policy-load-error"
                  />
                ) : (
                  <>
                    <Typography.Text type="secondary">
                      {policy
                        ? `SKU 级策略${policy.version != null ? `（version=${policy.version}）` : ''}`
                        : '暂无 SKU 级策略覆盖，以下为店铺默认值参考；保存后创建 SKU 级策略。'}
                    </Typography.Text>
                    <Space wrap size="middle">
                      <Metric label="安全库存" value={effectivePolicy.safety_stock} />
                      <Metric label="提前期（天）" value={effectivePolicy.lead_time_days} />
                      <Metric
                        label="安全覆盖天数"
                        value={effectivePolicy.safety_cover_days}
                      />
                      <Metric
                        label="即将缺货天数"
                        value={effectivePolicy.near_stockout_days}
                      />
                      <Metric
                        label="滞销观察天数"
                        value={effectivePolicy.slow_moving_days}
                      />
                      <Metric
                        label="滞销最低可用库存"
                        value={effectivePolicy.slow_moving_min_available}
                      />
                    </Space>
                  </>
                )}
                {canWrite ? (
                  <Space wrap>
                    <Button
                      data-testid="edit-inventory-policy"
                      disabled={policyResource.loading && !policy}
                      onClick={() => setPolicyOpen(true)}
                    >
                      编辑策略
                    </Button>
                    <Button
                      type="primary"
                      data-testid="open-inventory-adjust"
                      onClick={() => setAdjustOpen(true)}
                    >
                      库存调整提案
                    </Button>
                    <Button
                      data-testid="open-purchase-proposal"
                      onClick={() => setPurchaseOpen(true)}
                    >
                      采购提案
                    </Button>
                  </Space>
                ) : (
                  <Tag>只读</Tag>
                )}
              </Space>
            </Card>
          </>
        ) : null}

        {policyOpen && inventory ? (
          <InventoryPolicyModal
            skuId={inventory.sku_id}
            policy={policy}
            onClose={() => setPolicyOpen(false)}
            onSuccess={handlePolicySaved}
          />
        ) : null}
        {adjustOpen && inventory ? (
          <InventoryAdjustModal
            inventory={inventory}
            onClose={() => setAdjustOpen(false)}
            onSuccess={(proposal) => handleProposalSuccess('库存调整提案', proposal)}
          />
        ) : null}
        {purchaseOpen && inventory ? (
          <PurchaseOrderProposalModal
            inventory={inventory}
            onClose={() => setPurchaseOpen(false)}
            onSuccess={(proposal) => handleProposalSuccess('采购提案', proposal)}
          />
        ) : null}
      </Space>
    </Drawer>
  );
}
