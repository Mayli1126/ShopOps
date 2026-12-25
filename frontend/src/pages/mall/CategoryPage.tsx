import { useEffect, useState } from 'react';
import { Button, Select, Space, Typography } from 'antd';
import { Link, useParams } from 'react-router-dom';
import { catalogApi, isRequestAborted } from '@/api/catalog';
import type { MallCategory } from '@/api/types';
import { StateView } from '@/components/states/StateView';
import { CatalogPagination } from './components/CatalogPagination';
import { ProductList } from './components/ProductList';
import { SORT_OPTIONS, type CatalogSort } from './catalogUtils';
import { useCatalogSearchParams } from './useCatalogSearchParams';
import { useMallProducts } from './useMallData';
import { usePageTitle } from './usePageTitle';

export function CategoryPage() {
  const { categoryId } = useParams<{ categoryId: string }>();
  const { state, update } = useCatalogSearchParams({});
  const [categories, setCategories] = useState<MallCategory[]>([]);

  const category = categories.find((item) => item.id === categoryId);
  const title = category?.name ?? '分类商品';
  usePageTitle(`${title} - ShopOps 商城`, category ? `浏览 ${category.name} 下的已上架商品。` : undefined);

  useEffect(() => {
    const controller = new AbortController();
    catalogApi
      .listCategories({ signal: controller.signal })
      .then((page) => {
        if (!controller.signal.aborted) setCategories(page.items ?? []);
      })
      .catch((caught) => {
        if (controller.signal.aborted || isRequestAborted(caught)) return;
        setCategories([]);
      });
    return () => controller.abort();
  }, []);

  const query = categoryId
    ? {
        category_id: categoryId,
        page: state.page,
        page_size: state.pageSize,
        sort: state.sort,
      }
    : null;
  const productsResource = useMallProducts(query);

  if (!categoryId) {
    return (
      <StateView
        kind="not-found"
        title="分类不存在"
        description="缺少类目编号，无法加载类目商品。"
        action={
          <Link to="/">
            <Button type="primary">返回首页</Button>
          </Link>
        }
      />
    );
  }

  const products = productsResource.data?.items ?? [];
  const total = productsResource.data?.total ?? 0;
  const loading = productsResource.loading || (productsResource.data === null && !productsResource.error);

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="category-page">
      <Link to="/">返回商城首页</Link>
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 16, flexWrap: 'wrap' }}>
        <div>
          <Typography.Title level={2}>{title}</Typography.Title>
          <Typography.Text type="secondary">类目 ID：{categoryId}</Typography.Text>
        </div>
        <Select
          aria-label="排序方式"
          value={state.sort}
          options={SORT_OPTIONS}
          onChange={(sort: CatalogSort) => update({ sort })}
          style={{ minWidth: 150 }}
        />
      </div>

      <ProductList
        products={products}
        loading={loading}
        error={productsResource.error}
        onRetry={productsResource.retry}
        emptyTitle="该分类暂无已上架商品"
        emptyDescription="可以更换排序条件，或返回首页浏览其他类目。"
        emptyAction={
          <Link to="/">
            <Button>返回首页</Button>
          </Link>
        }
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
