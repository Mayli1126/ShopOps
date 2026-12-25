import { Card, Typography } from 'antd';
import { logisticsApi } from '@/api/logistics';
import { errorMessage, isApiError } from '@/api/errors';
import type { Order } from '@/api/types';
import { StateView } from '@/components/states/StateView';
import { LogisticsDetails } from '@/components/logistics/LogisticsDetails';
import { shouldFetchLogistics } from '../logisticsUtils';
import { useConsumerResource } from '../useConsumerResource';

export interface OrderLogisticsPanelProps {
  order: Pick<Order, 'id' | 'status'>;
}

export function OrderLogisticsPanel({ order }: OrderLogisticsPanelProps) {
  const shouldFetch = shouldFetchLogistics(order);
  const resource = useConsumerResource(
    shouldFetch ? `logistics:${order.id}:${order.status}` : '',
    (signal) => logisticsApi.getOrderLogistics(order.id, { signal }),
  );

  return (
    <Card title="物流信息" size="small" data-testid="order-logistics-panel">
      {order.status === 'PENDING_PAYMENT' ? (
        <Typography.Text type="secondary">订单尚未支付，暂无物流信息。</Typography.Text>
      ) : order.status === 'CANCELLED' ? (
        <Typography.Text type="secondary">订单已取消，暂无物流信息。</Typography.Text>
      ) : order.status === 'PAID' && !shouldFetch ? (
        <Typography.Text type="secondary">待商家发货，暂无物流信息。</Typography.Text>
      ) : resource.loading && !resource.data ? (
        <StateView kind="loading" description="正在加载物流信息…" />
      ) : resource.error && !resource.data ? (
        isApiError(resource.error) &&
        (resource.error.httpStatus === 404 || resource.error.code === 'NOT_FOUND') ? (
          <Typography.Text type="secondary" data-testid="logistics-empty">
            暂无物流信息
          </Typography.Text>
        ) : (
          <StateView
            kind="error"
            title="物流信息加载失败"
            description={errorMessage(resource.error)}
            error={resource.error instanceof Error ? resource.error : null}
            onRetry={resource.retry}
          />
        )
      ) : resource.data ? (
        <LogisticsDetails logistics={resource.data} />
      ) : (
        <Typography.Text type="secondary">暂无物流信息</Typography.Text>
      )}
    </Card>
  );
}
