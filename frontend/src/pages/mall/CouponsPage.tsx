import { useCallback, useEffect, useMemo, useState } from 'react';
import { ShopOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Pagination, Select, Space, Tag, Typography } from 'antd';
import { Link, useSearchParams } from 'react-router-dom';
import { catalogApi, isRequestAborted } from '@/api/catalog';
import { errorMessage, isApiError } from '@/api/errors';
import { mallMarketingApi, type CouponDetail } from '@/api/marketing';
import type { MallStore, UserCoupon } from '@/api/types';
import { useAuthStore } from '@/auth/authStore';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { StateView } from '@/components/states/StateView';
import { formatDateTime } from '@/pages/consumer/consumerUtils';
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

interface StoreCouponGroup {
  storeId: string;
  storeName: string;
  items: CouponDetail[];
  total: number;
}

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
    <Space direction="vertical" size="small" align="end">
      <Button
        type="primary"
        className="shopops-pill-btn"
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
  usePageTitle('优惠券中心 - ShopOps 商城', '汇总全站有可领取优惠券的店铺并一键领取。');
  const [searchParams, setSearchParams] = useSearchParams();
  const searchKey = searchParams.toString();
  const state = useMemo(
    () => parseStoreMarketingParams(new URLSearchParams(searchKey)),
    [searchKey],
  );
  const authStatus = useAuthStore((store) => store.status);
  const [notice, setNotice] = useState<string | null>(null);
  const storeId = state.storeId;

  const [groups, setGroups] = useState<StoreCouponGroup[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<unknown>(null);
  const [reloadSeq, setReloadSeq] = useState(0);

  const retry = useCallback(() => setReloadSeq((n) => n + 1), []);

  useEffect(() => {
    const controller = new AbortController();
    setLoading(true);
    setError(null);

    const load = async () => {
      let stores: MallStore[] = [];
      try {
        const storePage = await catalogApi.listStores(
          { page: 1, page_size: 100 },
          { signal: controller.signal },
        );
        stores = storePage.items ?? [];
      } catch (caught) {
        if (!storeId) throw caught;
      }

      const nameById = new Map(stores.map((s) => [s.id, s.name]));

      if (storeId) {
        const res = await mallMarketingApi.listCoupons(
          {
            store_id: storeId,
            page: state.page,
            page_size: state.pageSize,
            sort: state.sort,
          },
          { signal: controller.signal },
        );
        return [
          {
            storeId,
            storeName: nameById.get(storeId) ?? 'ShopOps 店铺',
            items: res.items ?? [],
            total: res.total ?? 0,
          },
        ];
      }

      if (stores.length === 0) return [];
      const fetched = await Promise.all(
        stores.map(async (store) => {
          const res = await mallMarketingApi.listCoupons(
            {
              store_id: store.id,
              page: 1,
              page_size: 50,
              sort: state.sort,
            },
            { signal: controller.signal },
          );
          return {
            storeId: store.id,
            storeName: store.name,
            items: res.items ?? [],
            total: res.total ?? 0,
          };
        }),
      );
      return fetched.filter((group) => group.items.length > 0);
    };

    load()
      .then((nextGroups) => {
        if (controller.signal.aborted) return;
        setGroups(nextGroups);
        setLoading(false);
      })
      .catch((caught) => {
        if (controller.signal.aborted || isRequestAborted(caught)) return;
        setError(caught);
        setLoading(false);
      });

    return () => controller.abort();
  }, [reloadSeq, state.page, state.pageSize, state.sort, storeId]);

  const update = useCallback(
    (patch: Partial<StoreMarketingUrlState>) => {
      setSearchParams(buildStoreMarketingParams({ ...state, ...patch }));
    },
    [setSearchParams, state],
  );

  if (loading && groups.length === 0) {
    return <StateView kind="loading" description="正在加载全站可领取优惠券…" />;
  }

  if (error && groups.length === 0) {
    return (
      <StateView
        kind="error"
        title="优惠券加载失败"
        description={errorMessage(error)}
        error={isApiError(error) ? error : error instanceof Error ? error : null}
        onRetry={retry}
      />
    );
  }

  const singleGroup = storeId ? groups[0] : undefined;
  const totalCouponCount = groups.reduce((sum, group) => sum + group.items.length, 0);

  return (
    <Space direction="vertical" size={28} style={{ width: '100%' }} data-testid="coupons-page">
      <div className="shopops-section-header" style={{ marginBottom: 0 }}>
        <div>
          <Typography.Title level={2} style={{ margin: 0, letterSpacing: '-0.02em' }}>
            优惠券中心
          </Typography.Title>
          <Typography.Text type="secondary" style={{ fontSize: 13 }}>
            {singleGroup
              ? `${singleGroup.storeName} · 仅展示当前可领取的 ACTIVE 优惠券，限领以后端校验为准。`
              : `已自动汇总全站 ${groups.length} 家有券店铺（共 ${totalCouponCount} 张可领券）。`}
          </Typography.Text>
        </div>
        <Space wrap>
          {storeId ? (
            <Button onClick={() => setSearchParams(new URLSearchParams())}>
              查看全部店铺优惠券
            </Button>
          ) : null}
          <Select
            aria-label="排序方式"
            value={state.sort}
            options={[...MARKETING_SORT_OPTIONS]}
            onChange={(sort: '-created_at' | 'created_at') => update({ sort })}
            style={{ minWidth: 140 }}
          />
          <Link to="/my-coupons">
            <Button type="primary" className="shopops-pill-btn" data-testid="go-my-coupons">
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

      {totalCouponCount === 0 ? (
        <StateView
          kind="empty"
          title="暂无可领取优惠券"
          description={storeId ? '当前店铺暂无活动中的可领取优惠券。' : '当前全站暂无活动中的可领取优惠券。'}
          action={
            <Link to="/">
              <Button type="primary" className="shopops-pill-btn">
                返回全站推荐
              </Button>
            </Link>
          }
        />
      ) : (
        <Space direction="vertical" size={28} style={{ width: '100%' }}>
          {groups.map((group) => {
            const nextPath = storeId
              ? `/coupons?store_id=${encodeURIComponent(group.storeId)}`
              : `/coupons`;
            return (
              <section key={group.storeId} data-testid={`coupon-store-${group.storeId}`}>
                <div
                  style={{
                    display: 'flex',
                    alignItems: 'center',
                    justifyContent: 'space-between',
                    marginBottom: 12,
                    paddingBottom: 8,
                    borderBottom: '1px solid #ececef',
                  }}
                >
                  <Link
                    to={`/?store_id=${encodeURIComponent(group.storeId)}`}
                    className="shopops-cart-store-link"
                  >
                    <ShopOutlined style={{ fontSize: 14, color: '#52525b' }} />
                    <span>{group.storeName}</span>
                  </Link>
                  <Typography.Text type="secondary" style={{ fontSize: 12 }} className="tabular-nums">
                    {group.items.length} 张可领
                  </Typography.Text>
                </div>

                <Space direction="vertical" size="middle" style={{ width: '100%' }}>
                  {group.items.map((coupon: CouponDetail) => {
                    const remaining = couponRemainingQuantity(coupon);
                    const claimNext = `/login?next=${encodeURIComponent(nextPath)}`;
                    return (
                      <Card key={coupon.id} size="small" data-testid={`coupon-card-${coupon.id}`}>
                        <div
                          style={{
                            display: 'flex',
                            justifyContent: 'space-between',
                            alignItems: 'center',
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
                              <Typography.Text strong style={{ fontSize: 15 }}>
                                {coupon.name}
                              </Typography.Text>
                            </Space>
                            <Space wrap size="middle">
                              <Typography.Text className="tabular-nums" style={{ fontWeight: 600 }}>
                                {couponBenefitText(coupon)}
                              </Typography.Text>
                              <Typography.Text className="tabular-nums">
                                {couponThresholdText(coupon.threshold_cents)}
                              </Typography.Text>
                              <Typography.Text type="secondary">
                                适用：{couponScopeLabel(coupon.scope_type)}
                                {coupon.scope_ids_json && coupon.scope_ids_json.length > 0
                                  ? `（${coupon.scope_ids_json.length} 个商品）`
                                  : ''}
                              </Typography.Text>
                            </Space>
                            <Space wrap size="middle" style={{ fontSize: 12 }}>
                              <Typography.Text type="secondary">
                                领取：{formatDateTime(coupon.claim_start_at)} ~{' '}
                                {formatDateTime(coupon.claim_end_at)}
                              </Typography.Text>
                              <Typography.Text type="secondary">
                                使用：{formatDateTime(coupon.use_start_at)} ~{' '}
                                {formatDateTime(coupon.use_end_at)}
                              </Typography.Text>
                            </Space>
                            <Space wrap size="middle" style={{ fontSize: 12.5 }}>
                              <Typography.Text className="tabular-nums" data-testid={`coupon-remaining-${coupon.id}`}>
                                剩余可领：{remaining}
                              </Typography.Text>
                              <Typography.Text type="secondary" className="tabular-nums">
                                总量：{coupon.total_quantity}
                              </Typography.Text>
                              <Typography.Text type="secondary" className="tabular-nums">
                                已领：{coupon.claimed_quantity}
                              </Typography.Text>
                              <Typography.Text type="secondary" className="tabular-nums">
                                每人限领：{coupon.per_user_limit ?? '—'}
                              </Typography.Text>
                            </Space>
                          </Space>
                          <Space wrap align="center">
                            {remaining <= 0 ? (
                              <Button disabled className="shopops-pill-btn" data-testid={`claim-coupon-${coupon.id}`}>
                                已领完
                              </Button>
                            ) : authStatus !== 'authenticated' ? (
                              <Link to={claimNext}>
                                <Button className="shopops-pill-btn" data-testid={`login-to-claim-${coupon.id}`}>
                                  登录后领取
                                </Button>
                              </Link>
                            ) : (
                              <ClaimCouponButton
                                couponId={coupon.id}
                                onClaimed={() => {
                                  setNotice('优惠券领取成功，已刷新可领取列表；请前往“我的券”查看。');
                                  retry();
                                }}
                              />
                            )}
                          </Space>
                        </div>
                      </Card>
                    );
                  })}
                </Space>
              </section>
            );
          })}
        </Space>
      )}

      {singleGroup && singleGroup.total > 0 ? (
        <div style={{ display: 'flex', justifyContent: 'center' }}>
          <Pagination
            current={state.page}
            pageSize={state.pageSize}
            total={singleGroup.total}
            showSizeChanger={false}
            showTotal={(count) => `共 ${count} 张可领券`}
            onChange={(page) => update({ page })}
          />
        </div>
      ) : null}
    </Space>
  );
}
