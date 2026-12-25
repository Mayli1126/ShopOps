import { useCallback, useEffect, useMemo, useState } from 'react';
import { Button, Card, Select, Space, Tag, Typography } from 'antd';
import { Link } from 'react-router-dom';
import { catalogApi, isRequestAborted } from '@/api/catalog';
import { errorMessage } from '@/api/errors';
import type { MallCategory, MallStore } from '@/api/types';
import { StateView } from '@/components/states/StateView';
import { CatalogPagination } from './components/CatalogPagination';
import { ProductList } from './components/ProductList';
import { buildCategoryTree } from './catalogUtils';
import { useCatalogSearchParams } from './useCatalogSearchParams';
import { useMallProducts } from './useMallData';
import { usePageTitle } from './usePageTitle';

export function MallHomePage() {
  usePageTitle('ShopOps 商城', '浏览 ShopOps 商城的已上架商品、类目与店铺。');
  const { state, update } = useCatalogSearchParams({ store: true });
  const [stores, setStores] = useState<MallStore[]>([]);
  const [categories, setCategories] = useState<MallCategory[]>([]);
  const [metaLoading, setMetaLoading] = useState(true);
  const [metaError, setMetaError] = useState<unknown>(null);
  const [metaReload, setMetaReload] = useState(0);

  useEffect(() => {
    const controller = new AbortController();
    setMetaLoading(true);
    setMetaError(null);
    Promise.all([
      catalogApi.listStores({ page: 1, page_size: 100 }, { signal: controller.signal }),
      catalogApi.listCategories({ signal: controller.signal }),
    ])
      .then(([storePage, categoryPage]) => {
        if (controller.signal.aborted) return;
        setStores(storePage.items ?? []);
        setCategories(categoryPage.items ?? []);
        setMetaLoading(false);
      })
      .catch((caught) => {
        if (controller.signal.aborted || isRequestAborted(caught)) return;
        setMetaError(caught);
        setMetaLoading(false);
      });
    return () => controller.abort();
  }, [metaReload]);

  const selectedStore = useMemo(() => {
    if (stores.length === 0) return undefined;
    if (state.storeId) return stores.find((store) => store.id === state.storeId);
    return stores[0];
  }, [state.storeId, stores]);

  const storeNotFound = Boolean(state.storeId) && stores.length > 0 && !selectedStore;

  const productQuery = selectedStore
    ? {
        store_id: selectedStore.id,
        page: state.page,
        page_size: state.pageSize,
        sort: state.sort,
      }
    : null;
  const productsResource = useMallProducts(productQuery);
  const productsPending =
    productsResource.loading ||
    Boolean(selectedStore && productsResource.data === null && !productsResource.error);

  const categoryTree = useMemo(() => buildCategoryTree(categories), [categories]);
  const retryMeta = useCallback(() => setMetaReload((value) => value + 1), []);

  if (metaLoading) {
    return <StateView kind="loading" description="正在加载商城首页…" />;
  }

  if (metaError) {
    return (
      <StateView
        kind="error"
        title="商城首页加载失败"
        description={errorMessage(metaError)}
        error={metaError instanceof Error ? metaError : null}
        onRetry={retryMeta}
      />
    );
  }

  if (stores.length === 0) {
    return (
      <StateView
        kind="empty"
        title="暂无可浏览店铺"
        description="当前没有已启用的店铺，暂时无法浏览商品。"
      />
    );
  }

  if (storeNotFound) {
    return (
      <StateView
        kind="empty"
        title="店铺不存在或不可浏览"
        description="链接中的店铺不存在或已下架，请返回默认可浏览店铺。"
        action={
          <Button type="primary" onClick={() => update({ storeId: '' })}>
            查看默认店铺
          </Button>
        }
      />
    );
  }

  if (!selectedStore) {
    return <StateView kind="loading" description="正在选择店铺…" />;
  }

  const pageTotal = productsResource.data?.total ?? 0;
  const products = productsResource.data?.items ?? [];

  return (
    <Space direction="vertical" size="large" style={{ width: '100%' }} data-testid="mall-home">
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 16, flexWrap: 'wrap' }}>
        <div>
          <Typography.Title level={2}>ShopOps 商城</Typography.Title>
          <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
            浏览已上架商品；支持按店铺、类目浏览与分页。
          </Typography.Paragraph>
        </div>
        <Space wrap>
          <Link to="/search">
            <Button>搜索商品</Button>
          </Link>
          <Select
            aria-label="选择店铺"
            data-testid="home-store-select"
            value={selectedStore.id}
            options={stores.map((store) => ({ value: store.id, label: store.name }))}
            onChange={(next) => update({ storeId: next === stores[0]?.id ? '' : next })}
            style={{ minWidth: 200 }}
          />
        </Space>
      </div>

      <section aria-labelledby="home-category-heading">
        <Typography.Title level={3} id="home-category-heading">
          商品类目
        </Typography.Title>
        {categoryTree.length === 0 ? (
          <Typography.Text type="secondary">暂无可浏览类目</Typography.Text>
        ) : (
          <div
            data-testid="category-tree"
            style={{
              display: 'grid',
              gridTemplateColumns: 'repeat(auto-fill, minmax(220px, 1fr))',
              gap: 12,
            }}
          >
            {categoryTree.map((root) => (
              <Card
                key={root.id}
                size="small"
                title={
                  <Link to={`/category/${root.id}`} data-testid={`category-link-${root.id}`}>
                    {root.name}
                  </Link>
                }
              >
                {root.children.length > 0 ? (
                  <Space wrap>
                    {root.children.map((child) => (
                      <Link
                        key={child.id}
                        to={`/category/${child.id}`}
                        data-testid={`category-link-${child.id}`}
                      >
                        <Tag>{child.name}</Tag>
                      </Link>
                    ))}
                  </Space>
                ) : (
                  <Typography.Text type="secondary">查看该类目商品</Typography.Text>
                )}
              </Card>
            ))}
          </div>
        )}
      </section>

      <section aria-labelledby="home-products-heading">
        <div style={{ display: 'flex', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap' }}>
          <Typography.Title level={3} id="home-products-heading">
            {selectedStore.name} 的商品
          </Typography.Title>
          <Typography.Text type="secondary">店铺 ID：{selectedStore.id}</Typography.Text>
        </div>
        <ProductList
          products={products}
          loading={productsPending}
          error={productsResource.error}
          onRetry={productsResource.retry}
          emptyTitle="该店铺暂无已上架商品"
          emptyDescription="切换店铺或稍后再试。"
        />
        <div style={{ marginTop: 16 }}>
          <CatalogPagination
            page={state.page}
            pageSize={state.pageSize}
            total={pageTotal}
            onChange={(page) => update({ page }, { resetPage: false })}
          />
        </div>
      </section>

      <section aria-labelledby="home-activity-heading">
        <Typography.Title level={3} id="home-activity-heading">
          活动入口
        </Typography.Title>
        <Space wrap>
          <Link to="/flash-sales">
            <Button>秒杀活动（待 T15 接入）</Button>
          </Link>
          <Link to="/coupons">
            <Button>优惠券（待 T18 接入）</Button>
          </Link>
        </Space>
        <Typography.Paragraph type="secondary" style={{ marginTop: 8 }}>
          秒杀与优惠券暂为入口占位，不展示伪造活动或优惠数据。
        </Typography.Paragraph>
      </section>
    </Space>
  );
}
