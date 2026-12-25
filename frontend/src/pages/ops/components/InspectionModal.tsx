import { useRef, useState } from 'react';
import { Alert, Button, Input, Modal, Radio, Space, Typography } from 'antd';
import { errorMessage } from '@/api/errors';
import { refundsApi } from '@/api/refunds';
import type { InspectionRequest, InspectionResult, Refund } from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import {
  INSPECTION_NOTES_MAX_LENGTH,
  buildInspectionRequest,
} from '@/pages/consumer/refundUtils';

export interface InspectionModalProps {
  refundId: string;
  onClose: () => void;
  onSuccess: (refund: Refund) => void | Promise<void>;
  onError?: (error: unknown) => void;
}

export function InspectionModal({
  refundId,
  onClose,
  onSuccess,
  onError,
}: InspectionModalProps) {
  const [result, setResult] = useState<InspectionResult>('PASS');
  const [notes, setNotes] = useState('');
  const [evidenceText, setEvidenceText] = useState('');
  const [validationError, setValidationError] = useState<string | null>(null);
  const payloadRef = useRef<InspectionRequest | null>(null);
  const caughtRef = useRef<unknown>(null);

  const action = useIdempotentAction(`ops:refund:inspection:${refundId}`, async (key) => {
    if (!payloadRef.current) throw new Error('missing inspection payload');
    try {
      return await refundsApi.inspectOpsReturn(refundId, payloadRef.current, key);
    } catch (caught) {
      caughtRef.current = caught;
      throw caught;
    }
  });

  const submit = async () => {
    if (action.pending) return;
    const built = buildInspectionRequest(result, notes, evidenceText);
    if (built.error || !built.body) {
      setValidationError(built.error ?? '请检查质检结果');
      return;
    }
    setValidationError(null);
    payloadRef.current = built.body;
    caughtRef.current = null;
    const response = await action.run();
    if (response) {
      await onSuccess(response);
    } else if (caughtRef.current) {
      onError?.(caughtRef.current);
    }
  };

  return (
    <Modal
      open
      title="提交质检结果"
      onCancel={action.pending ? undefined : onClose}
      destroyOnHidden
      data-testid="inspection-modal"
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
            data-testid="inspection-submit"
            onClick={() => void submit()}
          >
            提交质检结果
          </Button>
        </Space>
      }
    >
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <Typography.Paragraph style={{ marginBottom: 0 }}>
          仅退款与退货单均处于质检中时可提交；质检通过后进入退款处理，质检失败后退款与退货单结束。结果以提交后后端刷新为准。
        </Typography.Paragraph>
        {validationError ? (
          <Alert
            type="warning"
            showIcon
            message={validationError}
            data-testid="inspection-validation-error"
          />
        ) : null}
        {action.error ? (
          <Alert
            type="error"
            showIcon
            message="质检结果提交失败"
            description={errorMessage(action.error)}
            data-testid="inspection-error"
          />
        ) : null}
        <div>
          <Typography.Text strong>质检结果（必填）</Typography.Text>
          <div style={{ marginTop: 8 }}>
            <Radio.Group
              aria-label="质检结果"
              data-testid="inspection-result"
              value={result}
              disabled={action.pending}
              onChange={(event) => setResult(event.target.value as InspectionResult)}
            >
              <Radio value="PASS">质检通过</Radio>
              <Radio value="FAIL">质检不通过</Radio>
            </Radio.Group>
          </div>
        </div>
        <div>
          <Typography.Text strong>
            质检备注（必填，最多 {INSPECTION_NOTES_MAX_LENGTH} 字）
          </Typography.Text>
          <Input.TextArea
            aria-label="质检备注"
            data-testid="inspection-notes"
            placeholder="请填写质检过程与结论说明"
            value={notes}
            maxLength={INSPECTION_NOTES_MAX_LENGTH}
            showCount
            autoSize={{ minRows: 3, maxRows: 6 }}
            disabled={action.pending}
            onChange={(event) => setNotes(event.target.value)}
            style={{ marginTop: 8 }}
          />
        </div>
        <div>
          <Typography.Text strong>质检证据（可选，JSON 对象）</Typography.Text>
          <Input.TextArea
            aria-label="质检证据"
            data-testid="inspection-evidence"
            placeholder='可选，例如 {"photos":["/seed/placeholders/digital_phone.svg"]}'
            value={evidenceText}
            autoSize={{ minRows: 2, maxRows: 5 }}
            disabled={action.pending}
            onChange={(event) => setEvidenceText(event.target.value)}
            style={{ marginTop: 8 }}
          />
          <Typography.Text type="secondary" style={{ display: 'block', marginTop: 4 }}>
            仅提交脱敏 JSON 对象，请勿填写密钥、签名或敏感凭据。
          </Typography.Text>
        </div>
      </Space>
    </Modal>
  );
}
