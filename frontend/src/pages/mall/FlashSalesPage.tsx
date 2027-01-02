import { useCallback, useEffect, useMemo, useState } from 'react';
import { ShopOutlined } from '@ant-design/icons';
import { Button, Card, Pagination, Select, Space, Tag, Typography } from 'antd';
import { Link, useSearchParams } from 'react-router-dom';
import { catalogApi, isRequestAborted } from '@/api/catalog';
import { errorMessage, isApiError } from '@/api/errors';
import { mallMarketingApi, type FlashSaleActivityDetail } from '@/api/marketing';
import type { MallStore } from '@/api/types';
import { StateView } from '@/components/states/StateView';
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

interface StoreFlashSaleGroup {
  storeId: string;
  storeName: string;
  items: FlashSaleActivityDetail[];
  total: number;
}

export function FlashSalesPage() {
  usePageTitle('秒杀活动 - ShopOps 商城', '汇总全站有可参与秒杀活动的店铺与抢购入口。');
  const [searchParams, setSearchParams] = useSearchParams();
  const searchKey = searchParams.toString();
  const state = useMemo(
    () => parseStoreMarketingParams(new URLSearchParams(searchKey)),
    [searchKey],
  );
  const storeId = state.storeId;

  const [groups, setGroups] = useState<StoreFlashSaleGroup[]>([]);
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
        const res = await mallMarketingApi.listFlashSales(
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
          const res = await mallMarketingApi.listFlashSales(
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
    return <StateView kind="loading" description="正在加载全站秒杀活动…" />;
  }

  if (error && groups.length === 0) {
    return (
      <StateView
        kind="error"
        title="秒杀活动加载失败"
        description={errorMessage(error)}
        error={isApiError(error) ? error : error instanceof Error ? error : null}
        onRetry={retry}
      />
    );
  }

  const singleGroup = storeId ? groups[0] : undefined;
  const totalActivityCount = groups.reduce((sum, group) => sum + group.items.length, 0);

  return (
    <Space direction="vertical" size={28} style={{ width: '100%' }} data-testid="flash-sales-page">
      <div className="shopops-section-header" style={{ marginBottom: 0 }}>
        <div>
          <Typography.Title level={2} style={{ margin: 0, letterSpacing: '-0.02em' }}>
            秒杀活动
          </Typography.Title>
          <Typography.Text type="secondary" style={{ fontSize: 13 }}>
            {singleGroup
              ? `${singleGroup.storeName} · 仅展示未结束的可参与活动，价格与库存以后端为准。`
              : `已自动汇总全站 ${groups.length} 家有活动店铺（共 ${totalActivityCount} 场）。`}
          </Typography.Text>
        </div>
        <Space wrap>
          {storeId ? (
            <Button onClick={() => setSearchParams(new URLSearchParams())}>
              查看全部店铺活动
            </Button>
          ) : null}
          <Select
            aria-label="排序方式"
            value={state.sort}
            options={[...MARKETING_SORT_OPTIONS]}
            onChange={(sort: '-created_at' | 'created_at') => update({ sort })}
            style={{ minWidth: 140 }}
          />
          <Link to="/coupons">
            <Button className="shopops-pill-btn">优惠券中心</Button>
          </Link>
        </Space>
      </div>

      {totalActivityCount === 0 ? (
        <StateView
          kind="empty"
          title="暂无可参与的秒杀活动"
          description={storeId ? '当前店铺暂无未结束的秒杀活动。' : '当前全站暂无未结束的秒杀活动。'}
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
          {groups.map((group) => (
            <section key={group.storeId} data-testid={`flash-sale-store-${group.storeId}`}>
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
                  {group.items.length} 场活动
                </Typography.Text>
              </div>

              <Space direction="vertical" size="middle" style={{ width: '100%' }}>
                {group.items.map((activity) => (
                  <Card key={activity.id} size="small" data-testid={`flash-sale-card-${activity.id}`}>
                    <Space direction="vertical" size="small" style={{ width: '100%' }}>
                      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 12 }}>
                        <Space wrap>
                          <Tag
                            color={flashSaleStatusColor(activity.status)}
                            data-testid={`flash-status-${activity.id}`}
                          >
                            {flashSaleStatusLabel(activity.status)}
                          </Tag>
                          <Typography.Text strong style={{ fontSize: 15 }}>
                            {activity.name}
                          </Typography.Text>
                        </Space>
                        <Link to={`/flash-sales/${activity.id}`}>
                          <Button type="primary" className="shopops-pill-btn" data-testid={`view-flash-sale-${activity.id}`}>
                            查看详情并抢购
                          </Button>
                        </Link>
                      </div>
                      <Space wrap size="middle" style={{ fontSize: 12.5 }}>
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
                        <div style={{ display: 'flex', flexDirection: 'column', gap: 6, marginTop: 4 }}>
                          {activity.items.map((item) => (
                            <div
                              key={item.id}
                              style={{
                                display: 'flex',
                                flexWrap: 'wrap',
                                alignItems: 'center',
                                gap: 12,
                                padding: '8px 12px',
                                background: '#fafafa',
                                border: '1px solid #efefef',
                              }}
                            >
                              <Typography.Text strong style={{ fontSize: 13 }}>
                                {item.product_title || item.sku_code || `SKU ${item.sku_id}`}
                              </Typography.Text>
                              <Typography.Text className="tabular-nums" style={{ fontWeight: 600 }}>
                                秒杀价：{formatPriceCents(item.sale_price_cents)}
                              </Typography.Text>
                              <Typography.Text type="secondary" className="tabular-nums" style={{ fontSize: 12.5 }}>
                                剩余：{item.remaining_stock}/{item.activity_stock}
                              </Typography.Text>
                              <Typography.Text type="secondary" className="tabular-nums" style={{ fontSize: 12.5 }}>
                                限购：{item.per_user_limit}
                              </Typography.Text>
                              {item.remaining_stock <= 0 || item.sold_out_at ? (
                                <Tag color="default" style={{ margin: 0 }}>已售罄</Tag>
                              ) : null}
                            </div>
                          ))}
                        </div>
                      ) : (
                        <Typography.Text type="secondary">进入详情查看活动商品与抢购入口。</Typography.Text>
                      )}
                    </Space>
                  </Card>
                ))}
              </Space>
            </section>
          ))}
        </Space>
      )}

      {singleGroup && singleGroup.total > 0 ? (
        <div style={{ display: 'flex', justifyContent: 'center' }}>
          <Pagination
            current={state.page}
            pageSize={state.pageSize}
            total={singleGroup.total}
            showSizeChanger={false}
            showTotal={(count) => `共 ${count} 个活动`}
            onChange={(page) => update({ page })}
          />
        </div>
      ) : null}
    </Space>
  );
}
