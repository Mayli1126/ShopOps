import { useRef, useState } from 'react';
import { Alert, Button, Checkbox, Input, Modal, Select, Space, Tag, Typography } from 'antd';
import { errorMessage } from '@/api/errors';
import { refundsApi, type RefundCreateInput } from '@/api/refunds';
import type { Order, Refund, RefundReasonCode, RefundType } from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { formatDateTime, formatPriceCents, formatSkuSpecs } from '../consumerUtils';
import {
  REFUND_REASON_OPTIONS,
  REFUND_REASON_TEXT_MAX_LENGTH,
  REFUND_REQUEST_TYPE_OPTIONS,
  refundReasonLabel,
  refundTypeLabel,
} from '../refundUtils';

export interface RefundRequestModalProps {
  order: Order;
  onClose: () => void;
  onSuccess: (refund: Refund) => void | Promise<void>;
}

function defaultRefundType(order: Order): 'REFUND_ONLY' | 'RETURN_REFUND' {
  if (order.status === 'PAID') return 'REFUND_ONLY';
  return 'RETURN_REFUND';
}

export function RefundRequestModal({ order, onClose, onSuccess }: RefundRequestModalProps) {
  const refundableItems = order.refundable_items ?? [];
  const orderItems = order.items ?? [];
  const allIds = refundableItems.map((item) => item.order_item_id);
  const [refundType, setRefundType] = useState<'REFUND_ONLY' | 'RETURN_REFUND'>(() =>
    defaultRefundType(order),
  );
  const [selectedIds, setSelectedIds] = useState<string[]>(allIds);
  const [reasonCode, setReasonCode] = useState<RefundReasonCode | undefined>(undefined);
  const [reasonText, setReasonText] = useState('');
  const [validationError, setValidationError] = useState<string | null>(null);
  const payloadRef = useRef<RefundCreateInput | null>(null);

  const action = useIdempotentAction(`refund:create:${order.id}`, (idempotencyKey) => {
    if (!payloadRef.current) throw new Error('missing refund request payload');
    return refundsApi.createRefundRequest(order.id, payloadRef.current, idempotencyKey);
  });

  const effectiveSelectedIds = refundType === 'REFUND_ONLY' ? allIds : selectedIds;

  const toggleItem = (orderItemId: string, checked: boolean) => {
    setSelectedIds((current) => {
      if (checked) return Array.from(new Set([...current, orderItemId]));
      return current.filter((id) => id !== orderItemId);
    });
  };

  const submit = async () => {
    if (action.pending) return;
    if (allIds.length === 0) {
      setValidationError('后端未返回可退明细，暂不能提交退款申请');
      return;
    }
    if (effectiveSelectedIds.length === 0) {
      setValidationError('请至少选择一件退款商品');
      return;
    }
    if (!reasonCode) {
      setValidationError('请选择退款原因');
      return;
    }
    const trimmedReasonText = reasonText.trim();
    if (trimmedReasonText.length > REFUND_REASON_TEXT_MAX_LENGTH) {
      setValidationError(`补充说明不能超过 ${REFUND_REASON_TEXT_MAX_LENGTH} 个字符`);
      return;
    }
    setValidationError(null);
    payloadRef.current = {
      refund_type: refundType,
      items: effectiveSelectedIds.map((orderItemId) => ({ order_item_id: orderItemId })),
      reason_code: reasonCode,
      ...(trimmedReasonText ? { reason_text: trimmedReasonText } : {}),
    };
    const result = await action.run();
    if (result) await onSuccess(result);
  };

  return (
    <Modal
      open
      title="申请退款"
      onCancel={action.pending ? undefined : onClose}
      destroyOnHidden
      data-testid="refund-request-modal"
      width={620}
      footer={
        <Space>
          <Button onClick={onClose} disabled={action.pending}>
            取消
          </Button>
          <Button
            type="primary"
            loading={action.pending}
            disabled={action.pending}
            data-testid="refund-request-submit"
            onClick={() => void submit()}
          >
            提交退款申请
          </Button>
        </Space>
      }
    >
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <Typography.Paragraph style={{ marginBottom: 0 }}>
          退款金额由后端按订单实付金额计算，前端不修改金额；提交后将生成退款申请并进入审批流程，最终状态以后端刷新结果为准。
        </Typography.Paragraph>
        <Alert
          type="info"
          showIcon
          message={`当前可退金额上限：${formatPriceCents(order.refundable_cents ?? 0)}`}
          description={
            order.refund_window_ends_at
              ? `退货申请截止时间：${formatDateTime(order.refund_window_ends_at)}`
              : undefined
          }
        />
        {validationError ? (
          <Alert
            type="warning"
            showIcon
            message={validationError}
            data-testid="refund-request-validation-error"
          />
        ) : null}
        {action.error ? (
          <Alert
            type="error"
            showIcon
            message="退款申请提交失败"
            description={errorMessage(action.error)}
            data-testid="refund-request-error"
          />
        ) : null}

        <div>
          <Typography.Text strong>退款类型（必填）</Typography.Text>
          <Select
            aria-label="退款类型"
            data-testid="refund-type-select"
            value={refundType}
            options={REFUND_REQUEST_TYPE_OPTIONS}
            disabled={action.pending}
            onChange={(value: 'REFUND_ONLY' | 'RETURN_REFUND') => setRefundType(value)}
            style={{ width: '100%', marginTop: 8 }}
          />
          <Typography.Text type="secondary" style={{ display: 'block', marginTop: 4 }}>
            已选择：{refundTypeLabel(refundType)}
          </Typography.Text>
        </div>

        <div>
          <Typography.Text strong>退款商品（必填）</Typography.Text>
          <Typography.Text type="secondary" style={{ display: 'block', marginTop: 4 }}>
            {refundType === 'REFUND_ONLY'
              ? '仅退款必须包含全部可退订单明细。'
              : '请选择需要退货退款的商品明细。'}
          </Typography.Text>
          {refundableItems.length === 0 ? (
            <Alert
              type="warning"
              showIcon
              style={{ marginTop: 8 }}
              message="后端未返回可退明细，暂不能选择退款商品。"
            />
          ) : (
            <Space direction="vertical" size="small" style={{ width: '100%', marginTop: 8 }}>
              {refundableItems.map((refundable) => {
                const orderItem = orderItems.find((item) => item.id === refundable.order_item_id);
                const checked = effectiveSelectedIds.includes(refundable.order_item_id);
                return (
                  <div
                    key={refundable.order_item_id}
                    data-testid={`refund-item-${refundable.order_item_id}`}
                    style={{ padding: '8px 10px', border: '1px solid #f0f0f0', borderRadius: 6 }}
                  >
                    <Space direction="vertical" size={4} style={{ width: '100%' }}>
                      <Space wrap>
                        <Checkbox
                          aria-label={`选择商品 ${refundable.order_item_id}`}
                          checked={checked}
                          disabled={action.pending || refundType === 'REFUND_ONLY'}
                          onChange={(event) =>
                            toggleItem(refundable.order_item_id, event.target.checked)
                          }
                        >
                          {orderItem?.title_snapshot || `订单明细 ${refundable.order_item_id}`}
                        </Checkbox>
                        <Tag color="blue">
                          可退：{formatPriceCents(refundable.refundable_cents)}
                        </Tag>
                        {refundable.quantity != null ? (
                          <Tag>数量：{refundable.quantity}</Tag>
                        ) : null}
                      </Space>
                      {orderItem ? (
                        <Space wrap>
                          {formatSkuSpecs(orderItem.spec_snapshot_json).map((spec) => (
                            <Tag key={spec.label}>
                              {spec.label}：{spec.value}
                            </Tag>
                          ))}
                        </Space>
                      ) : null}
                    </Space>
                  </div>
                );
              })}
            </Space>
          )}
        </div>

        <div>
          <Typography.Text strong>退款原因（必填）</Typography.Text>
          <Select
            aria-label="退款原因"
            data-testid="refund-reason-select"
            placeholder="请选择退款原因"
            value={reasonCode}
            options={REFUND_REASON_OPTIONS}
            disabled={action.pending}
            onChange={(value: RefundReasonCode) => setReasonCode(value)}
            style={{ width: '100%', marginTop: 8 }}
          />
          {reasonCode ? (
            <Typography.Text type="secondary" style={{ display: 'block', marginTop: 4 }}>
              已选择：{refundReasonLabel(reasonCode)}
            </Typography.Text>
          ) : null}
        </div>

        <div>
          <Typography.Text strong>
            补充说明（可选，最多 {REFUND_REASON_TEXT_MAX_LENGTH} 字）
          </Typography.Text>
          <Input.TextArea
            aria-label="退款补充说明"
            data-testid="refund-reason-text"
            placeholder="请补充退款原因说明"
            value={reasonText}
            maxLength={REFUND_REASON_TEXT_MAX_LENGTH}
            showCount
            autoSize={{ minRows: 3, maxRows: 6 }}
            disabled={action.pending}
            onChange={(event) => setReasonText(event.target.value)}
            style={{ marginTop: 8 }}
          />
        </div>
      </Space>
    </Modal>
  );
}
