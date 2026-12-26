import { useRef, useState } from 'react';
import { Alert, Button, Input, Modal, Space, Typography } from 'antd';
import { errorMessage } from '@/api/errors';
import type { AnomalyTicket } from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { ANOMALY_REASON_MAX_LENGTH } from '../anomalyUtils';

export interface AnomalyReasonModalProps {
  scopeKey: string;
  title: string;
  description: string;
  submitLabel: string;
  onSubmit: (reason: string, idempotencyKey: string) => Promise<AnomalyTicket>;
  onClose: () => void;
  onSuccess: (ticket: AnomalyTicket) => void | Promise<void>;
}

export function AnomalyReasonModal({
  scopeKey,
  title,
  description,
  submitLabel,
  onSubmit,
  onClose,
  onSuccess,
}: AnomalyReasonModalProps) {
  const [reason, setReason] = useState('');
  const [validationError, setValidationError] = useState<string | null>(null);
  const payloadRef = useRef<{ reason: string } | null>(null);

  const action = useIdempotentAction(scopeKey, (key) => {
    if (!payloadRef.current) throw new Error('missing anomaly reason payload');
    return onSubmit(payloadRef.current.reason, key);
  });

  const submit = async () => {
    if (action.pending) return;
    const trimmed = reason.trim();
    if (!trimmed) {
      setValidationError('请填写原因');
      return;
    }
    if (trimmed.length > ANOMALY_REASON_MAX_LENGTH) {
      setValidationError(`原因不能超过 ${ANOMALY_REASON_MAX_LENGTH} 个字符`);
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
      title={title}
      onCancel={action.pending ? undefined : onClose}
      destroyOnHidden
      data-testid="anomaly-reason-modal"
      footer={
        <Space>
          <Button onClick={onClose} disabled={action.pending}>
            取消
          </Button>
          <Button
            type="primary"
            danger={title.includes('关闭')}
            loading={action.pending}
            disabled={action.pending}
            data-testid="anomaly-reason-submit"
            onClick={() => void submit()}
          >
            {submitLabel}
          </Button>
        </Space>
      }
    >
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <Typography.Paragraph style={{ marginBottom: 0 }}>{description}</Typography.Paragraph>
        {validationError ? (
          <Alert
            type="warning"
            showIcon
            message={validationError}
            data-testid="anomaly-reason-validation-error"
          />
        ) : null}
        {action.error ? (
          <Alert
            type="error"
            showIcon
            message={`${title}失败`}
            description={errorMessage(action.error)}
            data-testid="anomaly-reason-error"
          />
        ) : null}
        <div>
          <Typography.Text strong>
            原因（必填，最多 {ANOMALY_REASON_MAX_LENGTH} 字）
          </Typography.Text>
          <Input.TextArea
            aria-label="原因"
            data-testid="anomaly-reason-input"
            placeholder="请填写原因"
            value={reason}
            maxLength={ANOMALY_REASON_MAX_LENGTH}
            showCount
            autoSize={{ minRows: 3, maxRows: 6 }}
            disabled={action.pending}
            onChange={(event) => setReason(event.target.value)}
            style={{ marginTop: 6 }}
          />
        </div>
      </Space>
    </Modal>
  );
}
