import { useCallback, useMemo } from 'react';
import { Button, Card, Pagination, Select, Space, Tag, Typography } from 'antd';
import { Link, useSearchParams } from 'react-router-dom';
import { errorMessage, isApiError } from '@/api/errors';
import { mallMarketingApi } from '@/api/marketing';
import { StateView } from '@/components/states/StateView';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import { formatDateTime } from '@/pages/consumer/consumerUtils';
import { useConsumerResource } from '@/pages/consumer/useConsumerResource';
import {
  MARKETING_SORT_OPTIONS,
  buildPagedMarketingParams,
  parsePagedMarketingParams,
  userCouponStatusColor,
  userCouponStatusLabel,
  type PagedMarketingUrlState,
} from '@/pages/ops/marketingUtils';

export function MyCouponsPage() {
  usePageTitle('我的优惠券 - ShopOps 商城', '查看本人已领取优惠券状态与订单关联。');
  const [searchParams, setSearchParams] = useSearchParams();
  const searchKey = searchParams.toString();
  const state = useMemo(
    () => parsePagedMarketingParams(new URLSearchParams(searchKey)),
    [searchKey],
  );

  const resource = useConsumerResource(
    `my-coupons:${state.page}:${state.pageSize}:${state.sort}`,
    (signal) =>
      mallMarketingApi.listMyCoupons(
        { page: state.page, page_size: state.pageSize, sort: state.sort },
        { signal },
      ),
  );

  const update = useCallback(
    (patch: Partial<PagedMarketingUrlState>) => {
      setSearchParams(buildPagedMarketingParams({ ...state, ...patch }));
    },
    [setSearchParams, state],
  );

  if (resource.loading && !resource.data) {
    return <StateView kind="loading" description="正在加载我的优惠券…" />;
  }

  if (resource.error && !resource.data) {
    return (
      <StateView
        kind="error"
        title="我的优惠券加载失败"
        description={errorMessage(resource.error)}
        error={isApiError(resource.error) ? resource.error : resource.error instanceof Error ? resource.error : null}
        onRetry={resource.retry}
      />
    );
  }

  const coupons = resource.data?.items ?? [];
  const total = resource.data?.total ?? 0;

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="my-coupons-page">
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap' }}>
        <div>
          <Typography.Title level={2}>我的优惠券</Typography.Title>
          <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
            仅展示当前登录用户本人的优惠券；状态、有效期与锁定/使用订单均以后端返回为准。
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
          <Link to="/coupons">
            <Button>去领券</Button>
          </Link>
        </Space>
      </div>

      {coupons.length === 0 ? (
        <StateView
          kind="empty"
          title="暂无优惠券"
          description="还没有领取过优惠券，去优惠券中心看看吧。"
          action={
            <Link to="/coupons">
              <Button type="primary">去领券</Button>
            </Link>
          }
        />
      ) : (
        <Space direction="vertical" size="middle" style={{ width: '100%' }}>
          {coupons.map((coupon) => (
            <Card key={coupon.id} size="small" data-testid={`my-coupon-card-${coupon.id}`}>
              <Space direction="vertical" size="small" style={{ width: '100%' }}>
                <Space wrap>
                  <Tag
                    color={userCouponStatusColor(coupon.status)}
                    data-testid={`my-coupon-status-${coupon.id}`}
                  >
                    {userCouponStatusLabel(coupon.status)}
                  </Tag>
                  <Typography.Text strong>用户券 ID：{coupon.id}</Typography.Text>
                  {coupon.claim_no != null ? (
                    <Typography.Text type="secondary">领取序号：{coupon.claim_no}</Typography.Text>
                  ) : null}
                  <Typography.Text type="secondary">券模板：{coupon.coupon_id}</Typography.Text>
                </Space>
                <Space wrap size="middle">
                  {coupon.claimed_at ? (
                    <Typography.Text type="secondary">
                      领取时间：{formatDateTime(coupon.claimed_at)}
                    </Typography.Text>
                  ) : null}
                  <Typography.Text type="secondary" data-testid={`my-coupon-expire-${coupon.id}`}>
                    过期时间：{formatDateTime(coupon.expire_at)}
                  </Typography.Text>
                  {coupon.used_at ? (
                    <Typography.Text type="secondary">
                      使用时间：{formatDateTime(coupon.used_at)}
                    </Typography.Text>
                  ) : null}
                </Space>
                {coupon.locked_order_id ? (
                  <Typography.Text>
                    锁定订单：
                    <Link
                      to={`/orders/${coupon.locked_order_id}`}
                      data-testid={`my-coupon-locked-order-${coupon.id}`}
                    >
                      {coupon.locked_order_id}
                    </Link>
                  </Typography.Text>
                ) : null}
                {coupon.used_order_id ? (
                  <Typography.Text>
                    使用订单：
                    <Link
                      to={`/orders/${coupon.used_order_id}`}
                      data-testid={`my-coupon-used-order-${coupon.id}`}
                    >
                      {coupon.used_order_id}
                    </Link>
                  </Typography.Text>
                ) : null}
                {!coupon.locked_order_id && !coupon.used_order_id ? (
                  <Typography.Text type="secondary">暂无锁定或使用订单。</Typography.Text>
                ) : null}
              </Space>
            </Card>
          ))}
        </Space>
      )}

      {total > 0 ? (
        <div style={{ display: 'flex', justifyContent: 'center' }}>
          <Pagination
            current={state.page}
            pageSize={state.pageSize}
            total={total}
            showSizeChanger={false}
            showTotal={(count) => `共 ${count} 张券`}
            onChange={(page) => update({ page })}
          />
        </div>
      ) : null}
    </Space>
  );
}
