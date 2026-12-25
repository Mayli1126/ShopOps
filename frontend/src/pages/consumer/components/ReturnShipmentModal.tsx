import { useRef, useState } from 'react';
import { Alert, Button, Input, Modal, Space, Typography } from 'antd';
import { errorMessage } from '@/api/errors';
import { refundsApi } from '@/api/refunds';
import type { ReturnOrder } from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { RETURN_TRACKING_NO_MAX_LENGTH } from '../refundUtils';

export interface ReturnShipmentModalProps {
  refundId: string;
  onClose: () => void;
  onSuccess: (returnOrder: ReturnOrder) => void | Promise<void>;
}

export function ReturnShipmentModal({
  refundId,
  onClose,
  onSuccess,
}: ReturnShipmentModalProps) {
  const [trackingNo, setTrackingNo] = useState('');
  const [validationError, setValidationError] = useState<string | null>(null);
  const payloadRef = useRef<{ tracking_no: string } | null>(null);

  const action = useIdempotentAction(`refund:return-shipment:${refundId}`, (idempotencyKey) => {
    if (!payloadRef.current) throw new Error('missing return shipment payload');
    return refundsApi.submitReturnShipment(refundId, payloadRef.current, idempotencyKey);
  });

  const submit = async () => {
    if (action.pending) return;
    const trimmed = trackingNo.trim();
    if (!trimmed) {
      setValidationError('请填写退货物流单号');
      return;
    }
    if (trimmed.length > RETURN_TRACKING_NO_MAX_LENGTH) {
      setValidationError(`退货物流单号不能超过 ${RETURN_TRACKING_NO_MAX_LENGTH} 个字符`);
      return;
    }
    setValidationError(null);
    payloadRef.current = { tracking_no: trimmed };
    const result = await action.run();
    if (result) await onSuccess(result);
  };

  return (
    <Modal
      open
      title="提交退货物流"
      onCancel={action.pending ? undefined : onClose}
      destroyOnHidden
      data-testid="return-shipment-modal"
      footer={
        <Space>
          <Button onClick={onClose} disabled={action.pending}>
            取消
          </Button>
          <Button
            type="primary"
            loading={action.pending}
            disabled={action.pending}
            data-testid="return-shipment-submit"
            onClick={() => void submit()}
          >
            提交退货物流
          </Button>
        </Space>
      }
    >
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <Typography.Paragraph style={{ marginBottom: 0 }}>
          提交后退货单进入运输中，最终状态以后端刷新结果为准。
        </Typography.Paragraph>
        {validationError ? (
          <Alert
            type="warning"
            showIcon
            message={validationError}
            data-testid="return-shipment-validation-error"
          />
        ) : null}
        {action.error ? (
          <Alert
            type="error"
            showIcon
            message="提交退货物流失败"
            description={errorMessage(action.error)}
            data-testid="return-shipment-error"
          />
        ) : null}
        <div>
          <Typography.Text strong>
            退货物流单号（必填，最多 {RETURN_TRACKING_NO_MAX_LENGTH} 字）
          </Typography.Text>
          <Input
            aria-label="退货物流单号"
            data-testid="return-tracking-no"
            placeholder="请输入退货物流单号"
            value={trackingNo}
            maxLength={RETURN_TRACKING_NO_MAX_LENGTH}
            disabled={action.pending}
            onChange={(event) => setTrackingNo(event.target.value)}
            style={{ marginTop: 8 }}
          />
        </div>
      </Space>
    </Modal>
  );
}
