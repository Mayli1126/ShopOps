import { useState } from 'react';
import { Alert, Button, Card, Space, Tag, Typography } from 'antd';
import type { Order, Refund } from '@/api/types';
import { formatDateTime, formatPriceCents, formatSkuSpecs } from '../consumerUtils';
import {
  canCancelRefund,
  canSubmitReturnShipment,
  inspectionResultLabel,
  refundReasonLabel,
  refundStatusColor,
  refundStatusLabel,
  refundTypeLabel,
  returnOrderStatusLabel,
} from '../refundUtils';
import { RefundCancelButton } from './RefundCancelButton';
import { RefundRequestModal } from './RefundRequestModal';
import { ReturnShipmentButton } from './ReturnShipmentButton';

export interface OrderRefundsSectionProps {
  order: Order;
  onChanged: () => void | Promise<void>;
}

function RefundItemRows({ refund, order }: { refund: Refund; order: Order }) {
  const items = refund.items ?? [];
  if (items.length === 0) return null;
  const orderItems = order.items ?? [];
  return (
    <Space direction="vertical" size={4} style={{ width: '100%' }}>
      <Typography.Text strong>退款明细</Typography.Text>
      {items.map((item) => {
        const orderItem = orderItems.find((entry) => entry.id === item.order_item_id);
        const title =
          item.title || orderItem?.title_snapshot || `订单明细 ${item.order_item_id}`;
        const specJson = item.spec_json ?? orderItem?.spec_snapshot_json;
        return (
          <Space
            key={item.order_item_id}
            wrap
            data-testid={`refund-item-row-${refund.id}-${item.order_item_id}`}
          >
            <Typography.Text>{title}</Typography.Text>
            {formatSkuSpecs(specJson).map((spec) => (
              <Tag key={spec.label}>
                {spec.label}：{spec.value}
              </Tag>
            ))}
            <Typography.Text type="secondary">数量：{item.quantity}</Typography.Text>
            <Typography.Text>退款金额：{formatPriceCents(item.amount_cents)}</Typography.Text>
          </Space>
        );
      })}
    </Space>
  );
}

function RefundCard({
  refund,
  order,
  onChanged,
}: {
  refund: Refund;
  order: Order;
  onChanged: () => void | Promise<void>;
}) {
  const returnOrder = refund.return_order ?? null;
  const canCancel = canCancelRefund(refund);
  const canSubmitReturn = canSubmitReturnShipment(refund);

  return (
    <Card size="small" data-testid={`refund-card-${refund.id}`}>
      <Space direction="vertical" size="small" style={{ width: '100%' }}>
        <Space wrap>
          <Tag
            color={refundStatusColor(refund.status)}
            data-testid={`refund-status-${refund.id}`}
          >
            {refundStatusLabel(refund.status)}
          </Tag>
          <Tag>{refundTypeLabel(refund.refund_type)}</Tag>
          <Typography.Text strong>
            退款金额：{formatPriceCents(refund.amount_cents)}
          </Typography.Text>
        </Space>

        <Space wrap size="middle">
          <Typography.Text>退款原因：{refundReasonLabel(refund.reason_code)}</Typography.Text>
          {refund.created_at ? (
            <Typography.Text type="secondary">
              申请时间：{formatDateTime(refund.created_at)}
            </Typography.Text>
          ) : null}
          {refund.completed_at ? (
            <Typography.Text type="secondary">
              完成时间：{formatDateTime(refund.completed_at)}
            </Typography.Text>
          ) : null}
        </Space>

        {refund.reason_text ? (
          <Typography.Text style={{ whiteSpace: 'pre-wrap' }}>
            补充说明：{refund.reason_text}
          </Typography.Text>
        ) : null}

        {refund.item_refund_cents != null || refund.freight_refund_cents != null ? (
          <Space wrap size="middle">
            {refund.item_refund_cents != null ? (
              <Typography.Text type="secondary">
                商品退款：{formatPriceCents(refund.item_refund_cents)}
              </Typography.Text>
            ) : null}
            {refund.freight_refund_cents != null ? (
              <Typography.Text type="secondary">
                运费退款：{formatPriceCents(refund.freight_refund_cents)}
              </Typography.Text>
            ) : null}
          </Space>
        ) : null}

        <RefundItemRows refund={refund} order={order} />

        {returnOrder ? (
          <div data-testid={`refund-return-order-${refund.id}`}>
            <Space direction="vertical" size={4} style={{ width: '100%' }}>
              <Typography.Text strong>退货单信息</Typography.Text>
              <Space wrap size="middle">
                <Tag>{returnOrderStatusLabel(returnOrder.status)}</Tag>
                <Typography.Text>
                  退货物流单号：{returnOrder.tracking_no || '暂无'}
                </Typography.Text>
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
              </Space>
              {returnOrder.inspection_result ? (
                <Space wrap size="middle">
                  <Typography.Text>
                    质检结果：{inspectionResultLabel(returnOrder.inspection_result)}
                  </Typography.Text>
                  {returnOrder.inspected_at ? (
                    <Typography.Text type="secondary">
                      质检时间：{formatDateTime(returnOrder.inspected_at)}
                    </Typography.Text>
                  ) : null}
                </Space>
              ) : null}
              {returnOrder.notes ? (
                <Typography.Text style={{ whiteSpace: 'pre-wrap' }}>
                  质检备注：{returnOrder.notes}
                </Typography.Text>
              ) : null}
            </Space>
          </div>
        ) : null}

        {refund.failure_reason ? (
          <Alert
            type="error"
            showIcon
            message="退款失败原因"
            description={refund.failure_reason}
            data-testid={`refund-failure-${refund.id}`}
          />
        ) : null}

        {canCancel || canSubmitReturn ? (
          <Space wrap data-testid={`refund-actions-${refund.id}`}>
            {canSubmitReturn ? (
              <ReturnShipmentButton refundId={refund.id} onSubmitted={() => onChanged()} />
            ) : null}
            {canCancel ? (
              <RefundCancelButton refundId={refund.id} onCancelled={() => onChanged()} />
            ) : null}
          </Space>
        ) : null}
      </Space>
    </Card>
  );
}

export function OrderRefundsSection({ order, onChanged }: OrderRefundsSectionProps) {
  const [requestOpen, setRequestOpen] = useState(false);
  const refunds = order.refunds ?? [];
  const refundEligible = order.refund_eligible === true;

  return (
    <Card title="退款与售后" size="small" data-testid="order-refunds-section">
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        {refundEligible ? (
          <Space direction="vertical" size="small" style={{ width: '100%' }}>
            <Space wrap>
              <Typography.Text>
                当前可申请退款，可退金额上限：
                {order.refundable_cents == null
                  ? '—'
                  : formatPriceCents(order.refundable_cents)}
              </Typography.Text>
              {order.refund_window_ends_at ? (
                <Typography.Text type="secondary">
                  退货申请截止：{formatDateTime(order.refund_window_ends_at)}
                </Typography.Text>
              ) : null}
              <Button
                type="primary"
                data-testid="open-refund-request"
                onClick={() => setRequestOpen(true)}
              >
                申请退款
              </Button>
            </Space>
            <Typography.Text type="secondary">
              退款入口与可退明细完全依据后端返回字段展示；金额与最终资格以后端校验为准。
            </Typography.Text>
          </Space>
        ) : null}

        {refunds.length === 0 ? (
          <Typography.Text type="secondary">暂无退款记录。</Typography.Text>
        ) : (
          <Space direction="vertical" size="middle" style={{ width: '100%' }}>
            {refunds.map((refund) => (
              <RefundCard
                key={refund.id}
                refund={refund}
                order={order}
                onChanged={onChanged}
              />
            ))}
          </Space>
        )}
      </Space>

      {requestOpen ? (
        <RefundRequestModal
          order={order}
          onClose={() => setRequestOpen(false)}
          onSuccess={async () => {
            setRequestOpen(false);
            await onChanged();
          }}
        />
      ) : null}
    </Card>
  );
}
