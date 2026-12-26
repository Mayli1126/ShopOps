import { useRef, useState } from 'react';
import { Alert, Button, Input, Modal, Select, Space, Typography } from 'antd';
import { errorMessage } from '@/api/errors';
import { consumerSupportApi, type SupportTicketCreateInput } from '@/api/support';
import type { SupportIntent, SupportTicket } from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import {
  SUPPORT_CONTENT_MAX_LENGTH,
  SUPPORT_INTENTS,
  SUPPORT_INTENT_LABELS,
  isSupportUuid,
  validateSupportContent,
} from '@/pages/ops/supportUtils';

export interface SupportCreateModalProps {
  onClose: () => void;
  onSuccess: (ticket: SupportTicket) => void | Promise<void>;
}

const INTENT_OPTIONS = SUPPORT_INTENTS.map((intent) => ({
  value: intent,
  label: SUPPORT_INTENT_LABELS[intent],
}));

export function SupportCreateModal({ onClose, onSuccess }: SupportCreateModalProps) {
  const [orderId, setOrderId] = useState('');
  const [intent, setIntent] = useState<SupportIntent | undefined>(undefined);
  const [content, setContent] = useState('');
  const [validationError, setValidationError] = useState<string | null>(null);
  const payloadRef = useRef<SupportTicketCreateInput | null>(null);

  const action = useIdempotentAction('support:create', (key) => {
    if (!payloadRef.current) throw new Error('missing support ticket payload');
    return consumerSupportApi.create(payloadRef.current, key);
  });

  const submit = async () => {
    if (action.pending) return;
    const trimmedOrderId = orderId.trim();
    if (trimmedOrderId && !isSupportUuid(trimmedOrderId)) {
      setValidationError('订单 ID 必须是合法的 UUID');
      return;
    }
    const validated = validateSupportContent(content, '请输入工单内容');
    if (validated.error || !validated.value) {
      setValidationError(validated.error ?? '请输入工单内容');
      return;
    }
    setValidationError(null);
    payloadRef.current = {
      content: validated.value,
      ...(trimmedOrderId ? { order_id: trimmedOrderId } : {}),
      ...(intent ? { intent } : {}),
    };
    const result = await action.run();
    if (result) await onSuccess(result);
  };

  return (
    <Modal
      open
      title="创建客服工单"
      onCancel={action.pending ? undefined : onClose}
      destroyOnHidden
      width={620}
      data-testid="support-create-modal"
      footer={
        <Space>
          <Button onClick={onClose} disabled={action.pending}>
            取消
          </Button>
          <Button
            type="primary"
            loading={action.pending}
            disabled={action.pending}
            data-testid="support-create-submit"
            onClick={() => void submit()}
          >
            提交工单
          </Button>
        </Space>
      }
    >
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
          工单创建后状态为 OPEN，客服/Agent 回复后可继续在详情页补充消息；已关闭工单不能继续追加。
        </Typography.Paragraph>
        {validationError ? (
          <Alert
            type="warning"
            showIcon
            message={validationError}
            data-testid="support-create-validation-error"
          />
        ) : null}
        {action.error ? (
          <Alert
            type="error"
            showIcon
            message="创建工单失败"
            description={errorMessage(action.error)}
            data-testid="support-create-error"
          />
        ) : null}
        <div>
          <Typography.Text strong>关联订单 ID（可选，UUID）</Typography.Text>
          <Input
            aria-label="关联订单 ID"
            data-testid="support-create-order-id"
            placeholder="可选，仅可填写本人订单"
            value={orderId}
            disabled={action.pending}
            onChange={(event) => setOrderId(event.target.value)}
            style={{ marginTop: 4 }}
          />
        </div>
        <div>
          <Typography.Text strong>问题类型（可选）</Typography.Text>
          <Select
            aria-label="问题类型"
            data-testid="support-create-intent"
            placeholder="请选择问题类型"
            value={intent}
            options={INTENT_OPTIONS}
            allowClear
            disabled={action.pending}
            onChange={(value: SupportIntent | undefined) => setIntent(value)}
            style={{ width: '100%', marginTop: 4 }}
          />
        </div>
        <div>
          <Typography.Text strong>
            工单内容（必填，最多 {SUPPORT_CONTENT_MAX_LENGTH} 字）
          </Typography.Text>
          <Input.TextArea
            aria-label="工单内容"
            data-testid="support-create-content"
            placeholder="请描述遇到的问题"
            value={content}
            maxLength={SUPPORT_CONTENT_MAX_LENGTH}
            showCount
            autoSize={{ minRows: 4, maxRows: 8 }}
            disabled={action.pending}
            onChange={(event) => setContent(event.target.value)}
            style={{ marginTop: 4 }}
          />
        </div>
      </Space>
    </Modal>
  );
}
