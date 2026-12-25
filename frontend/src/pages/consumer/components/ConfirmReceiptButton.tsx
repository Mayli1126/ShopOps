import { Alert, Button, Popconfirm, Space } from 'antd';
import { errorMessage } from '@/api/errors';
import { logisticsApi } from '@/api/logistics';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';

export interface ConfirmReceiptButtonProps {
  orderId: string;
  onConfirmed: () => void | Promise<void>;
}

/**
 * D23: SHIPPED and DELIVERED orders may confirm receipt; the backend updates
 * delivered/completed timestamps atomically and returns the latest order.
 */
export function ConfirmReceiptButton({ orderId, onConfirmed }: ConfirmReceiptButtonProps) {
  const action = useIdempotentAction(`order:confirm:${orderId}`, (key) =>
    logisticsApi.confirmReceipt(orderId, key),
  );

  return (
    <Space direction="vertical" size="small" align="start">
      <Popconfirm
        title="确认收货"
        description="确认已收到商品？确认后订单将完成，且无法撤销。"
        okText="确认"
        cancelText="取消"
        disabled={action.pending}
        onConfirm={async () => {
          const result = await action.run();
          if (result) await onConfirmed();
        }}
      >
        <Button
          type="primary"
          loading={action.pending}
          disabled={action.pending}
          data-testid="confirm-receipt-button"
        >
          确认收货
        </Button>
      </Popconfirm>
      {action.error ? (
        <Alert
          type="error"
          showIcon
          data-testid="confirm-receipt-error"
          message="确认收货失败"
          description={errorMessage(action.error)}
        />
      ) : null}
    </Space>
  );
}
