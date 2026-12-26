import { Alert, Button, Space } from 'antd';
import { errorMessage } from '@/api/errors';
import { opsActionsApi, type ActionProposalInput } from '@/api/opsActions';
import type { ActionProposalResponse } from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';

export interface MarketingProposalButtonProps {
  scopeKey: string;
  actionType: string;
  params: Record<string, unknown>;
  summary: string;
  label: string;
  testId: string;
  onSuccess: (proposal: ActionProposalResponse) => void | Promise<void>;
}

/** Submits an APPROVAL action proposal; never directly mutates marketing status/terms. */
export function MarketingProposalButton({
  scopeKey,
  actionType,
  params,
  summary,
  label,
  testId,
  onSuccess,
}: MarketingProposalButtonProps) {
  const action = useIdempotentAction<ActionProposalResponse>(scopeKey, (key) => {
    const body: ActionProposalInput = {
      action_type: actionType,
      approval_mode: 'APPROVAL',
      params,
      summary: summary.length > 512 ? summary.slice(0, 512) : summary,
    };
    return opsActionsApi.createProposal(body, key);
  });

  const run = async () => {
    if (action.pending) return;
    const result = await action.run();
    if (result) await onSuccess(result);
  };

  return (
    <Space direction="vertical" size="small" align="start">
      <Button
        type="primary"
        loading={action.pending}
        disabled={action.pending}
        data-testid={testId}
        onClick={() => void run()}
      >
        {label}
      </Button>
      {action.error ? (
        <Alert
          type="error"
          showIcon
          message={`${label}提交失败`}
          description={errorMessage(action.error)}
          data-testid={`${testId}-error`}
        />
      ) : null}
    </Space>
  );
}
