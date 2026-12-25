import { Button, Popconfirm, Space, Typography } from 'antd';
import { errorMessage } from '@/api/errors';
import { refundsApi } from '@/api/refunds';
import type { Refund } from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';

export interface RefundCancelButtonProps {
  refundId: string;
  onCancelled?: (refund: Refund) => void | Promise<void>;
  size?: 'small' | 'middle' | 'large';
}

export function RefundCancelButton({
  refundId,
  onCancelled,
  size = 'small',
}: RefundCancelButtonProps) {
  const action = useIdempotentAction(`refund:cancel:${refundId}`, (idempotencyKey) =>
    refundsApi.cancelRefund(refundId, idempotencyKey),
  );

  return (
    <Space direction="vertical" size="small" align="start">
      <Popconfirm
        title="确认取消该退款申请？"
        description="取消后以后端刷新结果为准。"
        okText="确认取消"
        cancelText="暂不取消"
        disabled={action.pending}
        onConfirm={async () => {
          const result = await action.run();
          if (result) await onCancelled?.(result);
        }}
      >
        <Button
          danger
          size={size}
          loading={action.pending}
          disabled={action.pending}
          data-testid={`cancel-refund-${refundId}`}
        >
          取消退款申请
        </Button>
      </Popconfirm>
      {action.error ? (
        <Typography.Text type="danger" data-testid={`cancel-refund-error-${refundId}`}>
          {errorMessage(action.error)}
        </Typography.Text>
      ) : null}
    </Space>
  );
}
