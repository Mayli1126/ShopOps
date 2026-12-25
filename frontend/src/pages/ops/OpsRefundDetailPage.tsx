import { useState } from 'react';
import { Alert, Button, Card, Space, Table, Tag, Typography } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { Link, useParams } from 'react-router-dom';
import { errorMessage, isApiError } from '@/api/errors';
import { refundsApi } from '@/api/refunds';
import type { Refund, RefundItem, ReturnOrder } from '@/api/types';
import { isPlatformAdmin, selectedStoreRole } from '@/auth/access';
import { useAuthStore } from '@/auth/authStore';
import { StateView } from '@/components/states/StateView';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import {
  formatDateTime,
  formatPriceCents,
  formatSkuSpecs,
} from '@/pages/consumer/consumerUtils';
import {
  canOpsInspection,
  canOpsManualClose,
  canOpsReturnReceived,
  inspectionResultLabel,
  refundReasonLabel,
  refundStatusColor,
  refundStatusLabel,
  refundTypeLabel,
  returnOrderStatusLabel,
} from '@/pages/consumer/refundUtils';
import { useConsumerResource } from '@/pages/consumer/useConsumerResource';
import { InspectionModal } from './components/InspectionModal';
import { ManualCloseModal } from './components/ManualCloseModal';
import { ReturnReceivedButton } from './components/ReturnReceivedButton';

function ReturnOrderCard({ returnOrder }: { returnOrder: ReturnOrder | null }) {
  if (!returnOrder) {
    return (
      <Card title="退货单" size="small" data-testid="ops-refund-return-order">
        <Typography.Text type="secondary">无退货单（仅退款申请）。</Typography.Text>
      </Card>
    );
  }
  return (
    <Card title="退货单" size="small" data-testid="ops-refund-return-order">
      <Space direction="vertical" size="small">
        <Space wrap>
          <Tag data-testid="return-order-status">{returnOrderStatusLabel(returnOrder.status)}</Tag>
          <Typography.Text>退货单 ID：{returnOrder.id}</Typography.Text>
          <Typography.Text>退货物流单号：{returnOrder.tracking_no || '暂无'}</Typography.Text>
        </Space>
        <Space wrap size="middle">
          {returnOrder.shipped_at ? (
            <Typography.Text type="secondary">
              寄出时间：{formatDateTime(returnOrder.shipped_at)}
            </Typography.Text>
          ) : null}
          {returnOrder.received_at ? (
            <Typography.Text type="secondary">
              收货时间：{formatDateTime(returnOrder.received_at)}
            </Typography.Text>
          ) : null}
          {returnOrder.inspection_result ? (
            <Typography.Text data-testid="return-inspection-result">
              质检结果：{inspectionResultLabel(returnOrder.inspection_result)}
            </Typography.Text>
          ) : null}
          {returnOrder.inspected_at ? (
            <Typography.Text type="secondary">
              质检时间：{formatDateTime(returnOrder.inspected_at)}
            </Typography.Text>
          ) : null}
        </Space>
        {returnOrder.notes ? (
          <Typography.Text style={{ whiteSpace: 'pre-wrap' }}>
            质检备注：{returnOrder.notes}
          </Typography.Text>
        ) : null}
        {returnOrder.created_at ? (
          <Typography.Text type="secondary">
            创建时间：{formatDateTime(returnOrder.created_at)}
          </Typography.Text>
        ) : null}
      </Space>
    </Card>
  );
}

export function OpsRefundDetailPage() {
  const { id } = useParams<{ id: string }>();
  const user = useAuthStore((state) => state.user);
  const stores = useAuthStore((state) => state.stores);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const storeRole = selectedStoreRole(stores, selectedStoreId);
  const platformAdmin = isPlatformAdmin(user?.platform_role);

  const [inspectionOpen, setInspectionOpen] = useState(false);
  const [manualCloseOpen, setManualCloseOpen] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);
  const [actionError, setActionError] = useState<unknown>(null);

  const resource = useConsumerResource<Refund>(
    id && !platformAdmin ? `ops-refund:${id}:${selectedStoreId ?? ''}` : '',
    (signal) => refundsApi.getOpsRefund(id as string, { signal }),
  );
  usePageTitle('退款详情 - ShopOps 运营端', '查看退款/退货/质检详情并按权限处理。');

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
    return <StateView kind="loading" description="正在加载退款详情…" />;
  }

  if (resource.error && !resource.data) {
    const error = resource.error;
    if (isApiError(error) && error.httpStatus === 403) {
      return (
        <StateView
          kind="forbidden"
          title="无权查看该退款"
          description="当前账号没有查看该店铺退款的权限，或退款属于其他店铺。"
        />
      );
    }
    if (isApiError(error) && (error.httpStatus === 404 || error.code === 'NOT_FOUND')) {
      return (
        <StateView
          kind="not-found"
          title="退款记录不存在"
          description="退款记录不存在或对当前账号不可见。"
          action={
            <Link to="/ops/refunds">
              <Button type="primary">返回退款列表</Button>
            </Link>
          }
        />
      );
    }
    return (
      <StateView
        kind="error"
        title="退款详情加载失败"
        description={errorMessage(error)}
        error={error instanceof Error ? error : null}
        onRetry={resource.retry}
      />
    );
  }

  const refund = resource.data;
  if (!refund) {
    return (
      <StateView
        kind="not-found"
        title="退款记录不存在"
        description="未找到可展示的退款记录。"
        action={
          <Link to="/ops/refunds">
            <Button type="primary">返回退款列表</Button>
          </Link>
        }
      />
    );
  }

  const handleActionError = (caught: unknown) => {
    // Keep the current modal/button mounted on failure so retry reuses the same
    // Idempotency-Key; authoritative refresh happens only after success (D24).
    setActionError(caught);
  };

  const handleSuccess = async (message: string) => {
    setActionError(null);
    setNotice(message);
    setInspectionOpen(false);
    setManualCloseOpen(false);
    resource.retry();
  };

  const canReturnReceived = canOpsReturnReceived(refund, storeRole, user?.platform_role);
  const canInspect = canOpsInspection(refund, storeRole, user?.platform_role);
  const canManualClose = canOpsManualClose(refund, storeRole, user?.platform_role);
  const readOnly = !canReturnReceived && !canInspect && !canManualClose;
  const items = refund.items ?? [];
  const returnOrder = refund.return_order ?? null;

  const itemColumns: ColumnsType<RefundItem> = [
    {
      title: '商品',
      key: 'title',
      render: (_: unknown, item) => (
        <Space direction="vertical" size={2}>
          <Typography.Text strong>
            {item.title || `订单明细 ${item.order_item_id}`}
          </Typography.Text>
          <Space wrap>
            {formatSkuSpecs(item.spec_json).map((spec) => (
              <Tag key={spec.label}>
                {spec.label}：{spec.value}
              </Tag>
            ))}
          </Space>
        </Space>
      ),
    },
    {
      title: '订单明细 ID',
      dataIndex: 'order_item_id',
      key: 'order_item_id',
    },
    { title: '数量', dataIndex: 'quantity', key: 'quantity' },
    {
      title: '退款金额',
      key: 'amount',
      render: (_: unknown, item) => formatPriceCents(item.amount_cents),
    },
  ];

  return (
    <Space
      direction="vertical"
      size="middle"
      style={{ width: '100%' }}
      data-testid="ops-refund-detail"
    >
      <Link to="/ops/refunds">返回退款列表</Link>
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 16, flexWrap: 'wrap' }}>
        <div>
          <Typography.Title level={2}>退款详情</Typography.Title>
          <Space wrap>
            <Typography.Text>退款单号：{refund.id}</Typography.Text>
            <Tag
              color={refundStatusColor(refund.status)}
              data-testid="ops-refund-detail-status"
            >
              {refundStatusLabel(refund.status)}
            </Tag>
            <Tag>{refundTypeLabel(refund.refund_type)}</Tag>
            {readOnly ? <Tag>只读</Tag> : null}
          </Space>
        </div>
        <Space wrap>
          {canReturnReceived ? (
            <ReturnReceivedButton
              refundId={refund.id}
              onSuccess={() =>
                handleSuccess('已标记收到退货，已刷新退款详情；最终状态以后端为准。')
              }
              onError={handleActionError}
            />
          ) : null}
          {canInspect ? (
            <Button
              type="primary"
              data-testid="open-inspection"
              onClick={() => setInspectionOpen(true)}
            >
              提交质检结果
            </Button>
          ) : null}
          {canManualClose ? (
            <Button
              danger
              data-testid="open-manual-close"
              onClick={() => setManualCloseOpen(true)}
            >
              手工关闭退款
            </Button>
          ) : null}
        </Space>
      </div>

      {actionError ? (
        <Alert
          type="error"
          showIcon
          message="操作失败"
          description={errorMessage(actionError)}
          data-testid="ops-refund-action-error"
        />
      ) : null}
      {notice ? (
        <Alert
          type="info"
          showIcon
          message={notice}
          data-testid="ops-refund-action-notice"
        />
      ) : null}

      <Card title="基本信息" size="small">
        <Space direction="vertical" size="small" style={{ width: '100%' }}>
          <Typography.Text>
            订单：
            <Link to={`/ops/orders/${refund.order_id}`}>{refund.order_id}</Link>
          </Typography.Text>
          <Typography.Text>退款类型：{refundTypeLabel(refund.refund_type)}</Typography.Text>
          <Typography.Text>
            退款原因：{refundReasonLabel(refund.reason_code)}
          </Typography.Text>
          {refund.reason_text ? (
            <Typography.Text style={{ whiteSpace: 'pre-wrap' }}>
              补充说明：{refund.reason_text}
            </Typography.Text>
          ) : null}
          {refund.requester_user_id ? (
            <Typography.Text>申请人用户 ID：{refund.requester_user_id}</Typography.Text>
          ) : null}
          {refund.created_at ? (
            <Typography.Text>申请时间：{formatDateTime(refund.created_at)}</Typography.Text>
          ) : null}
          {refund.updated_at ? (
            <Typography.Text>更新时间：{formatDateTime(refund.updated_at)}</Typography.Text>
          ) : null}
          {refund.completed_at ? (
            <Typography.Text>完成时间：{formatDateTime(refund.completed_at)}</Typography.Text>
          ) : null}
          {refund.approval_id ? (
            <Typography.Text>
              审批单：
              <Link
                to={`/ops/approvals/${refund.approval_id}`}
                data-testid="refund-approval-link"
              >
                查看审批
              </Link>
            </Typography.Text>
          ) : null}
        </Space>
      </Card>

      <Card title="金额与结果" size="small">
        <Space direction="vertical" size="small" style={{ width: '100%' }}>
          <Typography.Title level={4} style={{ margin: 0 }}>
            退款金额：{formatPriceCents(refund.amount_cents)}
          </Typography.Title>
          {refund.item_refund_cents != null ? (
            <Typography.Text>
              商品退款：{formatPriceCents(refund.item_refund_cents)}
            </Typography.Text>
          ) : null}
          {refund.freight_refund_cents != null ? (
            <Typography.Text>
              运费退款：{formatPriceCents(refund.freight_refund_cents)}
            </Typography.Text>
          ) : null}
          {refund.failure_reason ? (
            <Alert
              type="error"
              showIcon
              message="退款失败原因"
              description={refund.failure_reason}
              data-testid="refund-failure-reason"
            />
          ) : null}
        </Space>
      </Card>

      <Card title="退款明细" size="small" data-testid="ops-refund-items">
        <Table<RefundItem>
          rowKey="order_item_id"
          size="small"
          columns={itemColumns}
          dataSource={items}
          pagination={false}
          locale={{ emptyText: '暂无退款明细' }}
          scroll={{ x: 640 }}
        />
      </Card>

      <ReturnOrderCard returnOrder={returnOrder} />

      {inspectionOpen ? (
        <InspectionModal
          refundId={refund.id}
          onClose={() => setInspectionOpen(false)}
          onSuccess={() =>
            handleSuccess('质检结果已提交，已刷新退款详情；最终状态以后端为准。')
          }
          onError={handleActionError}
        />
      ) : null}

      {manualCloseOpen ? (
        <ManualCloseModal
          refundId={refund.id}
          onClose={() => setManualCloseOpen(false)}
          onSuccess={() =>
            handleSuccess('已提交手工关闭，已刷新退款详情；最终状态以后端为准。')
          }
          onError={handleActionError}
        />
      ) : null}
    </Space>
  );
}
