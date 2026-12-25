import { useCallback, useEffect, useState } from 'react';
import { Alert, Button, Space, Typography } from 'antd';
import { catalogApi, isRequestAborted } from '@/api/catalog';
import { errorMessage } from '@/api/errors';
import type { MallCategory, MallStore } from '@/api/types';
import { CatalogFilterBar, type CatalogFilterValues } from './components/CatalogFilterBar';
import { CatalogPagination } from './components/CatalogPagination';
import { ProductList } from './components/ProductList';
import { useCatalogSearchParams } from './useCatalogSearchParams';
import { useMallProducts } from './useMallData';
import { usePageTitle } from './usePageTitle';

export function SearchPage() {
  const { state, update, reset } = useCatalogSearchParams({
    keyword: true,
    category: true,
    store: true,
  });
  const [categories, setCategories] = useState<MallCategory[]>([]);
  const [stores, setStores] = useState<MallStore[]>([]);
  const [metaError, setMetaError] = useState<unknown>(null);
  const [metaReload, setMetaReload] = useState(0);

  const keyword = state.keyword.trim();
  const title = keyword ? `搜索：${keyword} - ShopOps 商城` : '商品搜索 - ShopOps 商城';
  usePageTitle(title, keyword ? `ShopOps 商城搜索“${keyword}”的结果。` : '搜索 ShopOps 商城已上架商品。');

  useEffect(() => {
    const controller = new AbortController();
    setMetaError(null);
    Promise.all([
      catalogApi.listCategories({ signal: controller.signal }),
      catalogApi.listStores({ page: 1, page_size: 100 }, { signal: controller.signal }),
    ])
      .then(([categoryPage, storePage]) => {
        if (controller.signal.aborted) return;
        setCategories(categoryPage.items ?? []);
        setStores(storePage.items ?? []);
      })
      .catch((caught) => {
        if (controller.signal.aborted || isRequestAborted(caught)) return;
        setMetaError(caught);
        setCategories([]);
        setStores([]);
      });
    return () => controller.abort();
  }, [metaReload]);

  const productQuery = {
    keyword: keyword || undefined,
    category_id: state.categoryId || undefined,
    store_id: state.storeId || undefined,
    page: state.page,
    page_size: state.pageSize,
    sort: state.sort,
  };
  const productsResource = useMallProducts(productQuery);
  const products = productsResource.data?.items ?? [];
  const total = productsResource.data?.total ?? 0;
  const loading =
    productsResource.loading || (productsResource.data === null && !productsResource.error);

  const handleSubmit = (values: CatalogFilterValues) => {
    update({
      keyword: values.keyword,
      categoryId: values.categoryId,
      storeId: values.storeId,
      sort: values.sort,
    });
  };

  const handleReset = useCallback(() => {
    reset();
  }, [reset]);

  const retryMeta = useCallback(() => setMetaReload((value) => value + 1), []);

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="search-page">
      <div>
        <Typography.Title level={2}>商品搜索</Typography.Title>
        <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
          按关键词、类目与店铺筛选已上架商品；筛选条件同步到 URL。
        </Typography.Paragraph>
      </div>

      <CatalogFilterBar
        value={{
          keyword: state.keyword,
          categoryId: state.categoryId,
          storeId: state.storeId,
          sort: state.sort,
        }}
        categories={categories}
        stores={stores}
        loading={loading}
        onSubmit={handleSubmit}
        onReset={handleReset}
      />

      {metaError ? (
        <Alert
          type="warning"
          showIcon
          data-testid="search-meta-error"
          message="筛选项加载失败"
          description={`${errorMessage(metaError)}；仍可继续使用关键词搜索。`}
          action={
            <Button size="small" onClick={retryMeta}>
              重试筛选项
            </Button>
          }
        />
      ) : null}

      <ProductList
        products={products}
        loading={loading}
        error={productsResource.error}
        onRetry={productsResource.retry}
        emptyTitle="没有找到匹配的商品"
        emptyDescription="可以调整关键词或筛选条件后重新搜索。"
        emptyAction={<Button onClick={handleReset}>重置筛选</Button>}
      />
      <CatalogPagination
        page={state.page}
        pageSize={state.pageSize}
        total={total}
        onChange={(page) => update({ page }, { resetPage: false })}
      />
    </Space>
  );
}
