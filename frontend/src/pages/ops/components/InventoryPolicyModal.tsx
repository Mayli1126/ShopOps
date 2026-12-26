import { useRef, useState } from 'react';
import { Alert, Button, Input, Modal, Space, Typography } from 'antd';
import { errorMessage } from '@/api/errors';
import {
  opsInventoryApi,
  type InventoryPolicyUpdateInput,
} from '@/api/opsInventory';
import type { InventoryPolicy } from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import {
  DEFAULT_INVENTORY_POLICY,
  parseNonNegativeInt,
} from '../opsInventoryUtils';

export interface InventoryPolicyModalProps {
  skuId: string;
  policy?: InventoryPolicy | null;
  onClose: () => void;
  onSuccess: (policy: InventoryPolicy) => void | Promise<void>;
}

const POLICY_FIELDS = [
  { key: 'safety_stock', label: '安全库存', testId: 'policy-safety-stock' },
  { key: 'lead_time_days', label: '提前期（天）', testId: 'policy-lead-time-days' },
  { key: 'safety_cover_days', label: '安全覆盖天数', testId: 'policy-safety-cover-days' },
  { key: 'near_stockout_days', label: '即将缺货天数', testId: 'policy-near-stockout-days' },
  { key: 'slow_moving_days', label: '滞销观察天数', testId: 'policy-slow-moving-days' },
  {
    key: 'slow_moving_min_available',
    label: '滞销最低可用库存',
    testId: 'policy-slow-moving-min-available',
  },
] as const;

type PolicyFieldKey = (typeof POLICY_FIELDS)[number]['key'];

function initialValue(policy: InventoryPolicy | null | undefined, key: PolicyFieldKey): string {
  if (policy && policy[key] != null) return String(policy[key]);
  return String(DEFAULT_INVENTORY_POLICY[key]);
}

export function InventoryPolicyModal({
  skuId,
  policy,
  onClose,
  onSuccess,
}: InventoryPolicyModalProps) {
  const [values, setValues] = useState<Record<PolicyFieldKey, string>>(() => ({
    safety_stock: initialValue(policy, 'safety_stock'),
    lead_time_days: initialValue(policy, 'lead_time_days'),
    safety_cover_days: initialValue(policy, 'safety_cover_days'),
    near_stockout_days: initialValue(policy, 'near_stockout_days'),
    slow_moving_days: initialValue(policy, 'slow_moving_days'),
    slow_moving_min_available: initialValue(policy, 'slow_moving_min_available'),
  }));
  const [validationError, setValidationError] = useState<string | null>(null);
  const payloadRef = useRef<InventoryPolicyUpdateInput | null>(null);

  const action = useIdempotentAction(`ops:inventory-policy:${skuId}`, (key) => {
    if (!payloadRef.current) throw new Error('missing inventory policy payload');
    return opsInventoryApi.updatePolicy(skuId, payloadRef.current, key);
  });

  const submit = async () => {
    if (action.pending) return;
    const parsed = {} as Record<PolicyFieldKey, number>;
    for (const field of POLICY_FIELDS) {
      const value = parseNonNegativeInt(values[field.key]);
      if (value === null) {
        setValidationError(`${field.label}必须是非负整数`);
        return;
      }
      parsed[field.key] = value;
    }
    setValidationError(null);
    payloadRef.current = {
      safety_stock: parsed.safety_stock,
      lead_time_days: parsed.lead_time_days,
      safety_cover_days: parsed.safety_cover_days,
      near_stockout_days: parsed.near_stockout_days,
      slow_moving_days: parsed.slow_moving_days,
      slow_moving_min_available: parsed.slow_moving_min_available,
      ...(policy?.version != null ? { expected_version: policy.version } : {}),
    };
    const result = await action.run();
    if (result) await onSuccess(result);
  };

  return (
    <Modal
      open
      title="编辑库存策略"
      onCancel={action.pending ? undefined : onClose}
      destroyOnHidden
      data-testid="inventory-policy-modal"
      footer={
        <Space>
          <Button onClick={onClose} disabled={action.pending}>
            取消
          </Button>
          <Button
            type="primary"
            loading={action.pending}
            disabled={action.pending}
            data-testid="inventory-policy-submit"
            onClick={() => void submit()}
          >
            保存策略
          </Button>
        </Space>
      }
    >
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <Typography.Paragraph style={{ marginBottom: 0 }}>
          仅修改 SKU 级库存策略，不直接修改库存数量；所有字段必须为非负整数。
          {policy?.version != null
            ? ` 提交时携带 expected_version=${policy.version}，版本不一致由后端返回 VERSION_CONFLICT。`
            : ' 当前无覆盖策略，保存后创建 SKU 级策略。'}
        </Typography.Paragraph>
        {validationError ? (
          <Alert
            type="warning"
            showIcon
            message={validationError}
            data-testid="inventory-policy-validation-error"
          />
        ) : null}
        {action.error ? (
          <Alert
            type="error"
            showIcon
            message="保存库存策略失败"
            description={errorMessage(action.error)}
            data-testid="inventory-policy-error"
          />
        ) : null}
        <Space direction="vertical" size="small" style={{ width: '100%' }}>
          {POLICY_FIELDS.map((field) => (
            <div key={field.key}>
              <Typography.Text strong>{field.label}</Typography.Text>
              <Input
                aria-label={field.label}
                data-testid={field.testId}
                value={values[field.key]}
                disabled={action.pending}
                onChange={(event) =>
                  setValues((current) => ({ ...current, [field.key]: event.target.value }))
                }
                style={{ marginTop: 4 }}
              />
            </div>
          ))}
        </Space>
      </Space>
    </Modal>
  );
}
