import { Alert, Button, Space } from 'antd';
import { errorMessage } from '@/api/errors';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';

export interface MarketingDirectActionButtonProps<T> {
  scopeKey: string;
  label: string;
  testId: string;
  danger?: boolean;
  onAction: (idempotencyKey: string) => Promise<T>;
  onSuccess: (result: T) => void | Promise<void>;
}

/** Direct marketing status action with explicit key, double-click guard and same-key retry. */
export function MarketingDirectActionButton<T>({
  scopeKey,
  label,
  testId,
  danger = false,
  onAction,
  onSuccess,
}: MarketingDirectActionButtonProps<T>) {
  const action = useIdempotentAction(scopeKey, onAction);

  const run = async () => {
    if (action.pending) return;
    const result = await action.run();
    if (result) await onSuccess(result);
  };

  return (
    <Space direction="vertical" size="small" align="start">
      <Button
        danger={danger}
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
          message={`${label}失败`}
          description={errorMessage(action.error)}
          data-testid={`${testId}-error`}
        />
      ) : null}
    </Space>
  );
}
