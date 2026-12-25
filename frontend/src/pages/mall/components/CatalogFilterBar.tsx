import { useEffect, useState, type FormEvent } from 'react';
import { Button, Input, Select, Space } from 'antd';
import type { MallCategory, MallStore } from '@/api/types';
import { SORT_OPTIONS, type CatalogSort } from '../catalogUtils';

export interface CatalogFilterValues {
  keyword: string;
  categoryId: string;
  storeId: string;
  sort: CatalogSort;
}

export interface CatalogFilterBarProps {
  value: CatalogFilterValues;
  categories: MallCategory[];
  stores: MallStore[];
  loading?: boolean;
  onSubmit: (values: CatalogFilterValues) => void;
  onReset: () => void;
}

export function CatalogFilterBar({
  value,
  categories,
  stores,
  loading = false,
  onSubmit,
  onReset,
}: CatalogFilterBarProps) {
  const [keyword, setKeyword] = useState(value.keyword);
  const [categoryId, setCategoryId] = useState(value.categoryId);
  const [storeId, setStoreId] = useState(value.storeId);
  const [sort, setSort] = useState<CatalogSort>(value.sort);

  useEffect(() => setKeyword(value.keyword), [value.keyword]);
  useEffect(() => setCategoryId(value.categoryId), [value.categoryId]);
  useEffect(() => setStoreId(value.storeId), [value.storeId]);
  useEffect(() => setSort(value.sort), [value.sort]);

  const handleSubmit = (event: FormEvent) => {
    event.preventDefault();
    onSubmit({
      keyword: keyword.trim(),
      categoryId,
      storeId,
      sort,
    });
  };

  return (
    <form
      data-testid="catalog-filter-bar"
      onSubmit={handleSubmit}
      style={{ display: 'flex', flexWrap: 'wrap', gap: 12, alignItems: 'center' }}
    >
      <Space wrap>
        <Input
          aria-label="搜索关键词"
          placeholder="搜索商品关键词"
          value={keyword}
          onChange={(event) => setKeyword(event.target.value)}
          style={{ width: 220 }}
          allowClear
        />
        <Select
          aria-label="筛选类目"
          placeholder="全部类目"
          allowClear
          showSearch
          optionFilterProp="label"
          value={categoryId || undefined}
          onChange={(next) => setCategoryId(next ?? '')}
          options={categories.map((category) => ({ value: category.id, label: category.name }))}
          style={{ minWidth: 160 }}
        />
        <Select
          aria-label="筛选店铺"
          placeholder="全部店铺"
          allowClear
          value={storeId || undefined}
          onChange={(next) => setStoreId(next ?? '')}
          options={stores.map((store) => ({ value: store.id, label: store.name }))}
          style={{ minWidth: 160 }}
        />
        <Select
          aria-label="排序方式"
          value={sort}
          onChange={(next) => setSort(next)}
          options={SORT_OPTIONS}
          style={{ minWidth: 140 }}
        />
        <Button type="primary" htmlType="submit" loading={loading}>
          搜索
        </Button>
        <Button onClick={onReset} disabled={loading}>
          重置
        </Button>
      </Space>
    </form>
  );
}
