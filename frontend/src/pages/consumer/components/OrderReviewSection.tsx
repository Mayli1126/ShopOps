import { useState } from 'react';
import { Button, Card, Space, Tag, Typography } from 'antd';
import type { Order, OrderItem, Review } from '@/api/types';
import { ProductImage } from '@/pages/mall/components/ProductImage';
import {
  canCreateReview,
  findReviewForItem,
  formatLogisticsTime,
  isSafeImageUrl,
  reviewStatusLabel,
  reviewedOrderItemIds,
} from '../logisticsUtils';
import { formatSkuSpecs } from '../consumerUtils';
import { ReviewModal } from './ReviewModal';

export interface OrderReviewSectionProps {
  order: Order;
  onChanged: () => void | Promise<void>;
}

function ReviewImages({ review }: { review: Review }) {
  const images = review.images_json ?? [];
  if (images.length === 0) return null;
  return (
    <Space wrap>
      {images.map((image, index) => {
        if (!isSafeImageUrl(image)) {
          return (
            <Tag key={`${review.id}-unsafe-${index}`} color="default">
              无效图片地址
            </Tag>
          );
        }
        return (
          <div key={`${review.id}-${index}`} style={{ width: 96 }}>
            <ProductImage src={image} alt={`评价图片 ${index + 1}`} />
          </div>
        );
      })}
    </Space>
  );
}

export function OrderReviewSection({ order, onChanged }: OrderReviewSectionProps) {
  const [reviewingItem, setReviewingItem] = useState<OrderItem | null>(null);
  const reviews = order.reviews ?? [];
  const reviewedIds = reviewedOrderItemIds(order);
  const items = order.items ?? [];
  const canReview = canCreateReview(order);

  return (
    <Card title="商品评价" size="small" data-testid="order-review-section">
      {!canReview ? (
        <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
          {order.status === 'COMPLETED'
            ? '当前订单可评价。'
            : '订单完成后可评价商品；未完成订单不能提交评价。'}
        </Typography.Paragraph>
      ) : (
        <Space direction="vertical" size="middle" style={{ width: '100%' }}>
          {reviews.length > 0 ? (
            <Space direction="vertical" size="middle" style={{ width: '100%' }}>
              {reviews.map((review) => {
                const item = items.find((entry) => entry.id === review.order_item_id);
                return (
                  <Card key={review.id} size="small" data-testid={`review-${review.id}`}>
                    <Space direction="vertical" size="small" style={{ width: '100%' }}>
                      <Space wrap>
                        <Typography.Text strong>
                          {item?.title_snapshot || `订单明细 ${review.order_item_id}`}
                        </Typography.Text>
                        <Tag color="gold">评分：{review.rating} 星</Tag>
                        <Tag>{reviewStatusLabel(review.status)}</Tag>
                        {review.created_at ? (
                          <Typography.Text type="secondary">
                            {formatLogisticsTime(review.created_at)}
                          </Typography.Text>
                        ) : null}
                      </Space>
                      {review.content ? (
                        <Typography.Paragraph style={{ marginBottom: 0, whiteSpace: 'pre-wrap' }}>
                          {review.content}
                        </Typography.Paragraph>
                      ) : (
                        <Typography.Text type="secondary">无文字评价</Typography.Text>
                      )}
                      <ReviewImages review={review} />
                    </Space>
                  </Card>
                );
              })}
            </Space>
          ) : (
            <Typography.Text type="secondary">暂无评价，可对已完成订单的商品明细进行评价。</Typography.Text>
          )}

          {items.length > 0 ? (
            <Space direction="vertical" size="small" style={{ width: '100%' }}>
              {items.map((item) => {
                const reviewed = reviewedIds.has(item.id);
                const existing = findReviewForItem(order, item.id);
                return (
                  <Space key={item.id} wrap data-testid={`review-item-${item.id}`}>
                    <Typography.Text>{item.title_snapshot || `SKU ${item.sku_id}`}</Typography.Text>
                    <Space wrap>
                      {formatSkuSpecs(item.spec_snapshot_json).map((spec) => (
                        <Tag key={spec.label}>
                          {spec.label}：{spec.value}
                        </Tag>
                      ))}
                    </Space>
                    {reviewed && existing ? (
                      <Tag color="green">已评价</Tag>
                    ) : (
                      <Button
                        size="small"
                        type="primary"
                        data-testid={`open-review-${item.id}`}
                        onClick={() => setReviewingItem(item)}
                      >
                        评价该商品
                      </Button>
                    )}
                  </Space>
                );
              })}
            </Space>
          ) : null}
        </Space>
      )}

      {reviewingItem ? (
        <ReviewModal
          orderId={order.id}
          item={reviewingItem}
          onClose={() => setReviewingItem(null)}
          onSuccess={async () => {
            setReviewingItem(null);
            await onChanged();
          }}
        />
      ) : null}
    </Card>
  );
}
