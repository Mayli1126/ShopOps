import { useRef, useState } from 'react';
import { Alert, Button, Input, Modal, Space, Tag, Typography } from 'antd';
import { errorMessage } from '@/api/errors';
import { mallMarketingApi, type FlashSaleActivityDetail, type FlashSaleItemView } from '@/api/marketing';
import type { FlashSaleRecord } from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { formatPriceCents } from '@/pages/consumer/consumerUtils';
import { parseSignedInt } from '@/pages/ops/opsInventoryUtils';

export interface FlashSaleGrabModalProps {
  activity: FlashSaleActivityDetail;
  item: FlashSaleItemView;
  onClose: () => void;
  onSuccess: (record: FlashSaleRecord) => void | Promise<void>;
}

export function FlashSaleGrabModal({
  activity,
  item,
  onClose,
  onSuccess,
}: FlashSaleGrabModalProps) {
  const maxByLimit = Math.max(0, item.per_user_limit);
  const maxByStock = Math.max(0, item.remaining_stock);
  const maxQuantity = Math.min(maxByLimit, maxByStock);
  const [quantityText, setQuantityText] = useState('1');
  const [validationError, setValidationError] = useState<string | null>(null);
  const payloadRef = useRef<{ quantity: number } | null>(null);

  const action = useIdempotentAction(
    `flash-sale:grab:${activity.id}:${item.id}`,
    (key) => {
      if (!payloadRef.current) throw new Error('missing flash sale grab payload');
      return mallMarketingApi.grabFlashSaleItem(
        activity.id,
        item.id,
        payloadRef.current,
        key,
      );
    },
  );

  const submit = async () => {
    if (action.pending) return;
    if (maxQuantity < 1) {
      setValidationError('当前商品已售罄或不可抢购');
      return;
    }
    const quantity = parseSignedInt(quantityText);
    if (quantity === null || quantity < 1 || quantity > maxQuantity) {
      setValidationError(
        `请输入 1-${maxQuantity} 的整数数量（每人限购 ${item.per_user_limit}，剩余 ${item.remaining_stock}）`,
      );
      return;
    }
    setValidationError(null);
    payloadRef.current = { quantity };
    const result = await action.run();
    if (result) await onSuccess(result);
  };

  return (
    <Modal
      open
      title="秒杀抢购"
      onCancel={action.pending ? undefined : onClose}
      destroyOnHidden
      data-testid="flash-grab-modal"
      footer={
        <Space>
          <Button onClick={onClose} disabled={action.pending}>
            取消
          </Button>
          <Button
            type="primary"
            loading={action.pending}
            disabled={action.pending}
            data-testid="flash-grab-submit"
            onClick={() => void submit()}
          >
            提交抢购
          </Button>
        </Space>
      }
    >
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <Alert
          type="info"
          showIcon
          message="抢购提交后生成抢购记录并由后端异步建单；最终状态与订单号以 GET 抢购记录结果为准，不伪造抢购成功或订单。"
        />
        <Space wrap>
          <Typography.Text strong>活动：{activity.name}</Typography.Text>
          <Tag>{item.product_title || item.sku_code || `SKU ${item.sku_id}`}</Tag>
          <Typography.Text>秒杀价：{formatPriceCents(item.sale_price_cents)}</Typography.Text>
        </Space>
        <Space wrap size="middle">
          <Typography.Text>剩余库存：{item.remaining_stock}</Typography.Text>
          <Typography.Text>每人限购：{item.per_user_limit}</Typography.Text>
          {item.allow_coupon ? <Tag color="blue">允许叠加优惠券</Tag> : <Tag>不叠加优惠券</Tag>}
        </Space>
        {validationError ? (
          <Alert
            type="warning"
            showIcon
            message={validationError}
            data-testid="flash-grab-validation-error"
          />
        ) : null}
        {action.error ? (
          <Alert
            type="error"
            showIcon
            message="抢购提交失败"
            description={errorMessage(action.error)}
            data-testid="flash-grab-error"
          />
        ) : null}
        <div>
          <Typography.Text strong>
            抢购数量（必填，1-{maxQuantity <= 0 ? 0 : maxQuantity}）
          </Typography.Text>
          <Input
            aria-label="抢购数量"
            data-testid="flash-grab-quantity"
            value={quantityText}
            disabled={action.pending}
            onChange={(event) => setQuantityText(event.target.value)}
            style={{ marginTop: 4 }}
          />
        </div>
      </Space>
    </Modal>
  );
}
