import { useRef, useState } from 'react';
import { Alert, Button, Input, Modal, Space, Tag, Typography } from 'antd';
import { errorMessage } from '@/api/errors';
import { opsSupportApi } from '@/api/support';
import type { SupportTicket } from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import {
  SUPPORT_REASON_MAX_LENGTH,
  isSupportUuid,
  supportTicketStatusLabel,
  validateSupportReason,
} from '../supportUtils';

export type SupportActionKind = 'assign' | 'transfer' | 'resolve' | 'close';

export interface SupportActionModalProps {
  kind: SupportActionKind;
  ticket: SupportTicket;
  onClose: () => void;
  onSuccess: (ticket: SupportTicket) => void | Promise<void>;
}

const TITLES: Record<SupportActionKind, string> = {
  assign: '分配/转交工单',
  transfer: '转人工/接管',
  resolve: '解决工单',
  close: '关闭工单',
};

const SUBMIT_LABELS: Record<SupportActionKind, string> = {
  assign: '确认分配',
  transfer: '确认转人工',
  resolve: '确认解决',
  close: '确认关闭',
};

export function SupportActionModal({
  kind,
  ticket,
  onClose,
  onSuccess,
}: SupportActionModalProps) {
  const [value, setValue] = useState('');
  const [validationError, setValidationError] = useState<string | null>(null);
  const payloadRef = useRef<{ assignee_id?: string; reason?: string } | null>(null);

  const action = useIdempotentAction(`ops:support:${kind}:${ticket.id}`, (key) => {
    const payload = payloadRef.current;
    if (!payload) throw new Error('missing support action payload');
    if (kind === 'assign') {
      return opsSupportApi.assign(ticket.id, { assignee_id: payload.assignee_id ?? '' }, key);
    }
    if (kind === 'transfer') {
      return opsSupportApi.transfer(ticket.id, { reason: payload.reason ?? '' }, key);
    }
    if (kind === 'resolve') {
      return opsSupportApi.resolve(
        ticket.id,
        payload.reason ? { reason: payload.reason } : {},
        key,
      );
    }
    return opsSupportApi.close(ticket.id, { reason: payload.reason ?? '' }, key);
  });

  const submit = async () => {
    if (action.pending) return;
    if (kind === 'assign') {
      const trimmed = value.trim();
      if (!trimmed) {
        setValidationError('请输入成员用户 ID');
        return;
      }
      if (!isSupportUuid(trimmed)) {
        setValidationError('成员用户 ID 必须是合法的 UUID');
        return;
      }
      setValidationError(null);
      payloadRef.current = { assignee_id: trimmed };
    } else {
      const required = kind === 'transfer' || kind === 'close';
      const validated = validateSupportReason(value, required);
      if (validated.error || validated.value === undefined) {
        setValidationError(validated.error ?? '请填写原因');
        return;
      }
      setValidationError(null);
      payloadRef.current = validated.value ? { reason: validated.value } : {};
    }
    const result = await action.run();
    if (result) await onSuccess(result);
  };

  const inputLabel =
    kind === 'assign'
      ? '成员用户 ID（必填，UUID）'
      : kind === 'resolve'
        ? `解决说明（可选，最多 ${SUPPORT_REASON_MAX_LENGTH} 字）`
        : `原因（必填，最多 ${SUPPORT_REASON_MAX_LENGTH} 字）`;

  return (
    <Modal
      open
      title={TITLES[kind]}
      onCancel={action.pending ? undefined : onClose}
      destroyOnHidden
      data-testid="support-action-modal"
      footer={
        <Space>
          <Button onClick={onClose} disabled={action.pending}>
            取消
          </Button>
          <Button
            type="primary"
            danger={kind === 'close'}
            loading={action.pending}
            disabled={action.pending}
            data-testid="support-action-submit"
            onClick={() => void submit()}
          >
            {SUBMIT_LABELS[kind]}
          </Button>
        </Space>
      }
    >
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <Space wrap>
          <Typography.Text strong>工单：{ticket.id}</Typography.Text>
          <Tag>{supportTicketStatusLabel(ticket.status)}</Tag>
        </Space>
        {kind === 'assign' ? (
          <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
            仅可分配给本店 active 成员；分配后写审计并返回最新工单。
          </Typography.Paragraph>
        ) : null}
        {kind === 'transfer' ? (
          <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
            转人工后工单状态变为 MANUAL；CLOSED 工单不可转人工。
          </Typography.Paragraph>
        ) : null}
        {kind === 'resolve' ? (
          <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
            解决说明可选；CLOSED/RESOLVED 幂等返回，最终状态以后端刷新为准。
          </Typography.Paragraph>
        ) : null}
        {kind === 'close' ? (
          <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
            关闭必须填写原因；关闭后工单进入终态 CLOSED。
          </Typography.Paragraph>
        ) : null}
        {validationError ? (
          <Alert
            type="warning"
            showIcon
            message={validationError}
            data-testid="support-action-validation-error"
          />
        ) : null}
        {action.error ? (
          <Alert
            type="error"
            showIcon
            message={`${TITLES[kind]}失败`}
            description={errorMessage(action.error)}
            data-testid="support-action-error"
          />
        ) : null}
        <div>
          <Typography.Text strong>{inputLabel}</Typography.Text>
          {kind === 'assign' ? (
            <Input
              aria-label={inputLabel}
              data-testid="support-action-input"
              placeholder="请输入成员用户 ID（UUID）"
              value={value}
              disabled={action.pending}
              onChange={(event) => setValue(event.target.value)}
              style={{ marginTop: 4 }}
            />
          ) : (
            <Input.TextArea
              aria-label={inputLabel}
              data-testid="support-action-input"
              placeholder={kind === 'resolve' ? '可选填写解决说明' : '请填写原因'}
              value={value}
              maxLength={SUPPORT_REASON_MAX_LENGTH}
              showCount
              autoSize={{ minRows: 3, maxRows: 6 }}
              disabled={action.pending}
              onChange={(event) => setValue(event.target.value)}
              style={{ marginTop: 4 }}
            />
          )}
        </div>
      </Space>
    </Modal>
  );
}
