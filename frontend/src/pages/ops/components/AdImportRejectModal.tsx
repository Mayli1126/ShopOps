import { useRef, useState } from 'react';
import { Alert, Button, Input, Modal, Space, Typography } from 'antd';
import { adsApi, type AdImportBatchWithApproval } from '@/api/ads';
import { errorMessage } from '@/api/errors';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { IMPORT_REJECT_REASON_MAX_LENGTH } from '../adsUtils';

export interface AdImportRejectModalProps {
  batch: AdImportBatchWithApproval;
  onClose: () => void;
  onSuccess: (batch: AdImportBatchWithApproval) => void | Promise<void>;
}

export function AdImportRejectModal({ batch, onClose, onSuccess }: AdImportRejectModalProps) {
  const [reason, setReason] = useState('');
  const [validationError, setValidationError] = useState<string | null>(null);
  const payloadRef = useRef<{ reason: string } | null>(null);

  const action = useIdempotentAction(`ops:ad:import:reject:${batch.id}`, (key) => {
    if (!payloadRef.current) throw new Error('missing reject payload');
    return adsApi.rejectImport(batch.id, payloadRef.current, key);
  });

  const submit = async () => {
    if (action.pending) return;
    const trimmed = reason.trim();
    if (!trimmed) {
      setValidationError('请填写拒绝原因');
      return;
    }
    if (trimmed.length > IMPORT_REJECT_REASON_MAX_LENGTH) {
      setValidationError(`拒绝原因不能超过 ${IMPORT_REJECT_REASON_MAX_LENGTH} 个字符`);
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
      title="拒绝导入批次"
      onCancel={action.pending ? undefined : onClose}
      destroyOnHidden
      data-testid="ad-import-reject-modal"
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
            data-testid="ad-import-reject-submit"
            onClick={() => void submit()}
          >
            确认拒绝
          </Button>
        </Space>
      }
    >
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <Typography.Paragraph style={{ marginBottom: 0 }}>
          仅 READY / CONFIRM_PENDING 批次可拒绝；拒绝后状态变为 REJECTED 并写审计。
        </Typography.Paragraph>
        <Typography.Text type="secondary">
          批次：{batch.id}（{batch.file_name || '未命名文件'}）
        </Typography.Text>
        {validationError ? (
          <Alert
            type="warning"
            showIcon
            message={validationError}
            data-testid="ad-import-reject-validation-error"
          />
        ) : null}
        {action.error ? (
          <Alert
            type="error"
            showIcon
            message="拒绝导入批次失败"
            description={errorMessage(action.error)}
            data-testid="ad-import-reject-error"
          />
        ) : null}
        <div>
          <Typography.Text strong>
            拒绝原因（必填，最多 {IMPORT_REJECT_REASON_MAX_LENGTH} 字）
          </Typography.Text>
          <Input.TextArea
            aria-label="拒绝原因"
            data-testid="ad-import-reject-reason"
            placeholder="请填写拒绝原因"
            value={reason}
            maxLength={IMPORT_REJECT_REASON_MAX_LENGTH}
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
