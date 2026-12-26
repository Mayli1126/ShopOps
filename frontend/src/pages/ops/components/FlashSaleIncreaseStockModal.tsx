import { useRef, useState } from 'react';
import { Alert, Button, Input, Modal, Space, Typography } from 'antd';
import { errorMessage } from '@/api/errors';
import type { FlashSaleActivityDetail } from '@/api/marketing';
import { opsActionsApi, type ActionProposalInput } from '@/api/opsActions';
import type { ActionProposalResponse } from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { parsePositiveInt } from '../opsInventoryUtils';

export interface FlashSaleIncreaseStockModalProps {
  activity: FlashSaleActivityDetail;
  onClose: () => void;
  onSuccess: (proposal: ActionProposalResponse) => void | Promise<void>;
}

export function FlashSaleIncreaseStockModal({
  activity,
  onClose,
  onSuccess,
}: FlashSaleIncreaseStockModalProps) {
  const items = activity.items ?? [];
  const [deltas, setDeltas] = useState<Record<string, string>>({});
  const [validationError, setValidationError] = useState<string | null>(null);
  const payloadRef = useRef<ActionProposalInput | null>(null);

  const action = useIdempotentAction(`ops:flash-sale:increase-stock:${activity.id}`, (key) => {
    if (!payloadRef.current) throw new Error('missing increase stock payload');
    return opsActionsApi.createProposal(payloadRef.current, key);
  });

  const submit = async () => {
    if (action.pending) return;
    if (items.length === 0) {
      setValidationError('活动暂无可加库存的商品');
      return;
    }
    const increased: Array<{ activity_item_id: string; delta: number }> = [];
    for (const item of items) {
      const raw = (deltas[item.id] ?? '').trim();
      if (!raw) continue;
      const delta = parsePositiveInt(raw);
      if (delta === null) {
        setValidationError('加库存数量必须是正整数（仅填写需要增加的商品）');
        return;
      }
      increased.push({ activity_item_id: item.id, delta });
    }
    if (increased.length === 0) {
      setValidationError('请至少填写一个商品的加库存数量');
      return;
    }
    setValidationError(null);
    payloadRef.current = {
      action_type: 'INCREASE_FLASH_SALE_STOCK',
      approval_mode: 'APPROVAL',
      params: { activity_id: activity.id, items: increased },
      summary: `秒杀活动加库存审批：${activity.name}`.slice(0, 512),
    };
    const result = await action.run();
    if (result) await onSuccess(result);
  };

  return (
    <Modal
      open
      title="秒杀活动加库存审批"
      onCancel={action.pending ? undefined : onClose}
      destroyOnHidden
      width={640}
      data-testid="flash-increase-stock-modal"
      footer={
        <Space>
          <Button onClick={onClose} disabled={action.pending}>
            取消
          </Button>
          <Button
            type="primary"
            loading={action.pending}
            disabled={action.pending}
            data-testid="flash-increase-submit"
            onClick={() => void submit()}
          >
            提交加库存审批
          </Button>
        </Space>
      }
    >
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <Alert
          type="info"
          showIcon
          message="仅创建 INCREASE_FLASH_SALE_STOCK APPROVAL 提案，不直接增加活动库存；仅 SCHEDULED 且开始前由后端执行加库存并追加锁定库存，不允许减少。"
        />
        {validationError ? (
          <Alert
            type="warning"
            showIcon
            message={validationError}
            data-testid="flash-increase-validation-error"
          />
        ) : null}
        {action.error ? (
          <Alert
            type="error"
            showIcon
            message="提交加库存审批失败"
            description={errorMessage(action.error)}
            data-testid="flash-increase-error"
          />
        ) : null}
        {items.length === 0 ? (
          <Typography.Text type="secondary">活动暂无商品条目。</Typography.Text>
        ) : (
          <Space direction="vertical" size="small" style={{ width: '100%' }}>
            {items.map((item) => (
              <Space key={item.id} wrap size="middle">
                <Typography.Text>
                  {item.product_title || item.sku_code || `SKU ${item.sku_id}`}
                </Typography.Text>
                <Typography.Text type="secondary">
                  当前库存：{item.activity_stock}，剩余：{item.remaining_stock}
                </Typography.Text>
                <Input
                  aria-label={`加库存数量 ${item.id}`}
                  data-testid={`flash-increase-input-${item.id}`}
                  placeholder="增加数量（正整数，可留空）"
                  value={deltas[item.id] ?? ''}
                  disabled={action.pending}
                  onChange={(event) =>
                    setDeltas((current) => ({ ...current, [item.id]: event.target.value }))
                  }
                  style={{ width: 200 }}
                />
              </Space>
            ))}
          </Space>
        )}
      </Space>
    </Modal>
  );
}
