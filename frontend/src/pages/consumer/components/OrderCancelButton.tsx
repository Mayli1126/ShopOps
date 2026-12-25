import { Button, Popconfirm, Space, Typography } from 'antd';
import { consumerApi } from '@/api/consumer';
import { errorMessage } from '@/api/errors';
import type { Order } from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';

export interface OrderCancelButtonProps {
  orderId: string;
  onCancelled?: (order: Order) => void | Promise<void>;
  size?: 'small' | 'middle' | 'large';
}

export function OrderCancelButton({ orderId, onCancelled, size = 'middle' }: OrderCancelButtonProps) {
  const action = useIdempotentAction(`order:cancel:${orderId}`, (idempotencyKey) =>
    consumerApi.cancelOrder(orderId, {}, idempotencyKey),
  );

  return (
    <Space direction="vertical" size="small" align="start">
      <Popconfirm
        title="确认取消该未支付订单？"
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
          data-testid={`cancel-order-${orderId}`}
        >
          取消订单
        </Button>
      </Popconfirm>
      {action.error ? (
        <Typography.Text type="danger" data-testid={`cancel-order-error-${orderId}`}>
          {errorMessage(action.error)}
        </Typography.Text>
      ) : null}
    </Space>
  );
}
