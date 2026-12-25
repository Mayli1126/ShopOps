import { Pagination, Typography } from 'antd';
import { DEFAULT_PAGE, DEFAULT_PAGE_SIZE } from '../catalogUtils';

export interface CatalogPaginationProps {
  page: number;
  pageSize?: number;
  total: number;
  onChange: (page: number) => void;
}

export function CatalogPagination({
  page,
  pageSize = DEFAULT_PAGE_SIZE,
  total,
  onChange,
}: CatalogPaginationProps) {
  if (total <= 0) return null;
  return (
    <div
      data-testid="catalog-pagination"
      style={{ display: 'flex', flexDirection: 'column', alignItems: 'center', gap: 8 }}
    >
      <Typography.Text type="secondary">共 {total} 件商品</Typography.Text>
      <Pagination
        current={page || DEFAULT_PAGE}
        pageSize={pageSize}
        total={total}
        showSizeChanger={false}
        onChange={onChange}
      />
    </div>
  );
}
