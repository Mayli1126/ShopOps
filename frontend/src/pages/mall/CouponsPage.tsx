import { useCallback, useMemo, useState } from 'react';
import { Alert, Button, Card, Pagination, Select, Space, Tag, Typography } from 'antd';
import { Link, useSearchParams } from 'react-router-dom';
import { errorMessage, isApiError } from '@/api/errors';
import { mallMarketingApi, type CouponDetail } from '@/api/marketing';
import type { UserCoupon } from '@/api/types';
import { useAuthStore } from '@/auth/authStore';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { StateView } from '@/components/states/StateView';
import { ConsumerStoreSelector } from '@/pages/consumer/components/ConsumerStoreSelector';
import { useConsumerResource } from '@/pages/consumer/useConsumerResource';
import { formatDateTime, formatPriceCents } from '@/pages/consumer/consumerUtils';
import {
  MARKETING_SORT_OPTIONS,
  buildStoreMarketingParams,
  couponBenefitText,
  couponRemainingQuantity,
  couponScopeLabel,
  couponThresholdText,
  couponTypeLabel,
  couponStatusColor,
  couponStatusLabel,
  parseStoreMarketingParams,
  type StoreMarketingUrlState,
} from '@/pages/ops/marketingUtils';
import { usePageTitle } from './usePageTitle';

function ClaimCouponButton({
  couponId,
  onClaimed,
}: {
  couponId: string;
  onClaimed: (userCoupon: UserCoupon) => void | Promise<void>;
}) {
  const action = useIdempotentAction(`coupon:claim:${couponId}`, (key) =>
    mallMarketingApi.claimCoupon(couponId, key),
  );

  const run = async () => {
    if (action.pending) return;
    const result = await action.run();
    if (result) await onClaimed(result);
  };

  return (
    <Space direction="vertical" size="small" align="start">
      <Button
        type="primary"
        loading={action.pending}
        disabled={action.pending}
        data-testid={`claim-coupon-${couponId}`}
        onClick={() => void run()}
      >
        领取
      </Button>
      {action.error ? (
        <Alert
          type="error"
          showIcon
          message={errorMessage(action.error)}
          data-testid={`claim-coupon-error-${couponId}`}
        />
      ) : null}
    </Space>
  );
}

export function CouponsPage() {
  usePageTitle('优惠券中心 - ShopOps 商城', '查看当前店铺可领取的优惠券并领取到我的券。');
  const [searchParams, setSearchParams] = useSearchParams();
  const searchKey = searchParams.toString();
  const state = useMemo(
    () => parseStoreMarketingParams(new URLSearchParams(searchKey)),
    [searchKey],
  );
  const authStatus = useAuthStore((store) => store.status);
  const [notice, setNotice] = useState<string | null>(null);
  const storeId = state.storeId;

  const resource = useConsumerResource(
    storeId
      ? `mall-coupons:${storeId}:${state.page}:${state.pageSize}:${state.sort}`
      : '',
    (signal) =>
      mallMarketingApi.listCoupons(
        {
          store_id: storeId,
          page: state.page,
          page_size: state.pageSize,
          sort: state.sort,
        },
        { signal },
      ),
  );

  const update = useCallback(
    (patch: Partial<StoreMarketingUrlState>) => {
      setSearchParams(buildStoreMarketingParams({ ...state, ...patch }));
    },
    [setSearchParams, state],
  );

  if (!storeId) {
    return (
      <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="coupons-page">
        <div>
          <Typography.Title level={2}>优惠券中心</Typography.Title>
          <Typography.Paragraph type="secondary">
            请选择店铺查看当前可领取的优惠券。
          </Typography.Paragraph>
        </div>
        <ConsumerStoreSelector
          value=""
          onChange={(nextStoreId) => update({ storeId: nextStoreId, page: 1 })}
        />
      </Space>
    );
  }

  if (resource.loading && !resource.data) {
    return <StateView kind="loading" description="正在加载可领取优惠券…" />;
  }

  if (resource.error && !resource.data) {
    return (
      <StateView
        kind="error"
        title="优惠券加载失败"
        description={errorMessage(resource.error)}
        error={isApiError(resource.error) ? resource.error : resource.error instanceof Error ? resource.error : null}
        onRetry={resource.retry}
      />
    );
  }

  const coupons = resource.data?.items ?? [];
  const total = resource.data?.total ?? 0;
  const nextPath = `/coupons?store_id=${encodeURIComponent(storeId)}`;

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="coupons-page">
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap' }}>
        <div>
          <Typography.Title level={2}>优惠券中心</Typography.Title>
          <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
            当前店铺：{storeId}；仅展示当前可领取的 ACTIVE 优惠券，领取与限领以后端校验为准。
          </Typography.Paragraph>
        </div>
        <Space wrap>
          <Select
            aria-label="排序方式"
            value={state.sort}
            options={[...MARKETING_SORT_OPTIONS]}
            onChange={(sort: '-created_at' | 'created_at') => update({ sort })}
            style={{ minWidth: 140 }}
          />
          <Link to="/my-coupons">
            <Button type="primary" data-testid="go-my-coupons">
              我的券
            </Button>
          </Link>
        </Space>
      </div>

      {notice ? (
        <Alert
          type="success"
          showIcon
          message={notice}
          description={
            <Link to="/my-coupons" data-testid="coupon-my-coupons-link">
              前往“我的券”查看
            </Link>
          }
          data-testid="coupon-claim-notice"
        />
      ) : null}

      {coupons.length === 0 ? (
        <StateView
          kind="empty"
          title="暂无可领取优惠券"
          description="当前店铺暂无活动中的可领取优惠券。"
        />
      ) : (
        <Space direction="vertical" size="middle" style={{ width: '100%' }}>
          {coupons.map((coupon: CouponDetail) => {
            const remaining = couponRemainingQuantity(coupon);
            const claimNext = `/login?next=${encodeURIComponent(nextPath)}`;
            return (
              <Card key={coupon.id} size="small" data-testid={`coupon-card-${coupon.id}`}>
                <div
                  style={{
                    display: 'flex',
                    justifyContent: 'space-between',
                    gap: 16,
                    flexWrap: 'wrap',
                  }}
                >
                  <Space direction="vertical" size="small" style={{ flex: 1, minWidth: 260 }}>
                    <Space wrap>
                      <Tag color={couponStatusColor(coupon.status)}>
                        {couponStatusLabel(coupon.status)}
                      </Tag>
                      <Tag>{couponTypeLabel(coupon.coupon_type)}</Tag>
                      <Typography.Text strong>{coupon.name}</Typography.Text>
                    </Space>
                    <Space wrap size="middle">
                      <Typography.Text>{couponThresholdText(coupon.threshold_cents)}</Typography.Text>
                      <Typography.Text>{couponBenefitText(coupon)}</Typography.Text>
                      <Typography.Text type="secondary">
                        适用：{couponScopeLabel(coupon.scope_type)}
                        {coupon.scope_ids_json && coupon.scope_ids_json.length > 0
                          ? `（${coupon.scope_ids_json.length} 个商品）`
                          : ''}
                      </Typography.Text>
                    </Space>
                    <Space wrap size="middle">
                      <Typography.Text type="secondary">
                        领取时间：{formatDateTime(coupon.claim_start_at)} ~{' '}
                        {formatDateTime(coupon.claim_end_at)}
                      </Typography.Text>
                      <Typography.Text type="secondary">
                        使用时间：{formatDateTime(coupon.use_start_at)} ~{' '}
                        {formatDateTime(coupon.use_end_at)}
                      </Typography.Text>
                    </Space>
                    <Space wrap size="middle">
                      <Typography.Text data-testid={`coupon-remaining-${coupon.id}`}>
                        剩余可领：{remaining}
                      </Typography.Text>
                      <Typography.Text type="secondary">
                        总量：{coupon.total_quantity}
                      </Typography.Text>
                      <Typography.Text type="secondary">
                        已领：{coupon.claimed_quantity}
                      </Typography.Text>
                      <Typography.Text type="secondary">
                        每人限领：{coupon.per_user_limit ?? '—'}
                      </Typography.Text>
                    </Space>
                  </Space>
                  <Space wrap align="start">
                    {remaining <= 0 ? (
                      <Button disabled data-testid={`claim-coupon-${coupon.id}`}>
                        已领完
                      </Button>
                    ) : authStatus !== 'authenticated' ? (
                      <Link to={claimNext}>
                        <Button data-testid={`login-to-claim-${coupon.id}`}>登录后领取</Button>
                      </Link>
                    ) : (
                      <ClaimCouponButton
                        couponId={coupon.id}
                        onClaimed={() => {
                          setNotice('优惠券领取成功，已刷新可领取列表；请前往“我的券”查看。');
                          resource.retry();
                        }}
                      />
                    )}
                  </Space>
                </div>
              </Card>
            );
          })}
        </Space>
      )}

      {total > 0 ? (
        <div style={{ display: 'flex', justifyContent: 'center' }}>
          <Pagination
            current={state.page}
            pageSize={state.pageSize}
            total={total}
            showSizeChanger={false}
            showTotal={(count) => `共 ${count} 张可领券`}
            onChange={(page) => update({ page })}
          />
        </div>
      ) : null}
    </Space>
  );
}
