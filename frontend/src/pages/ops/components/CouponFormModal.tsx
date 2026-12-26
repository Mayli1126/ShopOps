import { useRef, useState } from 'react';
import { Alert, Button, Input, Modal, Select, Space, Typography } from 'antd';
import { errorMessage } from '@/api/errors';
import {
  opsMarketingApi,
  type CouponCreateInput,
  type CouponDetail,
  type CouponUpdateInput,
} from '@/api/marketing';
import type { Coupon, CouponScopeType, CouponType } from '@/api/types';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { isValidDateTimeText } from '../adsUtils';
import { parseNonNegativeInt, parsePositiveInt } from '../opsInventoryUtils';
import {
  centsToYuanInput,
  isUuid,
  parseYuanToCents,
} from '../opsProductUtils';
import {
  COUPON_SCOPE_LABELS,
  COUPON_SCOPE_TYPES,
  COUPON_TYPES,
  COUPON_TYPE_LABELS,
} from '../marketingUtils';

export interface CouponFormModalProps {
  mode: 'create' | 'edit';
  coupon?: CouponDetail;
  onClose: () => void;
  onSuccess: (coupon: Coupon) => void | Promise<void>;
}

const TYPE_OPTIONS = COUPON_TYPES.map((type) => ({
  value: type,
  label: COUPON_TYPE_LABELS[type],
}));
const SCOPE_OPTIONS = COUPON_SCOPE_TYPES.map((scope) => ({
  value: scope,
  label: COUPON_SCOPE_LABELS[scope],
}));

function validateWindow(
  start: string,
  end: string,
  label: string,
): string | null {
  const trimmedStart = start.trim();
  const trimmedEnd = end.trim();
  if (!trimmedStart || !isValidDateTimeText(trimmedStart)) {
    return `${label}开始时间必须是合法的 ISO 8601 时间`;
  }
  if (!trimmedEnd || !isValidDateTimeText(trimmedEnd)) {
    return `${label}结束时间必须是合法的 ISO 8601 时间`;
  }
  if (Date.parse(trimmedStart) >= Date.parse(trimmedEnd)) {
    return `${label}开始时间必须早于结束时间`;
  }
  return null;
}

export function CouponFormModal({
  mode,
  coupon,
  onClose,
  onSuccess,
}: CouponFormModalProps) {
  const [name, setName] = useState(coupon?.name ?? '');
  const [couponType, setCouponType] = useState<CouponType>(
    coupon?.coupon_type ?? 'AMOUNT_OFF',
  );
  const [threshold, setThreshold] = useState(
    coupon ? centsToYuanInput(coupon.threshold_cents ?? 0) : '0',
  );
  const [discountAmount, setDiscountAmount] = useState(
    coupon ? centsToYuanInput(coupon.discount_amount_cents) : '',
  );
  const [discountRate, setDiscountRate] = useState(
    coupon?.discount_rate_bps != null ? String(coupon.discount_rate_bps) : '',
  );
  const [maxDiscount, setMaxDiscount] = useState(
    coupon ? centsToYuanInput(coupon.max_discount_cents) : '',
  );
  const [scopeType, setScopeType] = useState<CouponScopeType>(
    coupon?.scope_type ?? 'ALL_STORE_PRODUCTS',
  );
  const [scopeIdsText, setScopeIdsText] = useState(
    (coupon?.scope_ids_json ?? []).join('\n'),
  );
  const [totalQuantity, setTotalQuantity] = useState(
    coupon ? String(coupon.total_quantity ?? '') : '',
  );
  const [perUserLimit, setPerUserLimit] = useState(
    coupon?.per_user_limit != null ? String(coupon.per_user_limit) : '',
  );
  const [claimStart, setClaimStart] = useState(coupon?.claim_start_at ?? '');
  const [claimEnd, setClaimEnd] = useState(coupon?.claim_end_at ?? '');
  const [useStart, setUseStart] = useState(coupon?.use_start_at ?? '');
  const [useEnd, setUseEnd] = useState(coupon?.use_end_at ?? '');
  const [validationError, setValidationError] = useState<string | null>(null);
  const payloadRef = useRef<CouponCreateInput | CouponUpdateInput | null>(null);

  const action = useIdempotentAction(
    mode === 'create' ? 'ops:coupon:create' : `ops:coupon:update:${coupon?.id ?? ''}`,
    (key) => {
      if (!payloadRef.current) throw new Error('missing coupon payload');
      if (mode === 'create') {
        return opsMarketingApi.createCoupon(payloadRef.current as CouponCreateInput, key);
      }
      if (!coupon) throw new Error('missing coupon');
      return opsMarketingApi.updateCoupon(
        coupon.id,
        payloadRef.current as CouponUpdateInput,
        key,
      );
    },
  );

  const buildPayload = (): {
    payload?: CouponCreateInput | CouponUpdateInput;
    error?: string;
  } => {
    const trimmedName = name.trim();
    if (!trimmedName) return { error: '请输入优惠券名称' };
    const thresholdCents = parseYuanToCents(threshold);
    if (thresholdCents === null) {
      return { error: '门槛金额必须是非负金额（最多两位小数）' };
    }

    let amountCents: number | null = null;
    let rateBps: number | null = null;
    let maxDiscountCents: number | null = null;
    if (couponType === 'AMOUNT_OFF') {
      amountCents = parseYuanToCents(discountAmount);
      if (amountCents === null) {
        return { error: '减免金额必须是非负金额（最多两位小数）' };
      }
    } else {
      rateBps = parseNonNegativeInt(discountRate);
      if (rateBps === null || rateBps > 10000) {
        return { error: '折扣率必须是 0-10000 的整数' };
      }
      if (maxDiscount.trim()) {
        maxDiscountCents = parseYuanToCents(maxDiscount);
        if (maxDiscountCents === null) {
          return { error: '最高减免金额必须是非负金额（最多两位小数）' };
        }
      }
    }

    let scopeIds: string[] = [];
    if (mode === 'create' && scopeType === 'PRODUCT_LIST') {
      scopeIds = scopeIdsText
        .split(/[\r\n,]+/)
        .map((entry) => entry.trim())
        .filter(Boolean);
      if (scopeIds.length === 0) {
        return { error: '指定商品范围需填写至少一个商品 UUID' };
      }
      if (scopeIds.some((entry) => !isUuid(entry))) {
        return { error: '商品 ID 必须是合法的 UUID' };
      }
    }

    const total = parsePositiveInt(totalQuantity);
    if (total === null) return { error: '发行总量必须是正整数' };
    const perLimit = parsePositiveInt(perUserLimit);
    if (perLimit === null) return { error: '每人限领必须是正整数' };

    const claimError = validateWindow(claimStart, claimEnd, '领取');
    if (claimError) return { error: claimError };
    const useError = validateWindow(useStart, useEnd, '使用');
    if (useError) return { error: useError };

    const common = {
      name: trimmedName,
      threshold_cents: thresholdCents,
      total_quantity: total,
      per_user_limit: perLimit,
      claim_start_at: claimStart.trim(),
      claim_end_at: claimEnd.trim(),
      use_start_at: useStart.trim(),
      use_end_at: useEnd.trim(),
    };

    if (mode === 'create') {
      return {
        payload: {
          ...common,
          coupon_type: couponType,
          scope_type: scopeType,
          ...(scopeType === 'PRODUCT_LIST' ? { scope_ids_json: scopeIds } : {}),
          ...(couponType === 'AMOUNT_OFF'
            ? { discount_amount_cents: amountCents ?? 0 }
            : { discount_rate_bps: rateBps ?? 0, max_discount_cents: maxDiscountCents }),
        },
      };
    }

    return {
      payload: {
        ...common,
        ...(couponType === 'AMOUNT_OFF'
          ? { discount_amount_cents: amountCents ?? 0 }
          : { discount_rate_bps: rateBps ?? 0 }),
        ...(coupon?.version != null ? { expected_version: coupon.version } : {}),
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

  const editing = mode === 'edit';

  return (
    <Modal
      open
      title={editing ? '编辑优惠券条款' : '新建优惠券草稿'}
      onCancel={action.pending ? undefined : onClose}
      destroyOnHidden
      width={760}
      data-testid="coupon-form-modal"
      footer={
        <Space>
          <Button onClick={onClose} disabled={action.pending}>
            取消
          </Button>
          <Button
            type="primary"
            loading={action.pending}
            disabled={action.pending}
            data-testid="coupon-form-submit"
            onClick={() => void submit()}
          >
            {editing ? '保存条款' : '创建草稿'}
          </Button>
        </Space>
      }
    >
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
          {editing
            ? '仅 DRAFT/REJECTED 可编辑；REJECTED 保存后回到 DRAFT，修改核心条款需重新提交发布审批；券类型/适用范围/封顶金额编辑时不可修改；ACTIVE/PAUSED/ENDED 不可修改核心条款。'
            : '创建后为 DRAFT 草稿；发布/增发行量只能通过 /api/ops/actions 审批动作，暂停/恢复/结束走人工直接端点。'}
        </Typography.Paragraph>
        {validationError ? (
          <Alert
            type="warning"
            showIcon
            message={validationError}
            data-testid="coupon-form-validation-error"
          />
        ) : null}
        {action.error ? (
          <Alert
            type="error"
            showIcon
            message="保存优惠券失败"
            description={errorMessage(action.error)}
            data-testid="coupon-form-error"
          />
        ) : null}
        <div>
          <Typography.Text strong>优惠券名称（必填）</Typography.Text>
          <Input
            aria-label="优惠券名称"
            data-testid="coupon-name"
            value={name}
            disabled={action.pending}
            onChange={(event) => setName(event.target.value)}
            style={{ marginTop: 4 }}
          />
        </div>
        <Space wrap align="start" style={{ width: '100%' }}>
          <div>
            <Typography.Text strong>券类型（必填）</Typography.Text>
            <Select
              aria-label="券类型"
              data-testid="coupon-type"
              value={couponType}
              options={TYPE_OPTIONS}
              disabled={action.pending || editing}
              onChange={(value: CouponType) => setCouponType(value)}
              style={{ width: 180, marginTop: 4 }}
            />
          </div>
          <div>
            <Typography.Text strong>门槛金额（元，必填）</Typography.Text>
            <Input
              aria-label="门槛金额（元）"
              data-testid="coupon-threshold"
              value={threshold}
              disabled={action.pending}
              onChange={(event) => setThreshold(event.target.value)}
              style={{ width: 180, marginTop: 4 }}
            />
          </div>
        </Space>

        {couponType === 'AMOUNT_OFF' ? (
          <div>
            <Typography.Text strong>减免金额（元，必填）</Typography.Text>
            <Input
              aria-label="减免金额（元）"
              data-testid="coupon-discount-amount"
              value={discountAmount}
              disabled={action.pending}
              onChange={(event) => setDiscountAmount(event.target.value)}
              style={{ width: 200, marginTop: 4 }}
            />
          </div>
        ) : (
          <Space wrap align="start" style={{ width: '100%' }}>
            <div>
              <Typography.Text strong>折扣率（basis points 0..10000，必填）</Typography.Text>
              <Input
                aria-label="折扣率（basis points）"
                data-testid="coupon-discount-rate"
                placeholder="如 9000 表示 9 折"
                value={discountRate}
                disabled={action.pending}
                onChange={(event) => setDiscountRate(event.target.value)}
                style={{ width: 240, marginTop: 4 }}
              />
            </div>
            <div>
              <Typography.Text strong>最高减免金额（元，可选）</Typography.Text>
              <Input
                aria-label="最高减免金额（元）"
                data-testid="coupon-max-discount"
                value={maxDiscount}
                disabled={action.pending || editing}
                onChange={(event) => setMaxDiscount(event.target.value)}
                style={{ width: 200, marginTop: 4 }}
              />
              {editing ? (
                <Typography.Text type="secondary" style={{ display: 'block', marginTop: 4 }}>
                  编辑时不可修改封顶金额
                </Typography.Text>
              ) : null}
            </div>
          </Space>
        )}

        <Space wrap align="start" style={{ width: '100%' }}>
          <div>
            <Typography.Text strong>适用范围（必填）</Typography.Text>
            <Select
              aria-label="适用范围"
              data-testid="coupon-scope-type"
              value={scopeType}
              options={SCOPE_OPTIONS}
              disabled={action.pending || editing}
              onChange={(value: CouponScopeType) => setScopeType(value)}
              style={{ width: 200, marginTop: 4 }}
            />
          </div>
          <div>
            <Typography.Text strong>发行总量（必填，正整数）</Typography.Text>
            <Input
              aria-label="发行总量"
              data-testid="coupon-total-quantity"
              value={totalQuantity}
              disabled={action.pending}
              onChange={(event) => setTotalQuantity(event.target.value)}
              style={{ width: 180, marginTop: 4 }}
            />
          </div>
          <div>
            <Typography.Text strong>每人限领（必填，正整数）</Typography.Text>
            <Input
              aria-label="每人限领"
              data-testid="coupon-per-user-limit"
              value={perUserLimit}
              disabled={action.pending}
              onChange={(event) => setPerUserLimit(event.target.value)}
              style={{ width: 180, marginTop: 4 }}
            />
          </div>
        </Space>

        {scopeType === 'PRODUCT_LIST' ? (
          <div>
            <Typography.Text strong>指定商品 ID 列表（每行/逗号分隔，UUID）</Typography.Text>
            <Input.TextArea
              aria-label="指定商品 ID 列表"
              data-testid="coupon-scope-ids"
              placeholder="每行一个商品 UUID"
              value={scopeIdsText}
              disabled={action.pending || editing}
              autoSize={{ minRows: 2, maxRows: 4 }}
              onChange={(event) => setScopeIdsText(event.target.value)}
              style={{ marginTop: 4 }}
            />
            {editing ? (
              <Typography.Text type="secondary">编辑时不可修改适用范围</Typography.Text>
            ) : null}
          </div>
        ) : null}

        <Space wrap align="start" style={{ width: '100%' }}>
          <div>
            <Typography.Text strong>领取开始时间（ISO 8601）</Typography.Text>
            <Input
              aria-label="领取开始时间"
              data-testid="coupon-claim-start"
              value={claimStart}
              disabled={action.pending}
              onChange={(event) => setClaimStart(event.target.value)}
              style={{ width: 230, marginTop: 4 }}
            />
          </div>
          <div>
            <Typography.Text strong>领取结束时间（ISO 8601）</Typography.Text>
            <Input
              aria-label="领取结束时间"
              data-testid="coupon-claim-end"
              value={claimEnd}
              disabled={action.pending}
              onChange={(event) => setClaimEnd(event.target.value)}
              style={{ width: 230, marginTop: 4 }}
            />
          </div>
        </Space>
        <Space wrap align="start" style={{ width: '100%' }}>
          <div>
            <Typography.Text strong>使用开始时间（ISO 8601）</Typography.Text>
            <Input
              aria-label="使用开始时间"
              data-testid="coupon-use-start"
              value={useStart}
              disabled={action.pending}
              onChange={(event) => setUseStart(event.target.value)}
              style={{ width: 230, marginTop: 4 }}
            />
          </div>
          <div>
            <Typography.Text strong>使用结束时间（ISO 8601）</Typography.Text>
            <Input
              aria-label="使用结束时间"
              data-testid="coupon-use-end"
              value={useEnd}
              disabled={action.pending}
              onChange={(event) => setUseEnd(event.target.value)}
              style={{ width: 230, marginTop: 4 }}
            />
          </div>
        </Space>
      </Space>
    </Modal>
  );
}
