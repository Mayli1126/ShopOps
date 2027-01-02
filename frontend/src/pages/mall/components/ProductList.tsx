import type { ReactNode } from 'react';
import { Space, Spin } from 'antd';
import { errorMessage, isApiError } from '@/api/errors';
import type { MallProduct } from '@/api/types';
import { StateView } from '@/components/states/StateView';
import { ProductCard } from './ProductCard';

export interface ProductListProps {
  products: MallProduct[];
  loading: boolean;
  error: unknown;
  onRetry: () => void;
  storeNames?: Record<string, string>;
  emptyTitle?: string;
  emptyDescription?: string;
  emptyAction?: ReactNode;
}

export function ProductList({
  products,
  loading,
  error,
  onRetry,
  storeNames,
  emptyTitle = '暂无商品',
  emptyDescription = '当前条件下没有可展示的已上架商品。',
  emptyAction,
}: ProductListProps) {
  if (loading && products.length === 0) {
    return <StateView kind="loading" description="正在加载商品列表…" />;
  }

  if (error && products.length === 0) {
    return (
      <StateView
        kind="error"
        title="商品列表加载失败"
        description={errorMessage(error)}
        error={isApiError(error) ? error : error instanceof Error ? error : null}
        onRetry={onRetry}
      />
    );
  }

  if (products.length === 0) {
    return (
      <StateView
        kind="empty"
        title={emptyTitle}
        description={emptyDescription}
        action={emptyAction}
      />
    );
  }

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }}>
      <div
        data-testid="product-grid"
        style={{
          display: 'grid',
          gridTemplateColumns: 'repeat(auto-fill, minmax(250px, 1fr))',
          gap: 20,
        }}
      >
        {products.map((product) => (
          <ProductCard
            key={product.id}
            product={product}
            storeName={storeNames?.[product.store_id]}
          />
        ))}
      </div>
      {loading ? <Spin aria-label="正在刷新商品列表" /> : null}
    </Space>
  );
}
