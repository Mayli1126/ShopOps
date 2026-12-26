import { useRef, useState } from 'react';
import { Alert, Button, Input, Modal, Space, Tag, Typography } from 'antd';
import { errorMessage } from '@/api/errors';
import { opsInventoryApi } from '@/api/opsInventory';
import type { InventoryAlert } from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import {
  ALERT_CLOSE_REASON_MAX_LENGTH,
  inventoryAlertStatusLabel,
  inventoryAlertTypeLabel,
} from '../opsInventoryUtils';

export interface AlertCloseModalProps {
  alert: InventoryAlert;
  onClose: () => void;
  onSuccess: (alert: InventoryAlert) => void | Promise<void>;
}

export function AlertCloseModal({ alert, onClose, onSuccess }: AlertCloseModalProps) {
  const [reason, setReason] = useState('');
  const [validationError, setValidationError] = useState<string | null>(null);
  const payloadRef = useRef<{ reason: string } | null>(null);

  const action = useIdempotentAction(
    `ops:inventory-alert:close:${alert.id}`,
    (key) => {
      if (!payloadRef.current) throw new Error('missing alert close payload');
      return opsInventoryApi.closeAlert(alert.id, payloadRef.current, key);
    },
  );

  const submit = async () => {
    if (action.pending) return;
    const trimmed = reason.trim();
    if (!trimmed) {
      setValidationError('请填写关闭原因');
      return;
    }
    if (trimmed.length > ALERT_CLOSE_REASON_MAX_LENGTH) {
      setValidationError(`关闭原因不能超过 ${ALERT_CLOSE_REASON_MAX_LENGTH} 个字符`);
      return;
    }
    setValidationError(null);
    payloadRef.current = { reason: trimmed };
    const result = await action.run();
    if (result) await onSuccess(result);
  };

  return (
    <Modal
      open
      title="人工关闭库存预警"
      onCancel={action.pending ? undefined : onClose}
      destroyOnHidden
      data-testid="alert-close-modal"
      footer={
        <Space>
          <Button onClick={onClose} disabled={action.pending}>
            取消
          </Button>
          <Button
            danger
            type="primary"
            loading={action.pending}
            disabled={action.pending}
            data-testid="alert-close-submit"
            onClick={() => void submit()}
          >
            确认关闭
          </Button>
        </Space>
      }
    >
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <Space wrap>
          <Typography.Text strong>预警：{inventoryAlertTypeLabel(alert.alert_type)}</Typography.Text>
          <Tag>{inventoryAlertStatusLabel(alert.status)}</Tag>
          <Typography.Text type="secondary">SKU：{alert.sku_id}</Typography.Text>
        </Space>
        <Typography.Paragraph style={{ marginBottom: 0 }}>
          仅 OPEN/ACKNOWLEDGED 状态可人工关闭；关闭后写入关闭原因，CLOSED 状态不可再操作。
        </Typography.Paragraph>
        {validationError ? (
          <Alert
            type="warning"
            showIcon
            message={validationError}
            data-testid="alert-close-validation-error"
          />
        ) : null}
        {action.error ? (
          <Alert
            type="error"
            showIcon
            message="关闭预警失败"
            description={errorMessage(action.error)}
            data-testid="alert-close-error"
          />
        ) : null}
        <div>
          <Typography.Text strong>
            关闭原因（必填，最多 {ALERT_CLOSE_REASON_MAX_LENGTH} 字）
          </Typography.Text>
          <Input.TextArea
            aria-label="关闭原因"
            data-testid="alert-close-reason"
            placeholder="请说明人工关闭原因"
            value={reason}
            maxLength={ALERT_CLOSE_REASON_MAX_LENGTH}
            showCount
            autoSize={{ minRows: 3, maxRows: 6 }}
            disabled={action.pending}
            onChange={(event) => setReason(event.target.value)}
            style={{ marginTop: 8 }}
          />
        </div>
      </Space>
    </Modal>
  );
}
