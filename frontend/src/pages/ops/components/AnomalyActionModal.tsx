import { useRef, useState } from 'react';
import { Alert, Button, Input, Modal, Select, Space, Tag, Typography } from 'antd';
import { errorMessage } from '@/api/errors';
import { opsActionsApi, type ActionProposalInput } from '@/api/opsActions';
import {
  opsAnomaliesApi,
  type AnomalyActionInput,
  type AnomalyDirectActionType,
} from '@/api/anomalies';
import type {
  ActionProposalResponse,
  AnomalyAction,
  AnomalyTicket,
} from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { anomalyActionTypeLabel } from '../anomalyUtils';

export type AnomalyActionOutcome =
  | { mode: 'direct'; action: AnomalyAction }
  | { mode: 'proposal'; proposal: ActionProposalResponse };

export interface AnomalyActionModalProps {
  ticket: AnomalyTicket;
  mode: 'direct' | 'proposal';
  initialAction: AnomalyDirectActionType;
  onClose: () => void;
  onSuccess: (outcome: AnomalyActionOutcome) => void | Promise<void>;
}

const ACTION_OPTIONS = [
  { value: 'EXPEDITE_WAREHOUSE', label: '催仓 EXPEDITE_WAREHOUSE' },
  { value: 'CONTACT_CUSTOMER', label: '联系客户 CONTACT_CUSTOMER' },
  { value: 'MARK_ORDER_RISK', label: '标记订单风险 MARK_ORDER_RISK' },
];

const CHANNEL_OPTIONS = [
  { value: 'IN_APP', label: '站内信 IN_APP' },
  { value: 'SMS', label: '短信 SMS' },
  { value: 'EMAIL', label: '邮件 EMAIL' },
];

const RISK_OPTIONS = [
  { value: 'NONE', label: '无风险 NONE' },
  { value: 'LOW', label: '低风险 LOW' },
  { value: 'MEDIUM', label: '中风险 MEDIUM' },
  { value: 'HIGH', label: '高风险 HIGH' },
];

function truncateSummary(text: string): string {
  return text.length > 512 ? text.slice(0, 512) : text;
}

export function AnomalyActionModal({
  ticket,
  mode,
  initialAction,
  onClose,
  onSuccess,
}: AnomalyActionModalProps) {
  const [actionType, setActionType] = useState<AnomalyDirectActionType>(initialAction);
  const [reason, setReason] = useState('');
  const [content, setContent] = useState('');
  const [channel, setChannel] = useState('IN_APP');
  const [riskLevel, setRiskLevel] = useState('MEDIUM');
  const [validationError, setValidationError] = useState<string | null>(null);
  const payloadRef = useRef<{
    direct?: AnomalyActionInput;
    proposal?: ActionProposalInput;
  } | null>(null);

  const action = useIdempotentAction<AnomalyActionOutcome>(
    `ops:anomaly:action:${mode}:${ticket.id}:${actionType}`,
    async (key) => {
      if (!payloadRef.current) throw new Error('missing anomaly action payload');
      if (mode === 'direct') {
        if (!payloadRef.current.direct) throw new Error('missing direct anomaly action payload');
        const result = await opsAnomaliesApi.executeAction(
          ticket.id,
          payloadRef.current.direct,
          key,
        );
        return { mode: 'direct', action: result };
      }
      if (!payloadRef.current.proposal) throw new Error('missing anomaly proposal payload');
      const result = await opsActionsApi.createProposal(payloadRef.current.proposal, key);
      return { mode: 'proposal', proposal: result };
    },
  );

  const submit = async () => {
    if (action.pending) return;
    const orderId = ticket.order_id?.trim();
    if (!orderId) {
      setValidationError('工单缺少订单 ID，无法执行该动作');
      return;
    }
    let params: Record<string, unknown>;
    let summary = '';
    if (actionType === 'EXPEDITE_WAREHOUSE') {
      const trimmedReason = reason.trim();
      if (!trimmedReason) {
        setValidationError('请填写催仓原因');
        return;
      }
      params = { order_id: orderId, anomaly_id: ticket.id, reason: trimmedReason };
      summary = `异常催仓确认：订单 ${orderId}`;
    } else if (actionType === 'CONTACT_CUSTOMER') {
      const trimmedContent = content.trim();
      if (!trimmedContent) {
        setValidationError('请填写联系客户内容');
        return;
      }
      if (trimmedContent.length > 5000) {
        setValidationError('联系客户内容不能超过 5000 个字符');
        return;
      }
      if (!channel) {
        setValidationError('请选择联系渠道');
        return;
      }
      params = {
        order_id: orderId,
        anomaly_id: ticket.id,
        channel,
        content: trimmedContent,
      };
      summary = `异常联系客户确认：订单 ${orderId}`;
    } else {
      const trimmedReason = reason.trim();
      if (!trimmedReason) {
        setValidationError('请填写标记风险原因');
        return;
      }
      params = { order_id: orderId, risk_level: riskLevel, reason: trimmedReason };
      summary = `异常标记订单风险确认：订单 ${orderId} → ${riskLevel}`;
    }
    setValidationError(null);
    payloadRef.current = {
      direct: { action_type: actionType, params },
      proposal: {
        action_type: actionType,
        approval_mode: 'CONFIRMATION',
        params,
        summary: truncateSummary(summary),
      },
    };
    const result = await action.run();
    if (result) await onSuccess(result);
  };

  const title = mode === 'direct' ? '人工执行异常动作' : '提交异常动作提案';

  return (
    <Modal
      open
      title={title}
      onCancel={action.pending ? undefined : onClose}
      destroyOnHidden
      width={640}
      data-testid="anomaly-action-modal"
      footer={
        <Space>
          <Button onClick={onClose} disabled={action.pending}>
            取消
          </Button>
          <Button
            type="primary"
            loading={action.pending}
            disabled={action.pending}
            data-testid="anomaly-action-submit"
            onClick={() => void submit()}
          >
            {mode === 'direct' ? '确认执行动作' : '提交确认提案'}
          </Button>
        </Space>
      }
    >
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        {mode === 'direct' ? (
          <Alert
            type="warning"
            showIcon
            message="人类显式调用视为确认：将直接执行中风险动作并写 anomaly_actions(EXECUTED) 与审计；不绕过业务版本校验。"
          />
        ) : (
          <Alert
            type="info"
            showIcon
            message="Agent/人工提案入口：调用 POST /api/ops/actions 创建 CONFIRMATION 提案，不直接执行；提交后前往审批中心确认。"
          />
        )}
        <Space wrap>
          <Typography.Text strong>异常工单：{ticket.id}</Typography.Text>
          <Tag>{anomalyActionTypeLabel(actionType)}</Tag>
          <Typography.Text type="secondary">订单：{ticket.order_id || '未关联'}</Typography.Text>
        </Space>
        {validationError ? (
          <Alert
            type="warning"
            showIcon
            message={validationError}
            data-testid="anomaly-action-validation-error"
          />
        ) : null}
        {action.error ? (
          <Alert
            type="error"
            showIcon
            message={`${title}失败`}
            description={errorMessage(action.error)}
            data-testid="anomaly-action-error"
          />
        ) : null}
        <div>
          <Typography.Text strong>动作类型</Typography.Text>
          <Select
            aria-label="异常动作类型"
            data-testid="anomaly-action-type"
            value={actionType}
            options={ACTION_OPTIONS}
            disabled={action.pending}
            onChange={(value: AnomalyDirectActionType) => setActionType(value)}
            style={{ width: '100%', marginTop: 4 }}
          />
        </div>

        {actionType === 'EXPEDITE_WAREHOUSE' ? (
          <div>
            <Typography.Text strong>催仓原因（必填）</Typography.Text>
            <Input.TextArea
              aria-label="催仓原因"
              data-testid="anomaly-action-reason"
              placeholder="请说明催仓原因"
              value={reason}
              autoSize={{ minRows: 3, maxRows: 6 }}
              disabled={action.pending}
              onChange={(event) => setReason(event.target.value)}
              style={{ marginTop: 4 }}
            />
          </div>
        ) : null}

        {actionType === 'CONTACT_CUSTOMER' ? (
          <>
            <div>
              <Typography.Text strong>联系渠道（必填）</Typography.Text>
              <Select
                aria-label="联系渠道"
                data-testid="anomaly-action-channel"
                value={channel}
                options={CHANNEL_OPTIONS}
                disabled={action.pending}
                onChange={(value: string) => setChannel(value)}
                style={{ width: '100%', marginTop: 4 }}
              />
            </div>
            <div>
              <Typography.Text strong>联系内容（必填，最多 5000 字）</Typography.Text>
              <Input.TextArea
                aria-label="联系内容"
                data-testid="anomaly-action-content"
                placeholder="将生成消费者通知记录，不伪装已送达/已解决"
                value={content}
                maxLength={5000}
                showCount
                autoSize={{ minRows: 3, maxRows: 6 }}
                disabled={action.pending}
                onChange={(event) => setContent(event.target.value)}
                style={{ marginTop: 4 }}
              />
            </div>
          </>
        ) : null}

        {actionType === 'MARK_ORDER_RISK' ? (
          <>
            <div>
              <Typography.Text strong>风险等级（必填）</Typography.Text>
              <Select
                aria-label="订单风险等级"
                data-testid="anomaly-action-risk"
                value={riskLevel}
                options={RISK_OPTIONS}
                disabled={action.pending}
                onChange={(value: string) => setRiskLevel(value)}
                style={{ width: '100%', marginTop: 4 }}
              />
            </div>
            <div>
              <Typography.Text strong>标记原因（必填）</Typography.Text>
              <Input.TextArea
                aria-label="标记风险原因"
                data-testid="anomaly-action-reason"
                placeholder="请说明标记订单风险的原因"
                value={reason}
                autoSize={{ minRows: 3, maxRows: 6 }}
                disabled={action.pending}
                onChange={(event) => setReason(event.target.value)}
                style={{ marginTop: 4 }}
              />
            </div>
          </>
        ) : null}
      </Space>
    </Modal>
  );
}
