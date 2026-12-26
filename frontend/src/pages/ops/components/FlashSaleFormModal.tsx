import { useRef, useState } from 'react';
import { Alert, Button, Checkbox, Input, Modal, Select, Space, Typography } from 'antd';
import { errorMessage } from '@/api/errors';
import {
  opsMarketingApi,
  type FlashSaleActivityDetail,
  type FlashSaleCreateInput,
  type FlashSaleUpdateInput,
} from '@/api/marketing';
import { opsInventoryApi } from '@/api/opsInventory';
import type { FlashSaleActivity } from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { useConsumerResource } from '@/pages/consumer/useConsumerResource';
import { isValidDateTimeText } from '../adsUtils';
import { parsePositiveInt } from '../opsInventoryUtils';
import { centsToYuanInput, parseYuanToCents } from '../opsProductUtils';

export interface FlashSaleFormModalProps {
  mode: 'create' | 'edit';
  activity?: FlashSaleActivityDetail;
  onClose: () => void;
  onSuccess: (activity: FlashSaleActivity) => void | Promise<void>;
}

interface RowState {
  key: string;
  skuId: string;
  salePrice: string;
  stock: string;
  perUserLimit: string;
  allowCoupon: boolean;
}

export function FlashSaleFormModal({
  mode,
  activity,
  onClose,
  onSuccess,
}: FlashSaleFormModalProps) {
  const rowCounter = useRef(0);
  const nextKey = () => {
    rowCounter.current += 1;
    return `flash-row-${rowCounter.current}`;
  };
  const [name, setName] = useState(activity?.name ?? '');
  const [startAt, setStartAt] = useState(activity?.start_at ?? '');
  const [endAt, setEndAt] = useState(activity?.end_at ?? '');
  const [rows, setRows] = useState<RowState[]>(() => {
    const existing = activity?.items ?? [];
    if (existing.length > 0) {
      return existing.map((item) => ({
        key: item.id || nextKey(),
        skuId: item.sku_id ?? '',
        salePrice: centsToYuanInput(item.sale_price_cents),
        stock: String(item.activity_stock ?? ''),
        perUserLimit: String(item.per_user_limit ?? ''),
        allowCoupon: item.allow_coupon === true,
      }));
    }
    return [
      {
        key: nextKey(),
        skuId: '',
        salePrice: '',
        stock: '',
        perUserLimit: '',
        allowCoupon: false,
      },
    ];
  });
  const [validationError, setValidationError] = useState<string | null>(null);
  const payloadRef = useRef<FlashSaleCreateInput | FlashSaleUpdateInput | null>(null);

  const inventoryResource = useConsumerResource(
    'marketing:sku-options',
    async (signal) => {
      const page = await opsInventoryApi.listInventory({ page: 1, page_size: 100 }, { signal });
      return page.items ?? [];
    },
  );

  const skuOptions = (() => {
    const options = (inventoryResource.data ?? []).map((inventory) => ({
      value: inventory.sku_id,
      label: `${inventory.product_title || inventory.sku_code || inventory.sku_id}（${inventory.sku_code || inventory.sku_id}）`,
    }));
    const known = new Set(options.map((option) => option.value));
    for (const item of activity?.items ?? []) {
      if (item.sku_id && !known.has(item.sku_id)) {
        options.push({
          value: item.sku_id,
          label: item.product_title || item.sku_code || `SKU ${item.sku_id}`,
        });
        known.add(item.sku_id);
      }
    }
    return options;
  })();

  const action = useIdempotentAction(
    mode === 'create' ? 'ops:flash-sale:create' : `ops:flash-sale:update:${activity?.id ?? ''}`,
    (key) => {
      if (!payloadRef.current) throw new Error('missing flash sale payload');
      if (mode === 'create') {
        return opsMarketingApi.createFlashSale(
          payloadRef.current as FlashSaleCreateInput,
          key,
        );
      }
      if (!activity) throw new Error('missing flash sale activity');
      return opsMarketingApi.updateFlashSale(
        activity.id,
        payloadRef.current as FlashSaleUpdateInput,
        key,
      );
    },
  );

  const updateRow = (key: string, patch: Partial<RowState>) => {
    setRows((current) => current.map((row) => (row.key === key ? { ...row, ...patch } : row)));
  };

  const addRow = () => {
    setRows((current) => [
      ...current,
      { key: nextKey(), skuId: '', salePrice: '', stock: '', perUserLimit: '', allowCoupon: false },
    ]);
  };

  const removeRow = (key: string) => {
    setRows((current) => current.filter((row) => row.key !== key));
  };

  const buildPayload = (): {
    payload?: FlashSaleCreateInput | FlashSaleUpdateInput;
    error?: string;
  } => {
    const trimmedName = name.trim();
    if (!trimmedName) return { error: '请输入活动名称' };
    const trimmedStart = startAt.trim();
    const trimmedEnd = endAt.trim();
    if (!trimmedStart || !isValidDateTimeText(trimmedStart)) {
      return { error: '开始时间必须是合法的 ISO 8601 时间' };
    }
    if (!trimmedEnd || !isValidDateTimeText(trimmedEnd)) {
      return { error: '结束时间必须是合法的 ISO 8601 时间' };
    }
    if (Date.parse(trimmedStart) >= Date.parse(trimmedEnd)) {
      return { error: '开始时间必须早于结束时间' };
    }
    if (rows.length === 0) return { error: '至少需要一个活动商品' };
    const seenSkus = new Set<string>();
    const items = [];
    for (let index = 0; index < rows.length; index += 1) {
      const row = rows[index];
      const skuId = row.skuId.trim();
      if (!skuId) return { error: `第 ${index + 1} 行请选择 SKU` };
      if (seenSkus.has(skuId)) return { error: '活动商品不能重复' };
      seenSkus.add(skuId);
      const salePrice = parseYuanToCents(row.salePrice);
      if (salePrice === null) {
        return { error: `第 ${index + 1} 行秒杀价必须是非负金额（最多两位小数）` };
      }
      const stock = parsePositiveInt(row.stock);
      if (stock === null) {
        return { error: `第 ${index + 1} 行活动库存必须是正整数` };
      }
      const perUserLimit = parsePositiveInt(row.perUserLimit);
      if (perUserLimit === null) {
        return { error: `第 ${index + 1} 行每人限购必须是正整数` };
      }
      items.push({
        sku_id: skuId,
        sale_price_cents: salePrice,
        activity_stock: stock,
        per_user_limit: perUserLimit,
        allow_coupon: row.allowCoupon,
      });
    }
    if (mode === 'create') {
      return {
        payload: { name: trimmedName, start_at: trimmedStart, end_at: trimmedEnd, items },
      };
    }
    return {
      payload: {
        name: trimmedName,
        start_at: trimmedStart,
        end_at: trimmedEnd,
        items,
        ...(activity?.version != null ? { expected_version: activity.version } : {}),
      },
    };
  };

  const submit = async () => {
    if (action.pending) return;
    const built = buildPayload();
    if (built.error || !built.payload) {
      setValidationError(built.error ?? '请检查表单内容');
      return;
    }
    setValidationError(null);
    payloadRef.current = built.payload;
    const result = await action.run();
    if (result) await onSuccess(result);
  };

  return (
    <Modal
      open
      title={mode === 'create' ? '新建秒杀活动草稿' : '编辑秒杀活动条款'}
      onCancel={action.pending ? undefined : onClose}
      destroyOnHidden
      width={760}
      data-testid="flash-sale-form-modal"
      footer={
        <Space>
          <Button onClick={onClose} disabled={action.pending}>
            取消
          </Button>
          <Button
            type="primary"
            loading={action.pending}
            disabled={action.pending}
            data-testid="flash-sale-form-submit"
            onClick={() => void submit()}
          >
            {mode === 'create' ? '创建草稿' : '保存条款'}
          </Button>
        </Space>
      }
    >
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
          {mode === 'edit'
            ? '仅 DRAFT/REJECTED 可编辑；REJECTED 保存后回到 DRAFT，修改核心条款需重新提交发布审批；SCHEDULED/ACTIVE/PAUSED/ENDED 不可编辑。'
            : '创建后为 DRAFT 草稿；发布/加库存/暂停/恢复/结束只能通过审批或确认动作。'}
        </Typography.Paragraph>
        {validationError ? (
          <Alert
            type="warning"
            showIcon
            message={validationError}
            data-testid="flash-sale-form-validation-error"
          />
        ) : null}
        {action.error ? (
          <Alert
            type="error"
            showIcon
            message="保存秒杀活动失败"
            description={errorMessage(action.error)}
            data-testid="flash-sale-form-error"
          />
        ) : null}
        {inventoryResource.error ? (
          <Alert
            type="warning"
            showIcon
            message="SKU 列表加载失败"
            description={errorMessage(inventoryResource.error)}
            action={
              <Button size="small" onClick={inventoryResource.retry}>
                重试
              </Button>
            }
            data-testid="flash-sale-sku-options-error"
          />
        ) : null}
        <div>
          <Typography.Text strong>活动名称（必填）</Typography.Text>
          <Input
            aria-label="活动名称"
            data-testid="flash-sale-name"
            value={name}
            disabled={action.pending}
            onChange={(event) => setName(event.target.value)}
            style={{ marginTop: 4 }}
          />
        </div>
        <Space wrap align="start" style={{ width: '100%' }}>
          <div style={{ flex: 1, minWidth: 280 }}>
            <Typography.Text strong>开始时间（必填，ISO 8601）</Typography.Text>
            <Input
              aria-label="活动开始时间"
              data-testid="flash-sale-start-at"
              placeholder="2027-01-01T00:00:00Z"
              value={startAt}
              disabled={action.pending}
              onChange={(event) => setStartAt(event.target.value)}
              style={{ marginTop: 4 }}
            />
          </div>
          <div style={{ flex: 1, minWidth: 280 }}>
            <Typography.Text strong>结束时间（必填，ISO 8601）</Typography.Text>
            <Input
              aria-label="活动结束时间"
              data-testid="flash-sale-end-at"
              placeholder="2027-01-01T02:00:00Z"
              value={endAt}
              disabled={action.pending}
              onChange={(event) => setEndAt(event.target.value)}
              style={{ marginTop: 4 }}
            />
          </div>
        </Space>

        <Space direction="vertical" size="small" style={{ width: '100%' }}>
          <Space wrap>
            <Typography.Text strong>活动商品（至少一个，SKU 不重复）</Typography.Text>
            <Button size="small" data-testid="flash-sale-add-item" disabled={action.pending} onClick={addRow}>
              新增商品
            </Button>
          </Space>
          {rows.map((row, index) => (
            <div
              key={row.key}
              data-testid={`flash-sale-item-row-${index}`}
              style={{ padding: 10, border: '1px solid #f0f0f0', borderRadius: 6 }}
            >
              <Space direction="vertical" size="small" style={{ width: '100%' }}>
                <Select
                  aria-label={`活动商品 SKU ${index + 1}`}
                  data-testid={`flash-sale-sku-${index}`}
                  placeholder="请选择 SKU"
                  value={row.skuId || undefined}
                  loading={inventoryResource.loading}
                  options={skuOptions}
                  showSearch
                  optionFilterProp="label"
                  disabled={action.pending}
                  onChange={(value: string) => updateRow(row.key, { skuId: value })}
                  style={{ width: '100%' }}
                />
                <Space wrap>
                  <Input
                    aria-label={`秒杀价 ${index + 1}`}
                    data-testid={`flash-sale-price-${index}`}
                    placeholder="秒杀价（元）"
                    value={row.salePrice}
                    disabled={action.pending}
                    onChange={(event) => updateRow(row.key, { salePrice: event.target.value })}
                    style={{ width: 140 }}
                  />
                  <Input
                    aria-label={`活动库存 ${index + 1}`}
                    data-testid={`flash-sale-stock-${index}`}
                    placeholder="活动库存（正整数）"
                    value={row.stock}
                    disabled={action.pending}
                    onChange={(event) => updateRow(row.key, { stock: event.target.value })}
                    style={{ width: 160 }}
                  />
                  <Input
                    aria-label={`每人限购 ${index + 1}`}
                    data-testid={`flash-sale-limit-${index}`}
                    placeholder="每人限购（正整数）"
                    value={row.perUserLimit}
                    disabled={action.pending}
                    onChange={(event) =>
                      updateRow(row.key, { perUserLimit: event.target.value })
                    }
                    style={{ width: 160 }}
                  />
                  <Checkbox
                    aria-label={`允许叠加优惠券 ${index + 1}`}
                    data-testid={`flash-sale-allow-coupon-${index}`}
                    checked={row.allowCoupon}
                    disabled={action.pending}
                    onChange={(event) =>
                      updateRow(row.key, { allowCoupon: event.target.checked })
                    }
                  >
                    允许叠加优惠券
                  </Checkbox>
                  {rows.length > 1 ? (
                    <Button
                      size="small"
                      danger
                      data-testid={`flash-sale-remove-item-${index}`}
                      disabled={action.pending}
                      onClick={() => removeRow(row.key)}
                    >
                      移除
                    </Button>
                  ) : null}
                </Space>
              </Space>
            </div>
          ))}
        </Space>
      </Space>
    </Modal>
  );
}
