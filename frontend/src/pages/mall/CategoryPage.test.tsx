import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { MallCategory, MallProduct } from '@/api/types';
import { CategoryPage } from './CategoryPage';

vi.mock('@/api/catalog', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/catalog')>();
  return {
    ...actual,
    catalogApi: {
      listStores: vi.fn(),
      listCategories: vi.fn(),
      listProducts: vi.fn(),
      getProduct: vi.fn(),
    },
  };
});

import { catalogApi } from '@/api/catalog';

const catalogMock = vi.mocked(catalogApi);

const categories: MallCategory[] = [
  { id: 'cat-1', name: '手机通讯', parent_id: 'root-1', sort_no: 1, status: 'ACTIVE' },
];
const product: MallProduct = {
  id: 'product-1',
  store_id: 'store-1',
  title: '类目商品',
  min_price_cents: 10000,
  status: 'ONLINE',
};

function LocationProbe() {
  const location = useLocation();
  return <div data-testid="location">{`${location.pathname}${location.search}`}</div>;
}

function renderCategory(entry = '/category/cat-1') {
  return render(
    <MemoryRouter
      initialEntries={[entry]}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route
          path="/category/:categoryId"
          element={
            <>
              <CategoryPage />
              <LocationProbe />
            </>
          }
        />
      </Routes>
    </MemoryRouter>,
  );
}

function page<T>(items: T[], total = items.length, pageNo = 1) {
  return { items, total, page: pageNo, page_size: 20 };
}

describe('CategoryPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    catalogMock.listCategories.mockResolvedValue(page(categories));
    catalogMock.listProducts.mockResolvedValue(page([product], 25, 2));
  });

  afterEach(() => cleanup());

  it('loads the category name and requests products with category_id plus URL page/sort', async () => {
    renderCategory('/category/cat-1?page=2&sort=created_at');

    expect(await screen.findByRole('heading', { name: '手机通讯' })).toBeInTheDocument();
    expect(await screen.findByTestId('product-card-product-1')).toBeInTheDocument();
    expect(catalogMock.listProducts).toHaveBeenCalledWith(
      { category_id: 'cat-1', page: 2, page_size: 20, sort: 'created_at' },
      expect.objectContaining({ signal: expect.any(AbortSignal) }),
    );
    expect(screen.getByText('共 25 件商品')).toBeInTheDocument();
    expect(screen.getByTestId('location')).toHaveTextContent('/category/cat-1?page=2&sort=created_at');
  });

  it('writes sort changes back to the URL and reloads products', async () => {
    catalogMock.listProducts
      .mockResolvedValue(page([product], 1))
      .mockResolvedValue(page([product], 1));
    renderCategory('/category/cat-1');
    await screen.findByTestId('product-card-product-1');

    fireEvent.mouseDown(screen.getByRole('combobox', { name: '排序方式' }));
    fireEvent.click(await screen.findByText('最早优先'));

    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('sort=created_at'));
    expect(catalogMock.listProducts).toHaveBeenLastCalledWith(
      { category_id: 'cat-1', page: 1, page_size: 20, sort: 'created_at' },
      expect.anything(),
    );
  });

  it('shows an empty state with a home link when the category has no online products', async () => {
    catalogMock.listProducts.mockResolvedValueOnce(page([], 0));
    renderCategory();

    expect(await screen.findByText('该分类暂无已上架商品')).toBeInTheDocument();
    expect(screen.queryByTestId('product-card-product-1')).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: '返回首页' })).toBeInTheDocument();
  });
});
