import { useRef, useState } from 'react';
import { Alert, Button, Input, Modal, Select, Space, Typography } from 'antd';
import { errorMessage } from '@/api/errors';
import { adsApi, type AdCampaignCreateInput } from '@/api/ads';
import { opsProductsApi } from '@/api/opsProducts';
import type { AdCampaign, Product } from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { useConsumerResource } from '@/pages/consumer/useConsumerResource';
import { centsToYuanInput, parseYuanToCents } from '../opsProductUtils';
import { isValidDateTimeText, parseRoasInput } from '../adsUtils';

export interface AdCampaignCreateModalProps {
  onClose: () => void;
  onSuccess: (campaign: AdCampaign) => void | Promise<void>;
}

export function AdCampaignCreateModal({ onClose, onSuccess }: AdCampaignCreateModalProps) {
  const [productId, setProductId] = useState<string | undefined>(undefined);
  const [name, setName] = useState('');
  const [budget, setBudget] = useState(centsToYuanInput(10000));
  const [targetRoasText, setTargetRoasText] = useState('');
  const [startAt, setStartAt] = useState('');
  const [endAt, setEndAt] = useState('');
  const [validationError, setValidationError] = useState<string | null>(null);
  const payloadRef = useRef<AdCampaignCreateInput | null>(null);

  const productsResource = useConsumerResource<Product[]>(
    'ads:product-options',
    async (signal) => {
      const page = await opsProductsApi.list({ page: 1, page_size: 100 }, { signal });
      return page.items ?? [];
    },
  );

  const action = useIdempotentAction('ops:ad:create', (key) => {
    if (!payloadRef.current) throw new Error('missing ad campaign payload');
    return adsApi.createCampaign(payloadRef.current, key);
  });

  const submit = async () => {
    if (action.pending) return;
    if (!productId) {
      setValidationError('请选择关联商品');
      return;
    }
    const trimmedName = name.trim();
    if (!trimmedName) {
      setValidationError('请输入活动名称');
      return;
    }
    const budgetCents = parseYuanToCents(budget);
    if (budgetCents === null) {
      setValidationError('预算必须是非负金额（最多两位小数）');
      return;
    }
    let targetRoas: number | null = null;
    if (targetRoasText.trim()) {
      targetRoas = parseRoasInput(targetRoasText);
      if (targetRoas === null) {
        setValidationError('目标 ROAS 必须是非负数字');
        return;
      }
    }
    const trimmedStart = startAt.trim();
    if (!trimmedStart) {
      setValidationError('请填写开始时间');
      return;
    }
    if (!isValidDateTimeText(trimmedStart)) {
      setValidationError('开始时间必须是合法的 ISO 8601 时间');
      return;
    }
    const trimmedEnd = endAt.trim();
    if (trimmedEnd) {
      if (!isValidDateTimeText(trimmedEnd)) {
        setValidationError('结束时间必须是合法的 ISO 8601 时间');
        return;
      }
      if (Date.parse(trimmedEnd) < Date.parse(trimmedStart)) {
        setValidationError('结束时间不能早于开始时间');
        return;
      }
    }
    setValidationError(null);
    payloadRef.current = {
      product_id: productId,
      name: trimmedName,
      budget_cents: budgetCents,
      target_roas: targetRoas,
      start_at: trimmedStart,
      end_at: trimmedEnd || null,
    };
    const result = await action.run();
    if (result) await onSuccess(result);
  };

  const products = productsResource.data ?? [];
  const productOptions = products.map((product) => ({
    value: product.id,
    label: `${product.title}（${product.spu_code}）`,
  }));

  return (
    <Modal
      open
      title="新建广告活动草稿"
      onCancel={action.pending ? undefined : onClose}
      destroyOnHidden
      width={620}
      data-testid="ad-campaign-create-modal"
      footer={
        <Space>
          <Button onClick={onClose} disabled={action.pending}>
            取消
          </Button>
          <Button
            type="primary"
            loading={action.pending}
            disabled={action.pending}
            data-testid="ad-campaign-create-submit"
            onClick={() => void submit()}
          >
            创建草稿
          </Button>
        </Space>
      }
    >
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
          创建后为 DRAFT 草稿；活动状态变更与预算调整需通过审批动作，目标 ROAS 为独立阈值配置。
        </Typography.Paragraph>
        {validationError ? (
          <Alert
            type="warning"
            showIcon
            message={validationError}
            data-testid="ad-campaign-create-validation-error"
          />
        ) : null}
        {action.error ? (
          <Alert
            type="error"
            showIcon
            message="创建广告活动草稿失败"
            description={errorMessage(action.error)}
            data-testid="ad-campaign-create-error"
          />
        ) : null}
        {productsResource.error ? (
          <Alert
            type="error"
            showIcon
            message="商品列表加载失败"
            description={errorMessage(productsResource.error)}
            action={
              <Button size="small" onClick={productsResource.retry}>
                重试
              </Button>
            }
            data-testid="ad-product-options-error"
          />
        ) : null}
        <div>
          <Typography.Text strong>关联商品（必填）</Typography.Text>
          <Select
            aria-label="关联商品"
            data-testid="ad-campaign-product"
            placeholder={productsResource.loading ? '正在加载商品…' : '请选择本店商品'}
            value={productId}
            loading={productsResource.loading}
            options={productOptions}
            disabled={action.pending}
            onChange={(value: string) => setProductId(value)}
            style={{ width: '100%', marginTop: 4 }}
          />
        </div>
        <div>
          <Typography.Text strong>活动名称（必填）</Typography.Text>
          <Input
            aria-label="活动名称"
            data-testid="ad-campaign-name"
            value={name}
            disabled={action.pending}
            onChange={(event) => setName(event.target.value)}
            style={{ marginTop: 4 }}
          />
        </div>
        <Space wrap align="start" style={{ width: '100%' }}>
          <div>
            <Typography.Text strong>预算（元，必填）</Typography.Text>
            <Input
              aria-label="预算（元）"
              data-testid="ad-campaign-budget"
              value={budget}
              disabled={action.pending}
              onChange={(event) => setBudget(event.target.value)}
              style={{ width: 180, marginTop: 4 }}
            />
          </div>
          <div>
            <Typography.Text strong>目标 ROAS（可选，非负）</Typography.Text>
            <Input
              aria-label="目标 ROAS"
              data-testid="ad-campaign-target-roas"
              placeholder="例如 3.5"
              value={targetRoasText}
              disabled={action.pending}
              onChange={(event) => setTargetRoasText(event.target.value)}
              style={{ width: 180, marginTop: 4 }}
            />
          </div>
        </Space>
        <div>
          <Typography.Text strong>开始时间（必填，ISO 8601）</Typography.Text>
          <Input
            aria-label="开始时间"
            data-testid="ad-campaign-start-at"
            placeholder="例如 2027-01-01T00:00:00Z"
            value={startAt}
            disabled={action.pending}
            onChange={(event) => setStartAt(event.target.value)}
            style={{ marginTop: 4 }}
          />
        </div>
        <div>
          <Typography.Text strong>结束时间（可选，ISO 8601）</Typography.Text>
          <Input
            aria-label="结束时间"
            data-testid="ad-campaign-end-at"
            placeholder="例如 2027-01-31T23:59:59Z"
            value={endAt}
            disabled={action.pending}
            onChange={(event) => setEndAt(event.target.value)}
            style={{ marginTop: 4 }}
          />
        </div>
      </Space>
    </Modal>
  );
}
