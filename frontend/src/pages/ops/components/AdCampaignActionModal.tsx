import { useRef, useState } from 'react';
import { Alert, Button, Input, Modal, Space, Typography } from 'antd';
import { errorMessage } from '@/api/errors';
import { opsActionsApi, type ActionProposalInput } from '@/api/opsActions';
import type { ActionProposalResponse, AdCampaign } from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { formatPriceCents } from '@/pages/consumer/consumerUtils';
import { centsToYuanInput, parseYuanToCents } from '../opsProductUtils';

export type AdCampaignActionKind = 'pause' | 'budget';

export interface AdCampaignActionModalProps {
  kind: AdCampaignActionKind;
  campaign: AdCampaign;
  onClose: () => void;
  onSuccess: (proposal: ActionProposalResponse) => void | Promise<void>;
}

function truncateSummary(text: string): string {
  return text.length > 512 ? text.slice(0, 512) : text;
}

export function AdCampaignActionModal({
  kind,
  campaign,
  onClose,
  onSuccess,
}: AdCampaignActionModalProps) {
  const [budgetText, setBudgetText] = useState(centsToYuanInput(campaign.budget_cents));
  const [validationError, setValidationError] = useState<string | null>(null);
  const payloadRef = useRef<ActionProposalInput | null>(null);

  const action = useIdempotentAction(`ops:ad:action:${kind}:${campaign.id}`, (key) => {
    if (!payloadRef.current) throw new Error('missing ad campaign action payload');
    return opsActionsApi.createProposal(payloadRef.current, key);
  });

  const submit = async () => {
    if (action.pending) return;
    if (kind === 'pause') {
      setValidationError(null);
      payloadRef.current = {
        action_type: 'PAUSE_AD_CAMPAIGN',
        approval_mode: 'APPROVAL',
        params: { campaign_id: campaign.id },
        summary: truncateSummary(`暂停广告活动审批：${campaign.name}`),
      };
    } else {
      const cents = parseYuanToCents(budgetText);
      if (cents === null) {
        setValidationError('新预算必须是非负金额（最多两位小数）');
        return;
      }
      if (cents === campaign.budget_cents) {
        setValidationError('新预算需与当前预算不同');
        return;
      }
      setValidationError(null);
      payloadRef.current = {
        action_type: 'UPDATE_AD_CAMPAIGN_BUDGET',
        approval_mode: 'APPROVAL',
        params: { campaign_id: campaign.id, new_budget_cents: cents },
        summary: truncateSummary(
          `调整广告预算审批：${campaign.name}（${campaign.budget_cents} → ${cents} 分）`,
        ),
      };
    }
    const result = await action.run();
    if (result) await onSuccess(result);
  };

  const title = kind === 'pause' ? '暂停广告活动审批' : '调整广告预算审批';

  return (
    <Modal
      open
      title={title}
      onCancel={action.pending ? undefined : onClose}
      destroyOnHidden
      data-testid="ad-action-modal"
      footer={
        <Space>
          <Button onClick={onClose} disabled={action.pending}>
            取消
          </Button>
          <Button
            type="primary"
            danger={kind === 'pause'}
            loading={action.pending}
            disabled={action.pending}
            data-testid="ad-action-submit"
            onClick={() => void submit()}
          >
            {kind === 'pause' ? '提交暂停提案' : '提交预算提案'}
          </Button>
        </Space>
      }
    >
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <Alert
          type="info"
          showIcon
          message={`仅创建 ${kind === 'pause' ? 'PAUSE_AD_CAMPAIGN' : 'UPDATE_AD_CAMPAIGN_BUDGET'} APPROVAL 审批提案，不直接修改活动状态或预算；审批通过后由后端执行。`}
        />
        <Space wrap size="middle">
          <Typography.Text strong>活动：{campaign.name}</Typography.Text>
          <Typography.Text>当前预算：{formatPriceCents(campaign.budget_cents)}</Typography.Text>
          {campaign.version != null ? (
            <Typography.Text type="secondary">当前版本：{campaign.version}</Typography.Text>
          ) : null}
        </Space>
        {validationError ? (
          <Alert
            type="warning"
            showIcon
            message={validationError}
            data-testid="ad-action-validation-error"
          />
        ) : null}
        {action.error ? (
          <Alert
            type="error"
            showIcon
            message={`${title}提交失败`}
            description={errorMessage(action.error)}
            data-testid="ad-action-error"
          />
        ) : null}
        {kind === 'pause' ? (
          <Typography.Paragraph style={{ marginBottom: 0 }}>
            提交后活动进入待审批；审批通过后状态由 ACTIVE 置为 PAUSED，预算不变。
          </Typography.Paragraph>
        ) : (
          <div>
            <Typography.Text strong>新预算（元，必填）</Typography.Text>
            <Input
              aria-label="新预算（元）"
              data-testid="ad-budget-input"
              value={budgetText}
              disabled={action.pending}
              onChange={(event) => setBudgetText(event.target.value)}
              style={{ marginTop: 4 }}
            />
          </div>
        )}
      </Space>
    </Modal>
  );
}
