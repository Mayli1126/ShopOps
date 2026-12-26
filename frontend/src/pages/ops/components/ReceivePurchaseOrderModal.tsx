import { useRef, useState } from 'react';
import { Alert, Button, Input, Modal, Space, Tag, Typography } from 'antd';
import { errorMessage } from '@/api/errors';
import {
  opsInventoryApi,
  type PurchaseOrderReceiptInput,
} from '@/api/opsInventory';
import type { PurchaseOrder } from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import {
  PURCHASE_RECEIPT_NOTE_MAX_LENGTH,
  parsePositiveInt,
  purchaseOrderStatusLabel,
  remainingReceiptQuantity,
} from '../opsInventoryUtils';

export interface ReceivePurchaseOrderModalProps {
  order: PurchaseOrder;
  onClose: () => void;
  onSuccess: (order: PurchaseOrder) => void | Promise<void>;
}

export function ReceivePurchaseOrderModal({
  order,
  onClose,
  onSuccess,
}: ReceivePurchaseOrderModalProps) {
  const remaining = remainingReceiptQuantity(order);
  const [quantityText, setQuantityText] = useState('');
  const [note, setNote] = useState('');
  const [validationError, setValidationError] = useState<string | null>(null);
  const payloadRef = useRef<PurchaseOrderReceiptInput | null>(null);

  const action = useIdempotentAction(`ops:purchase-order:receipt:${order.id}`, (key) => {
    if (!payloadRef.current) throw new Error('missing purchase order receipt payload');
    return opsInventoryApi.receivePurchaseOrder(order.id, payloadRef.current, key);
  });

  const submit = async () => {
    if (action.pending) return;
    if (remaining <= 0) {
      setValidationError('该采购单无剩余未到数量');
      return;
    }
    const quantity = parsePositiveInt(quantityText);
    if (quantity === null || quantity < 1 || quantity > remaining) {
      setValidationError(`到货数量必须是 1 到 ${remaining} 的整数`);
      return;
    }
    const trimmedNote = note.trim();
    if (trimmedNote.length > PURCHASE_RECEIPT_NOTE_MAX_LENGTH) {
      setValidationError(`备注不能超过 ${PURCHASE_RECEIPT_NOTE_MAX_LENGTH} 个字符`);
      return;
    }
    setValidationError(null);
    payloadRef.current = {
      quantity,
      ...(trimmedNote ? { note: trimmedNote } : {}),
    };
    const result = await action.run();
    if (result) await onSuccess(result);
  };

  return (
    <Modal
      open
      title="采购到货确认"
      onCancel={action.pending ? undefined : onClose}
      destroyOnHidden
      data-testid="receive-purchase-order-modal"
      footer={
        <Space>
          <Button onClick={onClose} disabled={action.pending}>
            取消
          </Button>
          <Button
            type="primary"
            loading={action.pending}
            disabled={action.pending || remaining <= 0}
            data-testid="receipt-submit"
            onClick={() => void submit()}
          >
            确认到货
          </Button>
        </Space>
      }
    >
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <Alert
          type="info"
          showIcon
          message="到货确认将按本次数量增加对应 SKU 现有库存并写入采购入库流水；提交带 Idempotency-Key，同 key 重放不会重复加库存。"
        />
        <Space wrap size="middle">
          <Typography.Text strong>采购单：{order.id}</Typography.Text>
          <Tag>{purchaseOrderStatusLabel(order.status)}</Tag>
          <Typography.Text>
            SKU：{order.sku_code || order.sku_id}
          </Typography.Text>
        </Space>
        <Space wrap size="middle">
          <Typography.Text>采购数量：{order.quantity}</Typography.Text>
          <Typography.Text>已收数量：{order.received_quantity ?? 0}</Typography.Text>
          <Typography.Text data-testid="receipt-remaining">剩余未到：{remaining}</Typography.Text>
        </Space>
        {validationError ? (
          <Alert
            type="warning"
            showIcon
            message={validationError}
            data-testid="receipt-validation-error"
          />
        ) : null}
        {action.error ? (
          <Alert
            type="error"
            showIcon
            message="到货确认失败"
            description={errorMessage(action.error)}
            data-testid="receipt-error"
          />
        ) : null}
        <div>
          <Typography.Text strong>本次到货数量（必填，1..{remaining}）</Typography.Text>
          <Input
            aria-label="到货数量"
            data-testid="receipt-quantity"
            placeholder={`请输入 1-${remaining} 的整数`}
            value={quantityText}
            disabled={action.pending || remaining <= 0}
            onChange={(event) => setQuantityText(event.target.value)}
            style={{ marginTop: 4 }}
          />
        </div>
        <div>
          <Typography.Text strong>
            备注（可选，最多 {PURCHASE_RECEIPT_NOTE_MAX_LENGTH} 字）
          </Typography.Text>
          <Input.TextArea
            aria-label="到货备注"
            data-testid="receipt-note"
            placeholder="可填写批次、质检或差异说明"
            value={note}
            maxLength={PURCHASE_RECEIPT_NOTE_MAX_LENGTH}
            showCount
            autoSize={{ minRows: 3, maxRows: 6 }}
            disabled={action.pending}
            onChange={(event) => setNote(event.target.value)}
            style={{ marginTop: 4 }}
          />
        </div>
      </Space>
    </Modal>
  );
}
