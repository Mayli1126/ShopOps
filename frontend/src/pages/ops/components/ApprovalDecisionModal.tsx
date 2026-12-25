import { useRef, useState } from 'react';
import { Alert, Button, Input, Modal, Space, Typography } from 'antd';
import { approvalsApi } from '@/api/approvals';
import { errorMessage } from '@/api/errors';
import type { ApprovalDecisionResponse } from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';

export type ApprovalDecisionAction = 'approve' | 'confirm' | 'reject' | 'request-revision' | 'cancel';

export interface ApprovalDecisionModalProps {
  approvalId: string;
  action: ApprovalDecisionAction;
  onClose: () => void;
  onSuccess: (result: ApprovalDecisionResponse) => void | Promise<void>;
  onError?: (error: unknown) => void;
}

const MAX_TEXT_LENGTH = 1024;

const ACTION_META: Record<
  ApprovalDecisionAction,
  { title: string; submitText: string; requiresReason: boolean; placeholder: string; description: string }
> = {
  approve: {
    title: '批准审批',
    submitText: '确认批准',
    requiresReason: false,
    placeholder: '可选：填写批准备注',
    description: '确认批准该高风险申请？批准后将由后端执行器处理，结果以刷新后的详情为准。',
  },
  confirm: {
    title: '确认操作',
    submitText: '确认',
    requiresReason: false,
    placeholder: '可选：填写确认备注',
    description: '确认执行该操作？确认后将由后端执行器处理，结果以刷新后的详情为准。',
  },
  reject: {
    title: '拒绝申请',
    submitText: '确认拒绝',
    requiresReason: true,
    placeholder: '请填写拒绝原因（必填，最多 1024 字）',
    description: '拒绝后当前审批将终止，请填写明确原因。',
  },
  'request-revision': {
    title: '要求修改',
    submitText: '提交修改要求',
    requiresReason: true,
    placeholder: '请填写修改原因（必填，最多 1024 字）',
    description: '要求修改将终止当前审批，请填写明确原因。',
  },
  cancel: {
    title: '取消申请',
    submitText: '确认取消',
    requiresReason: false,
    placeholder: '可选：填写取消原因（最多 1024 字）',
    description: '确认取消该审批/确认单？执行中的审批可能被后端拒绝取消。',
  },
};

export function ApprovalDecisionModal({
  approvalId,
  action,
  onClose,
  onSuccess,
  onError,
}: ApprovalDecisionModalProps) {
  const meta = ACTION_META[action];
  const [text, setText] = useState('');
  const [validationError, setValidationError] = useState<string | null>(null);
  const payloadRef = useRef<{ comment?: string; reason?: string }>({});
  const caughtRef = useRef<unknown>(null);

  const decision = useIdempotentAction<ApprovalDecisionResponse>(
    `approval:${action}:${approvalId}`,
    async (idempotencyKey) => {
      const payload = payloadRef.current;
      try {
        switch (action) {
          case 'approve':
            return await approvalsApi.approve(approvalId, payload, idempotencyKey);
          case 'confirm':
            return await approvalsApi.confirm(approvalId, payload, idempotencyKey);
          case 'reject':
            return await approvalsApi.reject(approvalId, { reason: payload.reason ?? '' }, idempotencyKey);
          case 'request-revision':
            return await approvalsApi.requestRevision(approvalId, { reason: payload.reason ?? '' }, idempotencyKey);
          case 'cancel':
            return await approvalsApi.cancel(approvalId, payload, idempotencyKey);
          default:
            throw new Error('unsupported approval action');
        }
      } catch (caught) {
        caughtRef.current = caught;
        throw caught;
      }
    },
  );

  const submit = async () => {
    const trimmed = text.trim();
    if (meta.requiresReason && !trimmed) {
      setValidationError('请填写原因');
      return;
    }
    if (trimmed.length > MAX_TEXT_LENGTH) {
      setValidationError(meta.requiresReason ? '原因不能超过 1024 个字符' : '备注不能超过 1024 个字符');
      return;
    }
    setValidationError(null);
    payloadRef.current = meta.requiresReason
      ? { reason: trimmed }
      : trimmed
        ? action === 'cancel'
          ? { reason: trimmed }
          : { comment: trimmed }
        : {};
    caughtRef.current = null;
    const result = await decision.run();
    if (result) {
      await onSuccess(result);
    } else if (caughtRef.current) {
      onError?.(caughtRef.current);
    }
  };

  return (
    <Modal
      open
      title={meta.title}
      onCancel={decision.pending ? undefined : onClose}
      destroyOnHidden
      data-testid="approval-decision-modal"
      footer={
        <Space>
          <Button onClick={onClose} disabled={decision.pending}>
            取消
          </Button>
          <Button
            type="primary"
            danger={action === 'reject' || action === 'request-revision'}
            loading={decision.pending}
            disabled={decision.pending}
            data-testid="approval-decision-submit"
            onClick={() => void submit()}
          >
            {meta.submitText}
          </Button>
        </Space>
      }
    >
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <Typography.Paragraph>{meta.description}</Typography.Paragraph>
        {validationError ? (
          <Alert type="warning" showIcon message={validationError} data-testid="approval-decision-validation" />
        ) : null}
        {decision.error ? (
          <Alert
            type="error"
            showIcon
            data-testid="approval-decision-error"
            message="操作失败"
            description={errorMessage(decision.error)}
          />
        ) : null}
        <Input.TextArea
          aria-label={meta.requiresReason ? '原因' : '备注'}
          data-testid="approval-decision-input"
          placeholder={meta.placeholder}
          value={text}
          disabled={decision.pending}
          autoSize={{ minRows: 3, maxRows: 6 }}
          onChange={(event) => setText(event.target.value)}
        />
      </Space>
    </Modal>
  );
}
