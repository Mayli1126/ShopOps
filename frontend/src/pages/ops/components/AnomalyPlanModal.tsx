import { useRef, useState } from 'react';
import { Alert, Button, Input, Modal, Space, Typography } from 'antd';
import { errorMessage } from '@/api/errors';
import { opsAnomaliesApi } from '@/api/anomalies';
import type { AnomalyTicket } from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { parseJsonObjectText } from '../opsProductUtils';

export interface AnomalyPlanModalProps {
  ticket: AnomalyTicket;
  onClose: () => void;
  onSuccess: (ticket: AnomalyTicket) => void | Promise<void>;
}

export function AnomalyPlanModal({ ticket, onClose, onSuccess }: AnomalyPlanModalProps) {
  const [planText, setPlanText] = useState(
    ticket.plan_json ? JSON.stringify(ticket.plan_json, null, 2) : '',
  );
  const [validationError, setValidationError] = useState<string | null>(null);
  const payloadRef = useRef<{ plan_json: Record<string, unknown> } | null>(null);

  const action = useIdempotentAction(`ops:anomaly:plan:${ticket.id}`, (key) => {
    if (!payloadRef.current) throw new Error('missing anomaly plan payload');
    return opsAnomaliesApi.savePlan(ticket.id, payloadRef.current, key);
  });

  const submit = async () => {
    if (action.pending) return;
    if (!planText.trim()) {
      setValidationError('请输入计划 JSON 对象');
      return;
    }
    const parsed = parseJsonObjectText(planText);
    if (parsed.error || !parsed.value) {
      setValidationError('计划必须是合法的 JSON 对象');
      return;
    }
    setValidationError(null);
    payloadRef.current = { plan_json: parsed.value };
    const result = await action.run();
    if (result) await onSuccess(result);
  };

  return (
    <Modal
      open
      title="保存异常计划"
      onCancel={action.pending ? undefined : onClose}
      destroyOnHidden
      width={640}
      data-testid="anomaly-plan-modal"
      footer={
        <Space>
          <Button onClick={onClose} disabled={action.pending}>
            取消
          </Button>
          <Button
            type="primary"
            loading={action.pending}
            disabled={action.pending}
            data-testid="anomaly-plan-submit"
            onClick={() => void submit()}
          >
            保存计划
          </Button>
        </Space>
      }
    >
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <Typography.Paragraph style={{ marginBottom: 0 }}>
          仅保存 plan_json 到异常工单，不执行任何动作；后续执行需通过审批/确认动作。保存后写审计。
        </Typography.Paragraph>
        {validationError ? (
          <Alert
            type="warning"
            showIcon
            message={validationError}
            data-testid="anomaly-plan-validation-error"
          />
        ) : null}
        {action.error ? (
          <Alert
            type="error"
            showIcon
            message="保存异常计划失败"
            description={errorMessage(action.error)}
            data-testid="anomaly-plan-error"
          />
        ) : null}
        <div>
          <Typography.Text strong>计划 JSON 对象（必填）</Typography.Text>
          <Input.TextArea
            aria-label="异常计划 JSON"
            data-testid="anomaly-plan-input"
            placeholder='例如 {"steps":[{"action":"EXPEDITE_WAREHOUSE"}]}'
            value={planText}
            autoSize={{ minRows: 6, maxRows: 14 }}
            disabled={action.pending}
            onChange={(event) => setPlanText(event.target.value)}
            style={{ marginTop: 6, fontFamily: 'monospace' }}
          />
        </div>
      </Space>
    </Modal>
  );
}
