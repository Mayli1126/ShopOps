import { useState } from 'react';
import { Button, Card, Space, Tag, Typography } from 'antd';
import { Link, useParams } from 'react-router-dom';
import { errorMessage, isApiError } from '@/api/errors';
import { mallMarketingApi, type FlashSaleActivityDetail, type FlashSaleItemView } from '@/api/marketing';
import type { FlashSaleRecord } from '@/api/types';
import { useAuthStore } from '@/auth/authStore';
import { StateView } from '@/components/states/StateView';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import { formatDateTime, formatPriceCents } from '@/pages/consumer/consumerUtils';
import { useConsumerResource } from '@/pages/consumer/useConsumerResource';
import { FlashSaleGrabModal } from '@/pages/consumer/components/FlashSaleGrabModal';
import { FlashSaleRecordPanel } from '@/pages/consumer/components/FlashSaleRecordPanel';
import {
  canGrabFlashSaleItem,
  flashSaleGrabBlockReason,
  flashSaleStatusColor,
  flashSaleStatusLabel,
} from '@/pages/ops/marketingUtils';

export function FlashSaleDetailPage() {
  const { activityId } = useParams<{ activityId: string }>();
  const authStatus = useAuthStore((state) => state.status);
  const [selectedItem, setSelectedItem] = useState<FlashSaleItemView | null>(null);
  const [activeRecord, setActiveRecord] = useState<FlashSaleRecord | null>(null);

  const resource = useConsumerResource<FlashSaleActivityDetail>(
    activityId && authStatus === 'authenticated' ? `flash-sale-detail:${activityId}` : '',
    (signal) => mallMarketingApi.getFlashSale(activityId as string, { signal }),
  );
  usePageTitle('秒杀详情 - ShopOps 商城', '查看秒杀活动、商品库存与抢购入口。');

  if (authStatus === 'unknown') {
    return <StateView kind="loading" description="正在确认登录状态…" />;
  }

  if (authStatus !== 'authenticated') {
    const next = `/flash-sales/${activityId ?? ''}`;
    return (
      <StateView
        kind="forbidden"
        title="请先登录参与秒杀"
        description="秒杀详情与抢购需要登录消费者账号。"
        action={
          <Link to={`/login?next=${encodeURIComponent(next)}`}>
            <Button type="primary" data-testid="login-for-flash-sale">
              去登录
            </Button>
          </Link>
        }
      />
    );
  }

  if (resource.loading && !resource.data) {
    return <StateView kind="loading" description="正在加载秒杀活动详情…" />;
  }

  if (resource.error && !resource.data) {
    const error = resource.error;
    if (isApiError(error) && (error.httpStatus === 404 || error.code === 'NOT_FOUND')) {
      return (
        <StateView
          kind="not-found"
          title="秒杀活动不存在"
          description="秒杀活动不存在或已不可见。"
          action={
            <Link to="/flash-sales">
              <Button type="primary">返回秒杀活动</Button>
            </Link>
          }
        />
      );
    }
    return (
      <StateView
        kind="error"
        title="秒杀活动详情加载失败"
        description={errorMessage(error)}
        error={error instanceof Error ? error : null}
        onRetry={resource.retry}
      />
    );
  }

  const activity = resource.data;
  if (!activity) {
    return (
      <StateView
        kind="not-found"
        title="秒杀活动不存在"
        description="未找到可展示的秒杀活动。"
        action={
          <Link to="/flash-sales">
            <Button type="primary">返回秒杀活动</Button>
          </Link>
        }
      />
    );
  }

  const items = activity.items ?? [];

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="flash-sale-detail">
      <Link to="/flash-sales">返回秒杀活动</Link>
      <div>
        <Typography.Title level={2}>{activity.name}</Typography.Title>
        <Space wrap>
          <Tag
            color={flashSaleStatusColor(activity.status)}
            data-testid="flash-detail-status"
          >
            {flashSaleStatusLabel(activity.status)}
          </Tag>
          <Typography.Text>活动 ID：{activity.id}</Typography.Text>
          <Typography.Text type="secondary">
            开始时间：{formatDateTime(activity.start_at)}
          </Typography.Text>
          <Typography.Text type="secondary">
            结束时间：{formatDateTime(activity.end_at)}
          </Typography.Text>
        </Space>
      </div>

      {activeRecord ? (
        <FlashSaleRecordPanel key={activeRecord.id} initialRecord={activeRecord} />
      ) : null}

      <Card title="活动商品" size="small" data-testid="flash-sale-items">
        {items.length === 0 ? (
          <Typography.Text type="secondary">暂无活动商品。</Typography.Text>
        ) : (
          <Space direction="vertical" size="middle" style={{ width: '100%' }}>
            {items.map((item) => {
              const canGrab = canGrabFlashSaleItem(activity, item);
              const blockReason = flashSaleGrabBlockReason(activity, item);
              return (
                <Card key={item.id} size="small" data-testid={`flash-item-${item.id}`}>
                  <Space direction="vertical" size="small" style={{ width: '100%' }}>
                    <Space wrap>
                      <Typography.Text strong>
                        {item.product_title || item.sku_code || `SKU ${item.sku_id}`}
                      </Typography.Text>
                      {item.sku_code ? <Tag>SKU：{item.sku_code}</Tag> : null}
                      {item.allow_coupon ? (
                        <Tag color="blue">允许叠加优惠券</Tag>
                      ) : (
                        <Tag>不叠加优惠券</Tag>
                      )}
                      {item.remaining_stock <= 0 || item.sold_out_at ? (
                        <Tag color="default">已售罄</Tag>
                      ) : null}
                    </Space>
                    <Space wrap size="middle">
                      <Typography.Text>
                        秒杀价：{formatPriceCents(item.sale_price_cents)}
                      </Typography.Text>
                      <Typography.Text>
                        剩余库存：{item.remaining_stock}/{item.activity_stock}
                      </Typography.Text>
                      <Typography.Text>每人限购：{item.per_user_limit}</Typography.Text>
                      <Typography.Text type="secondary">SKU ID：{item.sku_id}</Typography.Text>
                    </Space>
                    <Space wrap>
                      {canGrab ? (
                        <Button
                          type="primary"
                          data-testid={`grab-item-${item.id}`}
                          onClick={() => setSelectedItem(item)}
                        >
                          立即抢购
                        </Button>
                      ) : (
                        <>
                          <Button disabled data-testid={`grab-item-${item.id}`}>
                            立即抢购
                          </Button>
                          {blockReason ? (
                            <Typography.Text
                              type="secondary"
                              data-testid={`flash-item-block-${item.id}`}
                            >
                              {blockReason}
                            </Typography.Text>
                          ) : null}
                        </>
                      )}
                    </Space>
                  </Space>
                </Card>
              );
            })}
          </Space>
        )}
      </Card>

      {selectedItem ? (
        <FlashSaleGrabModal
          activity={activity}
          item={selectedItem}
          onClose={() => setSelectedItem(null)}
          onSuccess={(record) => {
            setSelectedItem(null);
            setActiveRecord(record);
            resource.retry();
          }}
        />
      ) : null}
    </Space>
  );
}
