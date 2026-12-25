import { useRef, useState } from 'react';
import { Alert, Button, Input, Modal, Select, Space, Tag, Typography } from 'antd';
import { errorMessage } from '@/api/errors';
import { logisticsApi, type ReviewCreateInput } from '@/api/logistics';
import type { OrderItem, Review } from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import {
  REVIEW_CONTENT_MAX_LENGTH,
  parseReviewImagesText,
} from '../logisticsUtils';
import { formatSkuSpecs } from '../consumerUtils';

export interface ReviewModalProps {
  orderId: string;
  item: OrderItem;
  onClose: () => void;
  onSuccess: (review: Review) => void | Promise<void>;
}

const RATING_OPTIONS = [1, 2, 3, 4, 5].map((rating) => ({
  value: rating,
  label: `${rating} 星`,
}));

export function ReviewModal({ orderId, item, onClose, onSuccess }: ReviewModalProps) {
  const [rating, setRating] = useState<number | undefined>(undefined);
  const [content, setContent] = useState('');
  const [imagesText, setImagesText] = useState('');
  const [validationError, setValidationError] = useState<string | null>(null);
  const payloadRef = useRef<ReviewCreateInput | null>(null);

  const action = useIdempotentAction(`order:review:${orderId}:${item.id}`, (key) => {
    if (!payloadRef.current) throw new Error('missing review payload');
    return logisticsApi.createReview(orderId, payloadRef.current, key);
  });

  const submit = async () => {
    if (action.pending) return;
    if (rating === undefined || rating < 1 || rating > 5) {
      setValidationError('请选择 1-5 星评分');
      return;
    }
    const trimmedContent = content.trim();
    if (trimmedContent.length > REVIEW_CONTENT_MAX_LENGTH) {
      setValidationError(`评价内容不能超过 ${REVIEW_CONTENT_MAX_LENGTH} 个字符`);
      return;
    }
    const parsedImages = parseReviewImagesText(imagesText);
    if (parsedImages.error) {
      setValidationError(parsedImages.error);
      return;
    }
    setValidationError(null);
    payloadRef.current = {
      order_item_id: item.id,
      rating,
      ...(trimmedContent ? { content: trimmedContent } : {}),
      ...(parsedImages.images.length > 0 ? { images: parsedImages.images } : {}),
    };
    const result = await action.run();
    if (result) await onSuccess(result);
  };

  return (
    <Modal
      open
      title="评价商品"
      onCancel={action.pending ? undefined : onClose}
      destroyOnHidden
      data-testid="review-modal"
      footer={
        <Space>
          <Button onClick={onClose} disabled={action.pending}>
            取消
          </Button>
          <Button
            type="primary"
            loading={action.pending}
            disabled={action.pending}
            data-testid="review-submit"
            onClick={() => void submit()}
          >
            提交评价
          </Button>
        </Space>
      }
    >
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <Typography.Paragraph style={{ marginBottom: 0 }}>
          商品：{item.title_snapshot || `SKU ${item.sku_id}`}
        </Typography.Paragraph>
        <Space wrap>
          {formatSkuSpecs(item.spec_snapshot_json).map((spec) => (
            <Tag key={spec.label}>
              {spec.label}：{spec.value}
            </Tag>
          ))}
        </Space>
        <Typography.Text type="secondary">同一订单明细只能评价一次。</Typography.Text>
        {validationError ? (
          <Alert
            type="warning"
            showIcon
            message={validationError}
            data-testid="review-validation-error"
          />
        ) : null}
        {action.error ? (
          <Alert
            type="error"
            showIcon
            message="评价提交失败"
            description={errorMessage(action.error)}
            data-testid="review-submit-error"
          />
        ) : null}
        <div>
          <Typography.Text strong>评分（必填）</Typography.Text>
          <Select
            aria-label="评分"
            data-testid="review-rating"
            placeholder="请选择 1-5 星"
            value={rating}
            options={RATING_OPTIONS}
            onChange={setRating}
            disabled={action.pending}
            style={{ width: '100%', marginTop: 8 }}
          />
        </div>
        <div>
          <Typography.Text strong>评价内容（可选，最多 2000 字）</Typography.Text>
          <Input.TextArea
            aria-label="评价内容"
            data-testid="review-content"
            placeholder="分享你的使用体验"
            value={content}
            maxLength={REVIEW_CONTENT_MAX_LENGTH}
            showCount
            autoSize={{ minRows: 3, maxRows: 6 }}
            disabled={action.pending}
            onChange={(event) => setContent(event.target.value)}
            style={{ marginTop: 8 }}
          />
        </div>
        <div>
          <Typography.Text strong>图片地址（可选，每行一个，最多 9 个）</Typography.Text>
          <Input.TextArea
            aria-label="图片地址"
            data-testid="review-images"
            placeholder="仅支持 http(s):// 或站内相对路径，每行一个"
            value={imagesText}
            autoSize={{ minRows: 2, maxRows: 4 }}
            disabled={action.pending}
            onChange={(event) => setImagesText(event.target.value)}
            style={{ marginTop: 8 }}
          />
        </div>
      </Space>
    </Modal>
  );
}
