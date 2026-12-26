import { useRef, useState } from 'react';
import { Alert, Button, Input, Modal, Space, Typography } from 'antd';
import { errorMessage } from '@/api/errors';
import { adsApi, type CampaignTargetConfig } from '@/api/ads';
import type { AdCampaign } from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { parseRoasInput } from '../adsUtils';

export interface AdTargetRoasModalProps {
  campaign: AdCampaign;
  target?: CampaignTargetConfig | null;
  onClose: () => void;
  onSuccess: (config: CampaignTargetConfig) => void | Promise<void>;
}

export function AdTargetRoasModal({
  campaign,
  target,
  onClose,
  onSuccess,
}: AdTargetRoasModalProps) {
  const initial = target?.target_roas ?? campaign.target_roas;
  const [roasText, setRoasText] = useState(initial == null ? '' : String(initial));
  const [validationError, setValidationError] = useState<string | null>(null);
  const payloadRef = useRef<{ target_roas: number } | null>(null);

  const action = useIdempotentAction(`ops:ad:target:${campaign.id}`, (key) => {
    if (!payloadRef.current) throw new Error('missing target roas payload');
    return adsApi.updateCampaignTarget(campaign.id, payloadRef.current, key);
  });

  const submit = async () => {
    if (action.pending) return;
    const value = parseRoasInput(roasText);
    if (value === null) {
      setValidationError('目标 ROAS 必须是非负数字');
      return;
    }
    setValidationError(null);
    payloadRef.current = { target_roas: value };
    const result = await action.run();
    if (result) await onSuccess(result);
  };

  return (
    <Modal
      open
      title="编辑目标 ROAS"
      onCancel={action.pending ? undefined : onClose}
      destroyOnHidden
      data-testid="ad-target-modal"
      footer={
        <Space>
          <Button onClick={onClose} disabled={action.pending}>
            取消
          </Button>
          <Button
            type="primary"
            loading={action.pending}
            disabled={action.pending}
            data-testid="ad-target-submit"
            onClick={() => void submit()}
          >
            保存目标 ROAS
          </Button>
        </Space>
      }
    >
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <Alert
          type="info"
          showIcon
          message="目标 ROAS 直接保存并写审计、递增版本，不进入审批；已生成的异常 finding 会保留当时证据。"
        />
        <Typography.Text>
          活动：{campaign.name}（{campaign.id}）
        </Typography.Text>
        {validationError ? (
          <Alert
            type="warning"
            showIcon
            message={validationError}
            data-testid="ad-target-validation-error"
          />
        ) : null}
        {action.error ? (
          <Alert
            type="error"
            showIcon
            message="目标 ROAS 保存失败"
            description={errorMessage(action.error)}
            data-testid="ad-target-error"
          />
        ) : null}
        <div>
          <Typography.Text strong>目标 ROAS（必填，非负数字）</Typography.Text>
          <Input
            aria-label="目标 ROAS"
            data-testid="ad-target-roas-input"
            placeholder="例如 3.5"
            value={roasText}
            disabled={action.pending}
            onChange={(event) => setRoasText(event.target.value)}
            style={{ marginTop: 4 }}
          />
        </div>
      </Space>
    </Modal>
  );
}
