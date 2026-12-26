import { useRef, useState } from 'react';
import { Alert, Button, Input, Modal, Space, Typography } from 'antd';
import { errorMessage } from '@/api/errors';
import type { Coupon } from '@/api/types';
import { opsActionsApi, type ActionProposalInput } from '@/api/opsActions';
import type { ActionProposalResponse } from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { parsePositiveInt } from '../opsInventoryUtils';

export interface CouponIncreaseQuantityModalProps {
  coupon: Coupon;
  onClose: () => void;
  onSuccess: (proposal: ActionProposalResponse) => void | Promise<void>;
}

export function CouponIncreaseQuantityModal({
  coupon,
  onClose,
  onSuccess,
}: CouponIncreaseQuantityModalProps) {
  const [deltaText, setDeltaText] = useState('');
  const [validationError, setValidationError] = useState<string | null>(null);
  const payloadRef = useRef<ActionProposalInput | null>(null);

  const action = useIdempotentAction(`ops:coupon:increase-quantity:${coupon.id}`, (key) => {
    if (!payloadRef.current) throw new Error('missing coupon increase payload');
    return opsActionsApi.createProposal(payloadRef.current, key);
  });

  const submit = async () => {
    if (action.pending) return;
    const delta = parsePositiveInt(deltaText);
    if (delta === null) {
      setValidationError('增发数量必须是正整数');
      return;
    }
    setValidationError(null);
    payloadRef.current = {
      action_type: 'INCREASE_COUPON_QUANTITY',
      approval_mode: 'APPROVAL',
      params: { coupon_id: coupon.id, delta },
      summary: `优惠券增发发行量审批：${coupon.name}`.slice(0, 512),
    };
    const result = await action.run();
    if (result) await onSuccess(result);
  };

  return (
    <Modal
      open
      title="优惠券增发发行量审批"
      onCancel={action.pending ? undefined : onClose}
      destroyOnHidden
      data-testid="coupon-increase-modal"
      footer={
        <Space>
          <Button onClick={onClose} disabled={action.pending}>
            取消
          </Button>
          <Button
            type="primary"
            loading={action.pending}
            disabled={action.pending}
            data-testid="coupon-increase-submit"
            onClick={() => void submit()}
          >
            提交增发审批
          </Button>
        </Space>
      }
    >
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <Alert
          type="info"
          showIcon
          message="仅创建 INCREASE_COUPON_QUANTITY APPROVAL 提案，不直接修改发行量；仅 ACTIVE/PAUSED 由后端执行，只增不减。"
        />
        <Space wrap size="middle">
          <Typography.Text strong>优惠券：{coupon.name}</Typography.Text>
          <Typography.Text>当前发行总量：{coupon.total_quantity}</Typography.Text>
          <Typography.Text>已领取：{coupon.claimed_quantity}</Typography.Text>
        </Space>
        {validationError ? (
          <Alert
            type="warning"
            showIcon
            message={validationError}
            data-testid="coupon-increase-validation-error"
          />
        ) : null}
        {action.error ? (
          <Alert
            type="error"
            showIcon
            message="提交增发审批失败"
            description={errorMessage(action.error)}
            data-testid="coupon-increase-error"
          />
        ) : null}
        <div>
          <Typography.Text strong>增发数量（必填，正整数）</Typography.Text>
          <Input
            aria-label="增发数量"
            data-testid="coupon-increase-delta"
            placeholder="例如 100"
            value={deltaText}
            disabled={action.pending}
            onChange={(event) => setDeltaText(event.target.value)}
            style={{ marginTop: 4 }}
          />
        </div>
      </Space>
    </Modal>
  );
}
