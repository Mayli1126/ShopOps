import { useState } from 'react';
import { Alert, Button, Card, Space, Table, Tag, Typography } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { Link, useParams } from 'react-router-dom';
import { errorMessage, isApiError } from '@/api/errors';
import { opsOrdersApi } from '@/api/opsOrders';
import type { Logistics, OrderItem } from '@/api/types';
import { isPlatformAdmin, selectedStoreRole } from '@/auth/access';
import { useAuthStore } from '@/auth/authStore';
import { LogisticsDetails } from '@/components/logistics/LogisticsDetails';
import { StateView } from '@/components/states/StateView';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import {
  formatDateTime,
  formatPriceCents,
  formatSkuSpecs,
  latestPaymentSummary,
  orderStatusColor,
  orderStatusLabel,
  paymentStatusColor,
  paymentStatusLabel,
} from '@/pages/consumer/consumerUtils';
import { refundStatusColor, refundStatusLabel } from '@/pages/consumer/refundUtils';
import {
  canShipOrder,
  formatOpsAddress,
  getMockLogisticsEventCodes,
  hasActiveRefund,
  logisticsStatusLabel,
  mockLogisticsOutcomeLabel,
} from '@/pages/consumer/logisticsUtils';
import { useConsumerResource } from '@/pages/consumer/useConsumerResource';
import { OpsMockLogisticsControls } from './components/OpsMockLogisticsControls';
import { ShipOrderModal } from './components/ShipOrderModal';
import { opsRiskColor, opsRiskLabel } from './opsOrderUtils';

export function OpsOrderDetailPage() {
  const { id } = useParams<{ id: string }>();
  const user = useAuthStore((state) => state.user);
  const stores = useAuthStore((state) => state.stores);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const storeRole = selectedStoreRole(stores, selectedStoreId);
  const platformAdmin = isPlatformAdmin(user?.platform_role);
  const canShip = canShipOrder(storeRole, user?.platform_role);
  const [shipOpen, setShipOpen] = useState(false);
  const [mockNotice, setMockNotice] = useState<string | null>(null);
  const [mockError, setMockError] = useState<unknown>(null);

  const orderResource = useConsumerResource(
    id && !platformAdmin ? `ops-order:${id}` : '',
    (signal) => opsOrdersApi.get(id as string, { signal }),
  );
  const order = orderResource.data;
  const shouldFetchLogistics =
    Boolean(order) && ['PAID', 'SHIPPED', 'DELIVERED', 'COMPLETED'].includes(order?.status ?? '');
  const logisticsResource = useConsumerResource<Logistics>(
    shouldFetchLogistics ? `ops-logistics:${id}:${order?.status}` : '',
    (signal) => opsOrdersApi.getLogistics(id as string, { signal }),
  );
  usePageTitle('运营订单详情 - ShopOps 运营端', '查看本店订单详情、物流并执行发货。');

  if (platformAdmin) {
    return (
      <StateView
        kind="forbidden"
        title="平台管理员不进入订单管理"
        description="订单管理属于店铺业务页面，平台管理员不能进入店铺订单操作。"
      />
    );
  }

  if (orderResource.loading && !order) {
    return <StateView kind="loading" description="正在加载订单详情…" />;
  }

  if (orderResource.error && !order) {
    const error = orderResource.error;
    if (isApiError(error) && error.httpStatus === 403) {
      return (
        <StateView
          kind="forbidden"
          title="无权查看该订单"
          description="当前账号没有查看该店铺订单的权限，或订单属于其他店铺。"
        />
      );
    }
    if (isApiError(error) && (error.httpStatus === 404 || error.code === 'NOT_FOUND')) {
      return (
        <StateView
          kind="not-found"
          title="订单不存在"
          description="订单不存在或对当前账号不可见。"
          action={
            <Link to="/ops/orders">
              <Button type="primary">返回订单列表</Button>
            </Link>
          }
        />
      );
    }
    return (
      <StateView
        kind="error"
        title="订单详情加载失败"
        description={errorMessage(error)}
        error={error instanceof Error ? error : null}
        onRetry={orderResource.retry}
      />
    );
  }

  if (!order) {
    return (
      <StateView
        kind="not-found"
        title="订单不存在"
        description="未找到可展示的订单。"
        action={
          <Link to="/ops/orders">
            <Button type="primary">返回订单列表</Button>
          </Link>
        }
      />
    );
  }

  const activeRefund = hasActiveRefund(order);
  const showShip = canShip && order.status === 'PAID' && !activeRefund;
  const latestPayment = latestPaymentSummary(order);
  const payments = order.payments ?? [];
  const refunds = order.refunds ?? [];
  const reviews = order.reviews ?? [];
  const items = order.items ?? [];

  const refreshAll = () => {
    orderResource.retry();
    logisticsResource.retry();
  };

  const itemColumns: ColumnsType<OrderItem> = [
    {
      title: '商品',
      key: 'title',
      render: (_: unknown, item) => (
        <Space direction="vertical" size={2}>
          <Typography.Text strong>{item.title_snapshot || `SKU ${item.sku_id}`}</Typography.Text>
          <Space wrap>
            {formatSkuSpecs(item.spec_snapshot_json).map((spec) => (
              <Tag key={spec.label}>
                {spec.label}：{spec.value}
              </Tag>
            ))}
          </Space>
        </Space>
      ),
    },
    {
      title: '单价',
      key: 'unit',
      render: (_: unknown, item) =>
        item.unit_price_cents == null ? '—' : formatPriceCents(item.unit_price_cents),
    },
    { title: '数量', dataIndex: 'quantity', key: 'quantity' },
    {
      title: '行金额',
      key: 'line',
      render: (_: unknown, item) => formatPriceCents(item.line_amount_cents),
    },
    {
      title: '实付',
      key: 'paid',
      render: (_: unknown, item) => formatPriceCents(item.paid_amount_cents),
    },
  ];

  const logistics = logisticsResource.data;
  const mockCodes = canShip ? getMockLogisticsEventCodes(logistics) : [];
  const logisticsNotFound =
    isApiError(logisticsResource.error) &&
    (logisticsResource.error.httpStatus === 404 ||
      logisticsResource.error.code === 'NOT_FOUND');

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="ops-order-detail">
      <Link to="/ops/orders">返回订单列表</Link>
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 16, flexWrap: 'wrap' }}>
        <div>
          <Typography.Title level={2}>订单详情</Typography.Title>
          <Space wrap>
            <Typography.Text>订单号：{order.id}</Typography.Text>
            <Tag color={orderStatusColor(order.status)} data-testid="ops-order-status">
              {orderStatusLabel(order.status)}
            </Tag>
            <Tag color={opsRiskColor(order.risk_level)}>{opsRiskLabel(order.risk_level)}</Tag>
            {activeRefund ? <Tag color="red">退款进行中</Tag> : null}
            {!canShip ? <Tag>只读</Tag> : null}
          </Space>
        </div>
        <Space wrap>
          {showShip ? (
            <Button
              type="primary"
              data-testid="ship-order-button"
              onClick={() => setShipOpen(true)}
            >
              发货
            </Button>
          ) : null}
          {canShip && order.status === 'PAID' && activeRefund ? (
            <Typography.Text type="secondary">退款进行中，暂不可发货</Typography.Text>
          ) : null}
        </Space>
      </div>

      <Card title="订单信息" size="small">
        <Space direction="vertical" size="small">
          <Typography.Text>用户 ID：{order.user_id || '—'}</Typography.Text>
          <Typography.Text>订单来源：{order.order_source}</Typography.Text>
          <Typography.Text>下单时间：{formatDateTime(order.created_at)}</Typography.Text>
          {order.paid_at ? <Typography.Text>支付时间：{formatDateTime(order.paid_at)}</Typography.Text> : null}
          {order.shipped_at ? (
            <Typography.Text>发货时间：{formatDateTime(order.shipped_at)}</Typography.Text>
          ) : null}
          {order.delivered_at ? (
            <Typography.Text>送达时间：{formatDateTime(order.delivered_at)}</Typography.Text>
          ) : null}
          {order.completed_at ? (
            <Typography.Text>完成时间：{formatDateTime(order.completed_at)}</Typography.Text>
          ) : null}
          {order.cancelled_at ? (
            <Typography.Text>取消时间：{formatDateTime(order.cancelled_at)}</Typography.Text>
          ) : null}
          {order.cancel_reason ? (
            <Typography.Text>取消原因：{order.cancel_reason}</Typography.Text>
          ) : null}
        </Space>
      </Card>

      <Card title="收货地址" size="small">
        <Typography.Text>{formatOpsAddress(order.shipping_address_json)}</Typography.Text>
      </Card>

      <Card title="订单明细" size="small">
        <Table<OrderItem>
          rowKey="id"
          size="small"
          columns={itemColumns}
          dataSource={items}
          pagination={false}
          locale={{ emptyText: '暂无订单明细' }}
          scroll={{ x: 760 }}
        />
      </Card>

      <Card title="金额与支付" size="small">
        <Space direction="vertical" size="small">
          <Typography.Text>应付金额：{formatPriceCents(order.payable_cents)}</Typography.Text>
          {order.total_item_cents != null ? (
            <Typography.Text>商品金额：{formatPriceCents(order.total_item_cents)}</Typography.Text>
          ) : null}
          {order.refunded_cents && order.refunded_cents > 0 ? (
            <Typography.Text>已退金额：{formatPriceCents(order.refunded_cents)}</Typography.Text>
          ) : null}
          {latestPayment ? (
            <Space wrap data-testid="ops-latest-payment">
              <Tag color={paymentStatusColor(latestPayment.status)}>
                {paymentStatusLabel(latestPayment.status)}
              </Tag>
              <Typography.Text>支付金额：{formatPriceCents(latestPayment.amount_cents)}</Typography.Text>
              <Typography.Text>尝试次数：{latestPayment.attempt_no}</Typography.Text>
              {latestPayment.channel ? (
                <Typography.Text type="secondary">渠道：{latestPayment.channel}</Typography.Text>
              ) : null}
              {latestPayment.paid_at ? (
                <Typography.Text type="secondary">
                  支付时间：{formatDateTime(latestPayment.paid_at)}
                </Typography.Text>
              ) : null}
            </Space>
          ) : (
            <Typography.Text type="secondary">暂无支付记录</Typography.Text>
          )}
          {payments.length > 0 ? (
            <Space direction="vertical" size="small">
              {payments.map((payment) => (
                <Space key={payment.id} wrap>
                  <Typography.Text type="secondary">
                    支付记录：{paymentStatusLabel(payment.status)}，金额：
                    {formatPriceCents(payment.amount_cents)}，第 {payment.attempt_no} 次尝试
                  </Typography.Text>
                  {payment.channel ? (
                    <Typography.Text type="secondary">渠道：{payment.channel}</Typography.Text>
                  ) : null}
                </Space>
              ))}
            </Space>
          ) : null}
        </Space>
      </Card>

      <Card title="退款与评价" size="small">
        <Space direction="vertical" size="middle" style={{ width: '100%' }}>
          {refunds.length > 0 ? (
            <Space direction="vertical" size="small">
              {refunds.map((refund) => (
                <Space key={refund.id} wrap>
                  <Tag color={refundStatusColor(refund.status)}>
                    {refundStatusLabel(refund.status)}
                  </Tag>
                  <Typography.Text>退款金额：{formatPriceCents(refund.amount_cents)}</Typography.Text>
                  <Link to={`/ops/refunds/${refund.id}`} data-testid={`view-refund-${refund.id}`}>
                    查看退款详情
                  </Link>
                </Space>
              ))}
            </Space>
          ) : (
            <Typography.Text type="secondary">暂无退款记录。</Typography.Text>
          )}
          {reviews.length > 0 ? (
            <Space direction="vertical" size="small">
              {reviews.map((review) => (
                <Space key={review.id} wrap>
                  <Tag color="gold">评分：{review.rating} 星</Tag>
                  <Typography.Text>{review.content || '无文字评价'}</Typography.Text>
                </Space>
              ))}
            </Space>
          ) : (
            <Typography.Text type="secondary">暂无商品评价</Typography.Text>
          )}
        </Space>
      </Card>

      <Card title="物流信息" size="small" data-testid="ops-logistics-panel">
        {order.status === 'PENDING_PAYMENT' || order.status === 'CANCELLED' ? (
          <Typography.Text type="secondary">当前订单状态暂无物流信息。</Typography.Text>
        ) : logisticsResource.loading && !logistics ? (
          <StateView kind="loading" description="正在加载物流信息…" />
        ) : logisticsResource.error && !logistics ? (
          logisticsNotFound ? (
            <Typography.Text type="secondary" data-testid="ops-logistics-empty">
              暂无物流信息（待发货或尚未创建物流单）
            </Typography.Text>
          ) : (
            <StateView
              kind="error"
              title="物流信息加载失败"
              description={errorMessage(logisticsResource.error)}
              error={logisticsResource.error instanceof Error ? logisticsResource.error : null}
              onRetry={logisticsResource.retry}
            />
          )
        ) : logistics ? (
          <Space direction="vertical" size="middle" style={{ width: '100%' }}>
            {mockNotice ? (
              <Alert type="info" showIcon message={mockNotice} data-testid="mock-logistics-notice" />
            ) : null}
            {mockError ? (
              <Alert
                type="error"
                showIcon
                message="模拟物流事件失败"
                description={errorMessage(mockError)}
                data-testid="mock-logistics-error"
              />
            ) : null}
            <LogisticsDetails
              logistics={logistics}
              extra={
                mockCodes.length > 0 ? (
                  <OpsMockLogisticsControls
                    orderId={order.id}
                    eventCodes={mockCodes}
                    onDone={async (response) => {
                      setMockError(null);
                      setMockNotice(
                        `模拟物流事件${mockLogisticsOutcomeLabel(response.outcome)}（物流状态：${logisticsStatusLabel(
                          response.logistics_status,
                        )}，订单状态：${orderStatusLabel(response.order_status)}），已刷新订单与物流。`,
                      );
                      refreshAll();
                    }}
                    onError={(error) => {
                      setMockNotice(null);
                      setMockError(error);
                      if (isApiError(error) && error.code === 'STATE_CONFLICT') refreshAll();
                    }}
                  />
                ) : null
              }
            />
          </Space>
        ) : (
          <Typography.Text type="secondary">待发货，暂无物流信息。</Typography.Text>
        )}
      </Card>

      {shipOpen ? (
        <ShipOrderModal
          orderId={order.id}
          onClose={() => setShipOpen(false)}
          onSuccess={async () => {
            setShipOpen(false);
            refreshAll();
          }}
          onError={(error) => {
            if (
              isApiError(error) &&
              (error.code === 'REFUND_IN_PROGRESS' || error.code === 'STATE_CONFLICT')
            ) {
              orderResource.retry();
            }
          }}
        />
      ) : null}
    </Space>
  );
}
