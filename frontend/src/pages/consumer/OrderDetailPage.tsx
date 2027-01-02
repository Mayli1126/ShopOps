import { useEffect, useState } from 'react';
import { CustomerServiceOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Space, Table, Tag, Typography } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { Link, useParams } from 'react-router-dom';
import { catalogApi } from '@/api/catalog';
import { consumerApi } from '@/api/consumer';
import { errorMessage, isApiError } from '@/api/errors';
import type { OrderItem } from '@/api/types';
import { StateView } from '@/components/states/StateView';
import { CustomerServiceDrawer } from '@/components/support/CustomerServiceDrawer';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import {
  canCancelOrder,
  canEditOrderAddress,
  formatAddressSnapshot,
  formatDateTime,
  formatPriceCents,
  formatSkuSpecs,
  orderStatusColor,
  orderStatusLabel,
  paymentStatusColor,
  paymentStatusLabel,
} from './consumerUtils';
import { canConfirmReceipt } from './logisticsUtils';
import { ConfirmReceiptButton } from './components/ConfirmReceiptButton';
import { OrderAddressModal } from './components/OrderAddressModal';
import { OrderCancelButton } from './components/OrderCancelButton';
import { OrderLogisticsPanel } from './components/OrderLogisticsPanel';
import { OrderPaymentPanel } from './components/OrderPaymentPanel';
import { OrderRefundsSection } from './components/OrderRefundsSection';
import { OrderReviewSection } from './components/OrderReviewSection';
import { useConsumerResource } from './useConsumerResource';

export function OrderDetailPage() {
  const { id } = useParams<{ id: string }>();
  const orderResource = useConsumerResource(
    id ? `order:${id}` : '',
    (signal) => consumerApi.getOrder(id as string, { signal }),
  );
  usePageTitle('订单详情 - ShopOps 商城', '查看订单履约、支付与退款摘要。');
  const [addressModalOpen, setAddressModalOpen] = useState(false);
  const [csDrawerOpen, setCsDrawerOpen] = useState(false);
  const [storeName, setStoreName] = useState('ShopOps 店铺');
  const currentStoreId = orderResource.data?.store_id;

  useEffect(() => {
    if (!currentStoreId) return;
    const controller = new AbortController();
    Promise.resolve(catalogApi.listStores({ page: 1, page_size: 100 }, { signal: controller.signal }))
      .then((res) => {
        if (controller.signal.aborted) return;
        const found = res?.items?.find((item) => item.id === currentStoreId);
        if (found?.name) setStoreName(found.name);
      })
      .catch(() => undefined);
    return () => controller.abort();
  }, [currentStoreId]);

  if (orderResource.loading && !orderResource.data) {
    return <StateView kind="loading" description="正在加载订单详情…" />;
  }

  if (orderResource.error && !orderResource.data) {
    const error = orderResource.error;
    if (isApiError(error) && error.httpStatus === 403) {
      return (
        <StateView
          kind="forbidden"
          title="无权查看该订单"
          description="只能查看当前登录用户本人的订单。"
        />
      );
    }
    if (isApiError(error) && (error.code === 'NOT_FOUND' || error.httpStatus === 404)) {
      return (
        <StateView
          kind="not-found"
          title="订单不存在"
          description="订单不存在或对当前账号不可见。"
          action={
            <Link to="/orders">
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

  const order = orderResource.data;
  if (!order) {
    return (
      <StateView
        kind="not-found"
        title="订单不存在"
        description="未找到可展示的订单。"
        action={
          <Link to="/orders">
            <Button type="primary">返回订单列表</Button>
          </Link>
        }
      />
    );
  }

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

  const payments = order.payments ?? [];
  const items = order.items ?? [];
  const editableAddress = canEditOrderAddress(order);

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="order-detail">
      <Link to="/orders">返回我的订单</Link>
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 16, flexWrap: 'wrap' }}>
        <div>
          <Typography.Title level={2}>订单详情</Typography.Title>
          <Space wrap>
            <Typography.Text>订单号：{order.id}</Typography.Text>
            <Tag color={orderStatusColor(order.status)} data-testid="order-status">
              {orderStatusLabel(order.status)}
            </Tag>
          </Space>
        </div>
        <Space wrap>
          <Button
            className="shopops-pill-btn"
            icon={<CustomerServiceOutlined />}
            data-testid="order-contact-cs"
            onClick={() => setCsDrawerOpen(true)}
          >
            联系客服
          </Button>
          {canConfirmReceipt(order) ? (
            <ConfirmReceiptButton orderId={order.id} onConfirmed={orderResource.retry} />
          ) : null}
          {canCancelOrder(order) ? (
            <OrderCancelButton orderId={order.id} onCancelled={orderResource.retry} />
          ) : null}
          {editableAddress ? (
            <Button
              data-testid="edit-order-address"
              onClick={() => setAddressModalOpen(true)}
            >
              修改收货地址
            </Button>
          ) : null}
        </Space>
      </div>

      <Card title="订单信息" size="small">
        <Space direction="vertical" size="small">
          <Typography.Text>下单时间：{formatDateTime(order.created_at)}</Typography.Text>
          <Typography.Text>订单来源：{order.order_source}</Typography.Text>
          {order.payment_deadline_at ? (
            <Typography.Text>支付截止：{formatDateTime(order.payment_deadline_at)}</Typography.Text>
          ) : null}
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
          {order.cancel_reason ? (
            <Typography.Text>取消原因：{order.cancel_reason}</Typography.Text>
          ) : null}
          {order.cancelled_at ? (
            <Typography.Text>取消时间：{formatDateTime(order.cancelled_at)}</Typography.Text>
          ) : null}
        </Space>
      </Card>

      <Card title="收货地址" size="small">
        {order.shipping_address_json ? (
          <Space direction="vertical" size={2}>
            <Typography.Text>
              {order.shipping_address_json.recipient} {order.shipping_address_json.phone}
            </Typography.Text>
            <Typography.Text>{formatAddressSnapshot(order.shipping_address_json)}</Typography.Text>
          </Space>
        ) : (
          <Typography.Text type="secondary">暂无收货地址快照</Typography.Text>
        )}
      </Card>

      <OrderLogisticsPanel order={order} />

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

      <Card title="金额汇总" size="small">
        <Space direction="vertical" size="small">
          <Typography.Text>
            商品金额：
            {order.total_item_cents == null ? '—' : formatPriceCents(order.total_item_cents)}
          </Typography.Text>
          <Typography.Text>
            优惠金额：
            {order.discount_cents == null ? '—' : `-${formatPriceCents(order.discount_cents)}`}
          </Typography.Text>
          <Typography.Text>
            运费：{order.freight_cents == null ? '—' : formatPriceCents(order.freight_cents)}
          </Typography.Text>
          <Typography.Title level={4} style={{ margin: 0 }}>
            应付金额：{formatPriceCents(order.payable_cents)}
          </Typography.Title>
          {order.refunded_cents && order.refunded_cents > 0 ? (
            <Typography.Text>已退金额：{formatPriceCents(order.refunded_cents)}</Typography.Text>
          ) : null}
        </Space>
      </Card>

      <Card title="支付与退款" size="small">
        <Space direction="vertical" size="middle" style={{ width: '100%' }}>
          <div>
            <OrderPaymentPanel order={order} onChanged={orderResource.retry} />
            <Typography.Text strong>支付记录</Typography.Text>
            {payments.length > 0 ? (
              <Space direction="vertical" size="small" style={{ marginTop: 8 }}>
                {payments.map((payment) => (
                  <Space key={payment.id} wrap>
                    <Tag color={paymentStatusColor(payment.status)}>
                      {paymentStatusLabel(payment.status)}
                    </Tag>
                    <Typography.Text>金额：{formatPriceCents(payment.amount_cents)}</Typography.Text>
                    <Typography.Text type="secondary">
                      第 {payment.attempt_no} 次尝试
                    </Typography.Text>
                    {payment.channel ? (
                      <Typography.Text type="secondary">渠道：{payment.channel}</Typography.Text>
                    ) : null}
                    {payment.paid_at ? (
                      <Typography.Text type="secondary">
                        支付时间：{formatDateTime(payment.paid_at)}
                      </Typography.Text>
                    ) : null}
                  </Space>
                ))}
              </Space>
            ) : (
              <Typography.Paragraph type="secondary" style={{ marginTop: 8 }}>
                暂无支付记录。
              </Typography.Paragraph>
            )}
          </div>

        </Space>
      </Card>

      <OrderRefundsSection order={order} onChanged={orderResource.retry} />

      <OrderReviewSection order={order} onChanged={orderResource.retry} />

      <Alert
        type="info"
        showIcon
        message="履约说明"
        description="物流轨迹、确认收货、评价与退款/退货售后已接入；退款资格、金额与最终状态以后端刷新结果为准。"
      />

      {addressModalOpen ? (
        <OrderAddressModal
          orderId={order.id}
          onClose={() => setAddressModalOpen(false)}
          onUpdated={() => {
            setAddressModalOpen(false);
            orderResource.retry();
          }}
        />
      ) : null}

      {order.store_id ? (
        <CustomerServiceDrawer
          open={csDrawerOpen}
          onClose={() => setCsDrawerOpen(false)}
          storeId={order.store_id}
          storeName={storeName}
          orderId={order.id}
        />
      ) : null}
    </Space>
  );
}
