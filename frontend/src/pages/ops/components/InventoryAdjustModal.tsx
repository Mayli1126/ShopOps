import { useRef, useState } from 'react';
import { Alert, Button, Input, Modal, Space, Typography } from 'antd';
import { errorMessage } from '@/api/errors';
import { opsActionsApi, type ActionProposalInput } from '@/api/opsActions';
import type { ActionProposalResponse, Inventory } from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { parseSignedInt } from '../opsInventoryUtils';

export interface InventoryAdjustModalProps {
  inventory: Inventory;
  onClose: () => void;
  onSuccess: (proposal: ActionProposalResponse) => void | Promise<void>;
}

function truncateSummary(text: string): string {
  return text.length > 512 ? text.slice(0, 512) : text;
}

export function InventoryAdjustModal({
  inventory,
  onClose,
  onSuccess,
}: InventoryAdjustModalProps) {
  const [deltaText, setDeltaText] = useState('');
  const [reason, setReason] = useState('');
  const [validationError, setValidationError] = useState<string | null>(null);
  const payloadRef = useRef<ActionProposalInput | null>(null);

  const action = useIdempotentAction(
    `ops:inventory:adjust:${inventory.sku_id}`,
    (key) => {
      if (!payloadRef.current) throw new Error('missing inventory adjust payload');
      return opsActionsApi.createProposal(payloadRef.current, key);
    },
  );

  const submit = async () => {
    if (action.pending) return;
    const delta = parseSignedInt(deltaText);
    if (delta === null) {
      setValidationError('调整数量必须是整数（可为正数或负数）');
      return;
    }
    if (delta === 0) {
      setValidationError('调整数量不能为 0');
      return;
    }
    const trimmedReason = reason.trim();
    if (!trimmedReason) {
      setValidationError('请填写库存调整原因');
      return;
    }
    setValidationError(null);
    payloadRef.current = {
      action_type: 'ADJUST_INVENTORY',
      approval_mode: 'APPROVAL',
      params: {
        sku_id: inventory.sku_id,
        delta,
        reason: trimmedReason,
      },
      summary: truncateSummary(
        `库存调整提案：SKU ${inventory.sku_code || inventory.sku_id} ${delta > 0 ? '+' : ''}${delta}`,
      ),
    };
    const result = await action.run();
    if (result) await onSuccess(result);
  };

  return (
    <Modal
      open
      title="库存调整提案"
      onCancel={action.pending ? undefined : onClose}
      destroyOnHidden
      data-testid="inventory-adjust-modal"
      footer={
        <Space>
          <Button onClick={onClose} disabled={action.pending}>
            取消
          </Button>
          <Button
            type="primary"
            loading={action.pending}
            disabled={action.pending}
            data-testid="inventory-adjust-submit"
            onClick={() => void submit()}
          >
            提交库存调整提案
          </Button>
        </Space>
      }
    >
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <Alert
          type="info"
          showIcon
          message="仅创建 ADJUST_INVENTORY 审批提案，不直接修改库存；审批通过后由后端执行并记录流水。"
        />
        <Space wrap size="middle">
          <Typography.Text strong>
            SKU：{inventory.sku_code || inventory.sku_id}
          </Typography.Text>
          <Typography.Text>现有库存：{inventory.on_hand}</Typography.Text>
          <Typography.Text>可用库存：{inventory.available}</Typography.Text>
        </Space>
        {validationError ? (
          <Alert
            type="warning"
            showIcon
            message={validationError}
            data-testid="inventory-adjust-validation-error"
          />
        ) : null}
        {action.error ? (
          <Alert
            type="error"
            showIcon
            message="库存调整提案提交失败"
            description={errorMessage(action.error)}
            data-testid="inventory-adjust-error"
          />
        ) : null}
        <div>
          <Typography.Text strong>调整数量（必填，整数，可正可负）</Typography.Text>
          <Input
            aria-label="调整数量"
            data-testid="inventory-adjust-delta"
            placeholder="例如 10 或 -5"
            value={deltaText}
            disabled={action.pending}
            onChange={(event) => setDeltaText(event.target.value)}
            style={{ marginTop: 4 }}
          />
        </div>
        <div>
          <Typography.Text strong>调整原因（必填）</Typography.Text>
          <Input.TextArea
            aria-label="调整原因"
            data-testid="inventory-adjust-reason"
            placeholder="请说明库存调整原因"
            value={reason}
            autoSize={{ minRows: 3, maxRows: 6 }}
            disabled={action.pending}
            onChange={(event) => setReason(event.target.value)}
            style={{ marginTop: 4 }}
          />
        </div>
      </Space>
    </Modal>
  );
}
