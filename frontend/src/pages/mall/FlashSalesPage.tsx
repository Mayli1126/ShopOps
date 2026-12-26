import { useCallback, useMemo } from 'react';
import { Button, Card, Pagination, Select, Space, Tag, Typography } from 'antd';
import { Link, useSearchParams } from 'react-router-dom';
import { errorMessage, isApiError } from '@/api/errors';
import { mallMarketingApi } from '@/api/marketing';
import { StateView } from '@/components/states/StateView';
import { ConsumerStoreSelector } from '@/pages/consumer/components/ConsumerStoreSelector';
import { useConsumerResource } from '@/pages/consumer/useConsumerResource';
import { formatDateTime, formatPriceCents } from '@/pages/consumer/consumerUtils';
import {
  MARKETING_SORT_OPTIONS,
  buildStoreMarketingParams,
  flashSaleStatusColor,
  flashSaleStatusLabel,
  parseStoreMarketingParams,
  type StoreMarketingUrlState,
} from '@/pages/ops/marketingUtils';
import { usePageTitle } from './usePageTitle';

export function FlashSalesPage() {
  usePageTitle('秒杀活动 - ShopOps 商城', '浏览当前店铺可参与的秒杀活动与抢购入口。');
  const [searchParams, setSearchParams] = useSearchParams();
  const searchKey = searchParams.toString();
  const state = useMemo(
    () => parseStoreMarketingParams(new URLSearchParams(searchKey)),
    [searchKey],
  );
  const storeId = state.storeId;

  const resource = useConsumerResource(
    storeId
      ? `mall-flash-sales:${storeId}:${state.page}:${state.pageSize}:${state.sort}`
      : '',
    (signal) =>
      mallMarketingApi.listFlashSales(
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
      <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="flash-sales-page">
        <div>
          <Typography.Title level={2}>秒杀活动</Typography.Title>
          <Typography.Paragraph type="secondary">
            请选择店铺查看当前可参与的秒杀活动。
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
    return <StateView kind="loading" description="正在加载秒杀活动…" />;
  }

  if (resource.error && !resource.data) {
    return (
      <StateView
        kind="error"
        title="秒杀活动加载失败"
        description={errorMessage(resource.error)}
        error={isApiError(resource.error) ? resource.error : resource.error instanceof Error ? resource.error : null}
        onRetry={resource.retry}
      />
    );
  }

  const activities = resource.data?.items ?? [];
  const total = resource.data?.total ?? 0;

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="flash-sales-page">
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap' }}>
        <div>
          <Typography.Title level={2}>秒杀活动</Typography.Title>
          <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
            当前店铺：{storeId}；仅展示后端返回的可参与活动（SCHEDULED/ACTIVE/PAUSED，未结束），价格/库存/限购以后端为准。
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
            <Button>优惠券中心</Button>
          </Link>
        </Space>
      </div>

      {activities.length === 0 ? (
        <StateView
          kind="empty"
          title="暂无可参与的秒杀活动"
          description="当前店铺暂无未结束的秒杀活动。"
        />
      ) : (
        <Space direction="vertical" size="middle" style={{ width: '100%' }}>
          {activities.map((activity) => (
            <Card key={activity.id} size="small" data-testid={`flash-sale-card-${activity.id}`}>
              <Space direction="vertical" size="small" style={{ width: '100%' }}>
                <Space wrap>
                  <Tag
                    color={flashSaleStatusColor(activity.status)}
                    data-testid={`flash-status-${activity.id}`}
                  >
                    {flashSaleStatusLabel(activity.status)}
                  </Tag>
                  <Typography.Text strong>{activity.name}</Typography.Text>
                </Space>
                <Space wrap size="middle">
                  <Typography.Text type="secondary">
                    开始：{formatDateTime(activity.start_at)}
                  </Typography.Text>
                  <Typography.Text type="secondary">
                    结束：{formatDateTime(activity.end_at)}
                  </Typography.Text>
                  {activity.items && activity.items.length > 0 ? (
                    <Typography.Text type="secondary">
                      活动商品：{activity.items.length} 个
                    </Typography.Text>
                  ) : null}
                </Space>
                {activity.items && activity.items.length > 0 ? (
                  <Space direction="vertical" size={4} style={{ width: '100%' }}>
                    {activity.items.map((item) => (
                      <Space key={item.id} wrap size="middle">
                        <Tag>{item.product_title || item.sku_code || `SKU ${item.sku_id}`}</Tag>
                        <Typography.Text>
                          秒杀价：{formatPriceCents(item.sale_price_cents)}
                        </Typography.Text>
                        <Typography.Text type="secondary">
                          剩余：{item.remaining_stock}/{item.activity_stock}
                        </Typography.Text>
                        <Typography.Text type="secondary">
                          限购：{item.per_user_limit}
                        </Typography.Text>
                        {item.remaining_stock <= 0 || item.sold_out_at ? (
                          <Tag color="default">已售罄</Tag>
                        ) : null}
                      </Space>
                    ))}
                  </Space>
                ) : (
                  <Typography.Text type="secondary">进入详情查看活动商品与抢购入口。</Typography.Text>
                )}
                <Link to={`/flash-sales/${activity.id}`}>
                  <Button type="primary" data-testid={`view-flash-sale-${activity.id}`}>
                    查看详情并抢购
                  </Button>
                </Link>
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
            showTotal={(count) => `共 ${count} 个活动`}
            onChange={(page) => update({ page })}
          />
        </div>
      ) : null}
    </Space>
  );
}
