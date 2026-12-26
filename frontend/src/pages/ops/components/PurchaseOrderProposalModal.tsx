import { useRef, useState } from 'react';
import { Alert, Button, Input, Modal, Space, Typography } from 'antd';
import { errorMessage } from '@/api/errors';
import { opsActionsApi, type ActionProposalInput } from '@/api/opsActions';
import type { ActionProposalResponse, Inventory } from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { parsePositiveInt } from '../opsInventoryUtils';

export interface PurchaseOrderProposalModalProps {
  inventory: Inventory;
  onClose: () => void;
  onSuccess: (proposal: ActionProposalResponse) => void | Promise<void>;
}

function truncateSummary(text: string): string {
  return text.length > 512 ? text.slice(0, 512) : text;
}

export function PurchaseOrderProposalModal({
  inventory,
  onClose,
  onSuccess,
}: PurchaseOrderProposalModalProps) {
  const [quantityText, setQuantityText] = useState('');
  const [supplier, setSupplier] = useState('');
  const [expectedAt, setExpectedAt] = useState('');
  const [validationError, setValidationError] = useState<string | null>(null);
  const payloadRef = useRef<ActionProposalInput | null>(null);

  const action = useIdempotentAction(
    `ops:inventory:purchase:${inventory.sku_id}`,
    (key) => {
      if (!payloadRef.current) throw new Error('missing purchase proposal payload');
      return opsActionsApi.createProposal(payloadRef.current, key);
    },
  );

  const submit = async () => {
    if (action.pending) return;
    const quantity = parsePositiveInt(quantityText);
    if (quantity === null) {
      setValidationError('采购数量必须是正整数');
      return;
    }
    const trimmedSupplier = supplier.trim();
    if (!trimmedSupplier) {
      setValidationError('请填写供应商');
      return;
    }
    const trimmedExpectedAt = expectedAt.trim();
    if (!trimmedExpectedAt) {
      setValidationError('请填写预计到货时间');
      return;
    }
    if (Number.isNaN(Date.parse(trimmedExpectedAt))) {
      setValidationError('预计到货时间必须是合法的 ISO 8601 时间');
      return;
    }
    setValidationError(null);
    payloadRef.current = {
      action_type: 'CREATE_PURCHASE_ORDER',
      approval_mode: 'APPROVAL',
      params: {
        sku_id: inventory.sku_id,
        quantity,
        supplier: trimmedSupplier,
        expected_at: trimmedExpectedAt,
      },
      summary: truncateSummary(
        `采购单创建提案：SKU ${inventory.sku_code || inventory.sku_id} × ${quantity}`,
      ),
    };
    const result = await action.run();
    if (result) await onSuccess(result);
  };

  return (
    <Modal
      open
      title="采购提案"
      onCancel={action.pending ? undefined : onClose}
      destroyOnHidden
      data-testid="purchase-proposal-modal"
      footer={
        <Space>
          <Button onClick={onClose} disabled={action.pending}>
            取消
          </Button>
          <Button
            type="primary"
            loading={action.pending}
            disabled={action.pending}
            data-testid="purchase-proposal-submit"
            onClick={() => void submit()}
          >
            提交采购提案
          </Button>
        </Space>
      }
    >
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <Alert
          type="info"
          showIcon
          message="仅创建 CREATE_PURCHASE_ORDER 审批提案，审批通过前不会创建采购单；审批通过后由后端创建 ORDERED 采购单。"
        />
        <Space wrap size="middle">
          <Typography.Text strong>
            SKU：{inventory.sku_code || inventory.sku_id}
          </Typography.Text>
          <Typography.Text>当前库存：{inventory.on_hand}</Typography.Text>
          {inventory.suggested_qty != null ? (
            <Typography.Text>建议补货：{inventory.suggested_qty}</Typography.Text>
          ) : null}
        </Space>
        {validationError ? (
          <Alert
            type="warning"
            showIcon
            message={validationError}
            data-testid="purchase-proposal-validation-error"
          />
        ) : null}
        {action.error ? (
          <Alert
            type="error"
            showIcon
            message="采购提案提交失败"
            description={errorMessage(action.error)}
            data-testid="purchase-proposal-error"
          />
        ) : null}
        <div>
          <Typography.Text strong>采购数量（必填，正整数）</Typography.Text>
          <Input
            aria-label="采购数量"
            data-testid="purchase-proposal-quantity"
            placeholder="例如 50"
            value={quantityText}
            disabled={action.pending}
            onChange={(event) => setQuantityText(event.target.value)}
            style={{ marginTop: 4 }}
          />
        </div>
        <div>
          <Typography.Text strong>供应商（必填）</Typography.Text>
          <Input
            aria-label="供应商"
            data-testid="purchase-proposal-supplier"
            placeholder="请输入供应商名称"
            value={supplier}
            disabled={action.pending}
            onChange={(event) => setSupplier(event.target.value)}
            style={{ marginTop: 4 }}
          />
        </div>
        <div>
          <Typography.Text strong>预计到货时间（必填，ISO 8601）</Typography.Text>
          <Input
            aria-label="预计到货时间"
            data-testid="purchase-proposal-expected-at"
            placeholder="例如 2027-01-15T10:00:00Z"
            value={expectedAt}
            disabled={action.pending}
            onChange={(event) => setExpectedAt(event.target.value)}
            style={{ marginTop: 4 }}
          />
        </div>
      </Space>
    </Modal>
  );
}
