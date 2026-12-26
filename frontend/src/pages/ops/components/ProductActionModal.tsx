import { useRef, useState } from 'react';
import { Alert, Button, Input, Modal, Select, Space, Tag, Typography } from 'antd';
import { errorMessage } from '@/api/errors';
import { opsActionsApi, type ActionProposalInput } from '@/api/opsActions';
import type {
  ActionProposalResponse,
  OpsProductDetail,
  Product,
  ProductVersion,
} from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { formatPriceCents, formatSkuSpecs } from '@/pages/consumer/consumerUtils';
import {
  centsToYuanInput,
  formatSnapshotJson,
  parseYuanToCents,
  productVersionSourceLabel,
  sortProductVersionsDesc,
} from '../opsProductUtils';

export type ProductActionKind = 'publish' | 'price' | 'offline' | 'rollback';

export interface ProductActionModalProps {
  kind: ProductActionKind;
  product: Product | OpsProductDetail;
  versions?: ProductVersion[];
  onClose: () => void;
  onSuccess: (proposal: ActionProposalResponse) => void | Promise<void>;
}

const ACTION_LABELS: Record<ProductActionKind, string> = {
  publish: '发布商品审批',
  price: '商品改价审批',
  offline: '商品下架审批',
  rollback: '商品版本回滚审批',
};

const ACTION_TYPES: Record<ProductActionKind, string> = {
  publish: 'PUBLISH_PRODUCT',
  price: 'UPDATE_PRODUCT_PRICE',
  offline: 'OFFLINE_PRODUCT',
  rollback: 'ROLLBACK_PRODUCT_VERSION',
};

const SUBMIT_LABELS: Record<ProductActionKind, string> = {
  publish: '提交发布审批',
  price: '提交改价审批',
  offline: '提交下架审批',
  rollback: '提交回滚审批',
};

function truncateSummary(text: string): string {
  return text.length > 512 ? text.slice(0, 512) : text;
}

export function ProductActionModal({
  kind,
  product,
  versions = [],
  onClose,
  onSuccess,
}: ProductActionModalProps) {
  const productSkus = product.skus ?? [];
  const [priceInputs, setPriceInputs] = useState<Record<string, string>>(() =>
    Object.fromEntries(productSkus.map((sku) => [sku.id, centsToYuanInput(sku.price_cents)])),
  );
  const [targetVersionNo, setTargetVersionNo] = useState<number | undefined>(undefined);
  const [validationError, setValidationError] = useState<string | null>(null);
  const payloadRef = useRef<ActionProposalInput | null>(null);

  const action = useIdempotentAction(`ops:product:action:${kind}:${product.id}`, (key) => {
    if (!payloadRef.current) throw new Error('missing action proposal payload');
    return opsActionsApi.createProposal(payloadRef.current, key);
  });

  const sortedVersions = sortProductVersionsDesc(versions);
  const rollbackOptions = sortedVersions
    .filter((version) => version.version_no !== product.current_version_no)
    .map((version) => ({
      value: version.version_no,
      label: `v${version.version_no} · ${productVersionSourceLabel(version.source)}`,
    }));

  const buildPayload = (): { payload?: ActionProposalInput; error?: string } => {
    if (kind === 'publish') {
      return {
        payload: {
          action_type: ACTION_TYPES.publish,
          approval_mode: 'APPROVAL',
          params: { product_id: product.id },
          summary: truncateSummary(`提交商品发布审批：${product.title}（v${product.current_version_no}）`),
        },
      };
    }
    if (kind === 'offline') {
      return {
        payload: {
          action_type: ACTION_TYPES.offline,
          approval_mode: 'APPROVAL',
          params: { product_id: product.id },
          summary: truncateSummary(`提交商品下架审批：${product.title}`),
        },
      };
    }
    if (kind === 'price') {
      if (productSkus.length === 0) {
        return { error: '当前商品没有可改价的 SKU' };
      }
      const changedPrices: Record<string, number> = {};
      for (const sku of productSkus) {
        const raw = priceInputs[sku.id] ?? '';
        const cents = parseYuanToCents(raw);
        if (cents === null) {
          return { error: `SKU ${sku.sku_code} 的新价格必须是非负金额（最多两位小数）` };
        }
        if (cents !== sku.price_cents) {
          changedPrices[sku.id] = cents;
        }
      }
      if (Object.keys(changedPrices).length === 0) {
        return { error: '请至少修改一个 SKU 的价格' };
      }
      return {
        payload: {
          action_type: ACTION_TYPES.price,
          approval_mode: 'APPROVAL',
          params: { product_id: product.id, sku_prices: changedPrices },
          summary: truncateSummary(`提交商品改价审批：${product.title}`),
        },
      };
    }
    if (targetVersionNo === undefined) {
      return { error: '请选择要回滚的目标版本' };
    }
    if (!sortedVersions.some((version) => version.version_no === targetVersionNo)) {
      return { error: '目标版本不在版本历史中' };
    }
    return {
      payload: {
        action_type: ACTION_TYPES.rollback,
        approval_mode: 'APPROVAL',
        params: { product_id: product.id, target_version_no: targetVersionNo },
        summary: truncateSummary(
          `提交商品版本回滚审批：${product.title} → v${targetVersionNo}`,
        ),
      },
    };
  };

  const submit = async () => {
    if (action.pending) return;
    const built = buildPayload();
    if (built.error || !built.payload) {
      setValidationError(built.error ?? '请检查操作参数');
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
      title={ACTION_LABELS[kind]}
      onCancel={action.pending ? undefined : onClose}
      destroyOnHidden
      width={640}
      data-testid="product-action-modal"
      footer={
        <Space>
          <Button onClick={onClose} disabled={action.pending}>
            取消
          </Button>
          <Button
            type="primary"
            danger={kind === 'offline'}
            loading={action.pending}
            disabled={action.pending}
            data-testid="product-action-submit"
            onClick={() => void submit()}
          >
            {SUBMIT_LABELS[kind]}
          </Button>
        </Space>
      }
    >
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <Alert
          type="info"
          showIcon
          message="该操作只创建审批提案，不会直接修改商品状态或线上数据；审批通过后由后端领域执行，最终结果以审批中心为准。"
        />
        {validationError ? (
          <Alert
            type="warning"
            showIcon
            message={validationError}
            data-testid="product-action-validation-error"
          />
        ) : null}
        {action.error ? (
          <Alert
            type="error"
            showIcon
            message={`${ACTION_LABELS[kind]}提交失败`}
            description={errorMessage(action.error)}
            data-testid="product-action-error"
          />
        ) : null}

        <Space wrap>
          <Typography.Text strong>商品：{product.title}</Typography.Text>
          <Tag>v{product.current_version_no}</Tag>
          <Typography.Text type="secondary">SPU：{product.spu_code}</Typography.Text>
        </Space>

        {kind === 'publish' ? (
          <Typography.Paragraph style={{ marginBottom: 0 }}>
            将向后端提交 PUBLISH_PRODUCT 审批提案；合规必须为 PASS（当前：
            {product.compliance_status ?? '未检查'}）。提交后商品进入待审批状态，审批通过后执行发布。
          </Typography.Paragraph>
        ) : null}

        {kind === 'offline' ? (
          <Typography.Paragraph style={{ marginBottom: 0 }}>
            将向后端提交 OFFLINE_PRODUCT 审批提案；审批通过后商品下架，线上不可购买。
          </Typography.Paragraph>
        ) : null}

        {kind === 'price' ? (
          <Space direction="vertical" size="small" style={{ width: '100%' }}>
            <Typography.Text strong>已上架 SKU 改价（只提交发生变化的 SKU，单位：元）</Typography.Text>
            {productSkus.length === 0 ? (
              <Alert type="warning" showIcon message="当前商品没有 SKU，无法改价。" />
            ) : (
              productSkus.map((sku) => (
                <div
                  key={sku.id}
                  data-testid={`price-row-${sku.id}`}
                  style={{ padding: 10, border: '1px solid #f0f0f0', borderRadius: 6 }}
                >
                  <Space direction="vertical" size={4} style={{ width: '100%' }}>
                    <Space wrap>
                      <Typography.Text strong>{sku.sku_code}</Typography.Text>
                      <Tag>当前价格：{formatPriceCents(sku.price_cents)}</Tag>
                      {formatSkuSpecs(sku.spec_json).map((spec) => (
                        <Tag key={spec.label}>
                          {spec.label}：{spec.value}
                        </Tag>
                      ))}
                    </Space>
                    <Input
                      aria-label={`SKU ${sku.sku_code} 新价格`}
                      data-testid={`price-input-${sku.id}`}
                      placeholder="新价格（元，最多两位小数）"
                      value={priceInputs[sku.id] ?? ''}
                      disabled={action.pending}
                      onChange={(event) =>
                        setPriceInputs((current) => ({
                          ...current,
                          [sku.id]: event.target.value,
                        }))
                      }
                      style={{ width: 240 }}
                    />
                  </Space>
                </div>
              ))
            )}
          </Space>
        ) : null}

        {kind === 'rollback' ? (
          <Space direction="vertical" size="small" style={{ width: '100%' }}>
            <Typography.Text strong>选择要回滚到的历史版本</Typography.Text>
            {rollbackOptions.length === 0 ? (
              <Alert
                type="warning"
                showIcon
                message="暂无可回滚的其他历史版本。"
                data-testid="rollback-no-versions"
              />
            ) : (
              <Select
                aria-label="回滚目标版本"
                data-testid="rollback-target-select"
                placeholder="请选择目标版本"
                value={targetVersionNo}
                options={rollbackOptions}
                disabled={action.pending}
                onChange={(value: number) => setTargetVersionNo(value)}
                style={{ width: '100%' }}
              />
            )}
            <Typography.Text type="secondary">
              回滚操作只创建 ROLLBACK_PRODUCT_VERSION 审批提案；审批通过后由后端创建新版本，不覆盖历史快照。
            </Typography.Text>
            {sortedVersions.length > 0 ? (
              <pre
                data-testid="rollback-versions-preview"
                style={{
                  margin: 0,
                  padding: 8,
                  background: '#fafafa',
                  borderRadius: 6,
                  maxHeight: 160,
                  overflow: 'auto',
                  whiteSpace: 'pre-wrap',
                }}
              >
                {formatSnapshotJson(
                  sortedVersions.map((version) => ({
                    version_no: version.version_no,
                    source: version.source,
                  })),
                )}
              </pre>
            ) : null}
          </Space>
        ) : null}
      </Space>
    </Modal>
  );
}
