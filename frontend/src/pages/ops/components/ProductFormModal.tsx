import { useRef, useState } from 'react';
import { Alert, Button, Checkbox, Input, Modal, Space, Typography } from 'antd';
import { errorMessage } from '@/api/errors';
import {
  opsProductsApi,
  type ProductCreateInput,
  type ProductSkuInput,
  type ProductUpdateInput,
} from '@/api/opsProducts';
import type { Product, ProductSku } from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { isSafeImageUrl } from '@/pages/consumer/logisticsUtils';
import {
  centsToYuanInput,
  isUuid,
  parseJsonObjectText,
  parseLines,
  parseYuanToCents,
} from '../opsProductUtils';

export interface ProductFormModalProps {
  mode: 'create' | 'edit';
  product?: Product;
  onClose: () => void;
  onSuccess: (product: Product) => void | Promise<void>;
}

interface SkuRow {
  key: string;
  sku_id?: string;
  sku_code: string;
  price: string;
  cost: string;
  active: boolean;
  spec: string;
}

function skuToRow(sku: ProductSku, key: string): SkuRow {
  return {
    key: sku.id,
    sku_id: sku.id,
    sku_code: sku.sku_code ?? '',
    price: centsToYuanInput(sku.price_cents),
    cost: centsToYuanInput(sku.cost_cents),
    active: sku.status !== 'INACTIVE',
    spec: sku.spec_json && Object.keys(sku.spec_json).length > 0
      ? JSON.stringify(sku.spec_json)
      : '',
  };
}

function blankSkuRow(key: string): SkuRow {
  return {
    key,
    sku_code: '',
    price: '',
    cost: '',
    active: true,
    spec: '',
  };
}

export function ProductFormModal({
  mode,
  product,
  onClose,
  onSuccess,
}: ProductFormModalProps) {
  const rowCounter = useRef(0);
  const nextRowKey = () => {
    rowCounter.current += 1;
    return `sku-row-new-${rowCounter.current}`;
  };
  const [spuCode, setSpuCode] = useState(product?.spu_code ?? '');
  const [categoryId, setCategoryId] = useState(product?.category_id ?? '');
  const [title, setTitle] = useState(product?.title ?? '');
  const [brand, setBrand] = useState(product?.brand ?? '');
  const [description, setDescription] = useState(product?.description ?? '');
  const [sellingPointsText, setSellingPointsText] = useState(
    (product?.selling_points_json ?? []).join('\n'),
  );
  const [imagesText, setImagesText] = useState((product?.images_json ?? []).join('\n'));
  const [skus, setSkus] = useState<SkuRow[]>(() => {
    const existing = product?.skus ?? [];
    if (existing.length > 0) {
      return existing.map((sku) => skuToRow(sku, sku.id || nextRowKey()));
    }
    return [blankSkuRow(nextRowKey())];
  });
  const [validationError, setValidationError] = useState<string | null>(null);
  const payloadRef = useRef<ProductCreateInput | ProductUpdateInput | null>(null);

  const action = useIdempotentAction(
    mode === 'create' ? 'ops:product:create' : `ops:product:edit:${product?.id ?? ''}`,
    (idempotencyKey) => {
      if (!payloadRef.current) throw new Error('missing product payload');
      if (mode === 'create') {
        return opsProductsApi.create(
          payloadRef.current as ProductCreateInput,
          idempotencyKey,
        );
      }
      if (!product) throw new Error('missing product');
      return opsProductsApi.update(
        product.id,
        payloadRef.current as ProductUpdateInput,
        idempotencyKey,
      );
    },
  );

  const updateSku = (key: string, patch: Partial<SkuRow>) => {
    setSkus((current) =>
      current.map((row) => (row.key === key ? { ...row, ...patch } : row)),
    );
  };

  const addSku = () => {
    setSkus((current) => [...current, blankSkuRow(nextRowKey())]);
  };

  const removeSku = (key: string) => {
    setSkus((current) => current.filter((row) => row.key !== key));
  };

  const buildPayload = (): { payload?: ProductCreateInput | ProductUpdateInput; error?: string } => {
    const trimmedTitle = title.trim();
    if (!trimmedTitle) return { error: '请输入商品标题' };

    if (mode === 'create') {
      if (!spuCode.trim()) return { error: '请输入 SPU 编码' };
      if (!categoryId.trim()) return { error: '请输入类目 ID' };
      if (!isUuid(categoryId)) return { error: '类目 ID 必须是合法的 UUID' };
    }

    const sellingPoints = parseLines(sellingPointsText);
    const images = parseLines(imagesText);
    for (const image of images) {
      if (!isSafeImageUrl(image)) {
        return { error: '图片地址仅支持 http(s):// 或站内安全相对路径' };
      }
    }

    if (skus.length === 0) return { error: '至少需要一个 SKU' };
    const seenCodes = new Set<string>();
    const skuInputs: ProductSkuInput[] = [];
    for (let index = 0; index < skus.length; index += 1) {
      const row = skus[index];
      const skuCode = row.sku_code.trim();
      if (!skuCode) return { error: `第 ${index + 1} 行 SKU 编码必填` };
      if (seenCodes.has(skuCode)) return { error: `SKU 编码重复：${skuCode}` };
      seenCodes.add(skuCode);
      const priceCents = parseYuanToCents(row.price);
      if (priceCents === null) {
        return { error: `第 ${index + 1} 行价格必须是非负金额（最多两位小数）` };
      }
      const costCents = parseYuanToCents(row.cost);
      if (costCents === null) {
        return { error: `第 ${index + 1} 行成本必须是非负金额（最多两位小数）` };
      }
      const spec = parseJsonObjectText(row.spec);
      if (spec.error) {
        return { error: `第 ${index + 1} 行规格必须是合法的 JSON 对象` };
      }
      skuInputs.push({
        ...(row.sku_id ? { sku_id: row.sku_id } : {}),
        sku_code: skuCode,
        spec: spec.value,
        price_cents: priceCents,
        cost_cents: costCents,
        active: row.active,
      });
    }

    if (mode === 'create') {
      return {
        payload: {
          spu_code: spuCode.trim(),
          category_id: categoryId.trim(),
          title: trimmedTitle,
          brand: brand.trim() || null,
          description: description.trim() || null,
          selling_points: sellingPoints.length > 0 ? sellingPoints : null,
          images: images.length > 0 ? images : null,
          skus: skuInputs,
        },
      };
    }

    return {
      payload: {
        title: trimmedTitle,
        brand: brand.trim() || null,
        description: description.trim() || null,
        selling_points: sellingPoints.length > 0 ? sellingPoints : null,
        images: images.length > 0 ? images : null,
        skus: skuInputs,
        ...(product?.version != null ? { expected_version: product.version } : {}),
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
      title={mode === 'create' ? '新建商品草稿' : '编辑商品草稿'}
      onCancel={action.pending ? undefined : onClose}
      destroyOnHidden
      width={760}
      data-testid="product-form-modal"
      footer={
        <Space>
          <Button onClick={onClose} disabled={action.pending}>
            取消
          </Button>
          <Button
            type="primary"
            loading={action.pending}
            disabled={action.pending}
            data-testid="product-form-submit"
            onClick={() => void submit()}
          >
            {mode === 'create' ? '创建草稿' : '保存草稿'}
          </Button>
        </Space>
      }
    >
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        {mode === 'edit' ? (
          <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
            编辑将递增版本号并重置合规状态；DRAFT/PENDING_REVIEW/APPROVED/REJECTED/OFFLINE/PUBLISH_FAILED
            可编辑，ONLINE/PUBLISHING/DELETED 由后端拒绝。
          </Typography.Paragraph>
        ) : (
          <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
            创建后生成 DRAFT 商品、初始 SKU 与版本快照；价格/成本单位为元，提交时转换为分。
          </Typography.Paragraph>
        )}
        {validationError ? (
          <Alert
            type="warning"
            showIcon
            message={validationError}
            data-testid="product-form-validation-error"
          />
        ) : null}
        {action.error ? (
          <Alert
            type="error"
            showIcon
            message={mode === 'create' ? '创建商品草稿失败' : '保存商品草稿失败'}
            description={errorMessage(action.error)}
            data-testid="product-form-error"
          />
        ) : null}

        <Space wrap>
          {mode === 'create' ? (
            <>
              <div>
                <Typography.Text strong>SPU 编码（必填）</Typography.Text>
                <Input
                  aria-label="SPU 编码"
                  data-testid="product-spu-code"
                  value={spuCode}
                  disabled={action.pending}
                  onChange={(event) => setSpuCode(event.target.value)}
                  style={{ width: 220, marginTop: 4 }}
                />
              </div>
              <div>
                <Typography.Text strong>类目 ID（必填，UUID）</Typography.Text>
                <Input
                  aria-label="类目 ID"
                  data-testid="product-category-id"
                  value={categoryId}
                  disabled={action.pending}
                  onChange={(event) => setCategoryId(event.target.value)}
                  style={{ width: 300, marginTop: 4 }}
                />
              </div>
            </>
          ) : (
            <Typography.Text type="secondary">SPU 编码：{product?.spu_code ?? '—'}</Typography.Text>
          )}
        </Space>

        <div>
          <Typography.Text strong>商品标题（必填）</Typography.Text>
          <Input
            aria-label="商品标题"
            data-testid="product-title"
            value={title}
            disabled={action.pending}
            onChange={(event) => setTitle(event.target.value)}
            style={{ marginTop: 4 }}
          />
        </div>

        <Space wrap align="start" style={{ width: '100%' }}>
          <div>
            <Typography.Text strong>品牌（可选）</Typography.Text>
            <Input
              aria-label="品牌"
              data-testid="product-brand"
              value={brand}
              disabled={action.pending}
              onChange={(event) => setBrand(event.target.value)}
              style={{ width: 220, marginTop: 4 }}
            />
          </div>
          <div style={{ flex: 1, minWidth: 280 }}>
            <Typography.Text strong>商品描述（可选）</Typography.Text>
            <Input.TextArea
              aria-label="商品描述"
              data-testid="product-description"
              value={description}
              autoSize={{ minRows: 2, maxRows: 4 }}
              disabled={action.pending}
              onChange={(event) => setDescription(event.target.value)}
              style={{ marginTop: 4 }}
            />
          </div>
        </Space>

        <Space wrap align="start" style={{ width: '100%' }}>
          <div style={{ flex: 1, minWidth: 280 }}>
            <Typography.Text strong>卖点（可选，每行一条）</Typography.Text>
            <Input.TextArea
              aria-label="卖点"
              data-testid="product-selling-points"
              value={sellingPointsText}
              autoSize={{ minRows: 2, maxRows: 4 }}
              disabled={action.pending}
              onChange={(event) => setSellingPointsText(event.target.value)}
              style={{ marginTop: 4 }}
            />
          </div>
          <div style={{ flex: 1, minWidth: 280 }}>
            <Typography.Text strong>图片地址（可选，每行一个安全 URL）</Typography.Text>
            <Input.TextArea
              aria-label="图片地址"
              data-testid="product-images"
              placeholder="仅支持 http(s):// 或站内相对路径"
              value={imagesText}
              autoSize={{ minRows: 2, maxRows: 4 }}
              disabled={action.pending}
              onChange={(event) => setImagesText(event.target.value)}
              style={{ marginTop: 4 }}
            />
          </div>
        </Space>

        <Space direction="vertical" size="small" style={{ width: '100%' }}>
          <Space wrap>
            <Typography.Text strong>SKU 明细（至少一个）</Typography.Text>
            <Button
              size="small"
              data-testid="product-add-sku"
              disabled={action.pending}
              onClick={addSku}
            >
              新增 SKU
            </Button>
          </Space>
          {skus.map((row, index) => (
            <div
              key={row.key}
              data-testid={`product-sku-row-${index}`}
              style={{ padding: 10, border: '1px solid #f0f0f0', borderRadius: 6 }}
            >
              <Space direction="vertical" size="small" style={{ width: '100%' }}>
                <Space wrap>
                  <Input
                    aria-label={`SKU 编码 ${index + 1}`}
                    data-testid={`product-sku-code-${index}`}
                    placeholder="SKU 编码（必填）"
                    value={row.sku_code}
                    disabled={action.pending}
                    onChange={(event) => updateSku(row.key, { sku_code: event.target.value })}
                    style={{ width: 180 }}
                  />
                  <Input
                    aria-label={`SKU 价格 ${index + 1}`}
                    data-testid={`product-sku-price-${index}`}
                    placeholder="价格（元，必填）"
                    value={row.price}
                    disabled={action.pending}
                    onChange={(event) => updateSku(row.key, { price: event.target.value })}
                    style={{ width: 140 }}
                  />
                  <Input
                    aria-label={`SKU 成本 ${index + 1}`}
                    data-testid={`product-sku-cost-${index}`}
                    placeholder="成本（元，必填）"
                    value={row.cost}
                    disabled={action.pending}
                    onChange={(event) => updateSku(row.key, { cost: event.target.value })}
                    style={{ width: 140 }}
                  />
                  <Checkbox
                    aria-label={`SKU 启用 ${index + 1}`}
                    data-testid={`product-sku-active-${index}`}
                    checked={row.active}
                    disabled={action.pending}
                    onChange={(event) => updateSku(row.key, { active: event.target.checked })}
                  >
                    启用
                  </Checkbox>
                  {!row.sku_id && skus.length > 1 ? (
                    <Button
                      size="small"
                      danger
                      data-testid={`product-remove-sku-${index}`}
                      disabled={action.pending}
                      onClick={() => removeSku(row.key)}
                    >
                      移除
                    </Button>
                  ) : null}
                </Space>
                <Input
                  aria-label={`SKU 规格 ${index + 1}`}
                  data-testid={`product-sku-spec-${index}`}
                  placeholder='规格 JSON（可选，如 {"颜色":"蓝"}）'
                  value={row.spec}
                  disabled={action.pending}
                  onChange={(event) => updateSku(row.key, { spec: event.target.value })}
                />
              </Space>
            </div>
          ))}
        </Space>
      </Space>
    </Modal>
  );
}
