import { useRef, useState } from 'react';
import { Alert, Button, Input, Modal, Space, Typography } from 'antd';
import { errorMessage } from '@/api/errors';
import { refundsApi } from '@/api/refunds';
import type { Refund } from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { MANUAL_CLOSE_REASON_MAX_LENGTH } from '@/pages/consumer/refundUtils';

export interface ManualCloseModalProps {
  refundId: string;
  onClose: () => void;
  onSuccess: (refund: Refund) => void | Promise<void>;
  onError?: (error: unknown) => void;
}

export function ManualCloseModal({
  refundId,
  onClose,
  onSuccess,
  onError,
}: ManualCloseModalProps) {
  const [reason, setReason] = useState('');
  const [validationError, setValidationError] = useState<string | null>(null);
  const payloadRef = useRef<{ reason: string } | null>(null);
  const caughtRef = useRef<unknown>(null);

  const action = useIdempotentAction(`ops:refund:manual-close:${refundId}`, async (key) => {
    if (!payloadRef.current) throw new Error('missing manual close payload');
    try {
      return await refundsApi.manualCloseOpsRefund(refundId, payloadRef.current, key);
    } catch (caught) {
      caughtRef.current = caught;
      throw caught;
    }
  });

  const submit = async () => {
    if (action.pending) return;
    const trimmed = reason.trim();
    if (!trimmed) {
      setValidationError('请填写手工关闭原因');
      return;
    }
    if (trimmed.length > MANUAL_CLOSE_REASON_MAX_LENGTH) {
      setValidationError(`手工关闭原因不能超过 ${MANUAL_CLOSE_REASON_MAX_LENGTH} 个字符`);
      return;
    }
    setValidationError(null);
    payloadRef.current = { reason: trimmed };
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
      title="手工关闭退款"
      onCancel={action.pending ? undefined : onClose}
      destroyOnHidden
      data-testid="manual-close-modal"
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
            data-testid="manual-close-submit"
            onClick={() => void submit()}
          >
            确认手工关闭
          </Button>
        </Space>
      }
    >
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <Typography.Paragraph style={{ marginBottom: 0 }}>
          仅退款处理中（REFUNDING）或退款失败（FAILED）可手工关闭；关闭后最终状态以后端刷新为准。
        </Typography.Paragraph>
        {validationError ? (
          <Alert
            type="warning"
            showIcon
            message={validationError}
            data-testid="manual-close-validation-error"
          />
        ) : null}
        {action.error ? (
          <Alert
            type="error"
            showIcon
            message="手工关闭失败"
            description={errorMessage(action.error)}
            data-testid="manual-close-error"
          />
        ) : null}
        <div>
          <Typography.Text strong>
            关闭原因（必填，最多 {MANUAL_CLOSE_REASON_MAX_LENGTH} 字）
          </Typography.Text>
          <Input.TextArea
            aria-label="手工关闭原因"
            data-testid="manual-close-reason"
            placeholder="请说明手工关闭退款的原因"
            value={reason}
            maxLength={MANUAL_CLOSE_REASON_MAX_LENGTH}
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
