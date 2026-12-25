import { useRef, useState } from 'react';
import { Alert, Button, Input, Modal, Space, Typography } from 'antd';
import { errorMessage } from '@/api/errors';
import { opsOrdersApi } from '@/api/opsOrders';
import type { Logistics } from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';

export interface ShipOrderModalProps {
  orderId: string;
  onClose: () => void;
  onSuccess: (logistics: Logistics) => void | Promise<void>;
  onError?: (error: unknown) => void;
}

const CARRIER_MAX_LENGTH = 64;

export function ShipOrderModal({ orderId, onClose, onSuccess, onError }: ShipOrderModalProps) {
  const [carrier, setCarrier] = useState('');
  const [validationError, setValidationError] = useState<string | null>(null);
  const payloadRef = useRef<{ carrier?: string }>({});
  const caughtRef = useRef<unknown>(null);

  const action = useIdempotentAction(`ops:ship:${orderId}`, async (idempotencyKey) => {
    try {
      return await opsOrdersApi.ship(orderId, payloadRef.current, idempotencyKey);
    } catch (caught) {
      caughtRef.current = caught;
      throw caught;
    }
  });

  const submit = async () => {
    if (action.pending) return;
    const trimmed = carrier.trim();
    if (trimmed.length > CARRIER_MAX_LENGTH) {
      setValidationError('承运商不能超过 64 个字符');
      return;
    }
    setValidationError(null);
    payloadRef.current = trimmed ? { carrier: trimmed } : {};
    caughtRef.current = null;
    const result = await action.run();
    if (result) {
      await onSuccess(result);
    } else if (caughtRef.current) {
      onError?.(caughtRef.current);
    }
  };

  return (
    <Modal
      open
      title="订单发货"
      onCancel={action.pending ? undefined : onClose}
      destroyOnHidden
      data-testid="ship-order-modal"
      footer={
        <Space>
          <Button onClick={onClose} disabled={action.pending}>
            取消
          </Button>
          <Button
            type="primary"
            loading={action.pending}
            disabled={action.pending}
            data-testid="ship-order-submit"
            onClick={() => void submit()}
          >
            确认发货
          </Button>
        </Space>
      }
    >
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <Typography.Paragraph style={{ marginBottom: 0 }}>
          确认后将为订单创建物流单；如存在进行中退款，后端会拒绝发货。
        </Typography.Paragraph>
        {validationError ? (
          <Alert
            type="warning"
            showIcon
            message={validationError}
            data-testid="ship-order-validation"
          />
        ) : null}
        {action.error ? (
          <Alert
            type="error"
            showIcon
            message="发货失败"
            description={errorMessage(action.error)}
            data-testid="ship-order-error"
          />
        ) : null}
        <div>
          <Typography.Text strong>承运商（可选，最多 64 字）</Typography.Text>
          <Input
            aria-label="承运商"
            data-testid="ship-order-carrier"
            placeholder="留空由后端默认 MOCK"
            value={carrier}
            disabled={action.pending}
            onChange={(event) => setCarrier(event.target.value)}
            style={{ marginTop: 8 }}
          />
        </div>
      </Space>
    </Modal>
  );
}
