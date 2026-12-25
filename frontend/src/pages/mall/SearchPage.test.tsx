import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { MallCategory, MallProduct, MallStore } from '@/api/types';
import { SearchPage } from './SearchPage';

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

const stores: MallStore[] = [{ id: 'store-1', name: '演示店铺', status: 'ACTIVE' }];
const categories: MallCategory[] = [
  { id: 'cat-1', name: '手机', parent_id: null, sort_no: 1, status: 'ACTIVE' },
];
const product: MallProduct = {
  id: 'product-1',
  store_id: 'store-1',
  title: '搜索结果商品',
  min_price_cents: 199900,
  status: 'ONLINE',
};

function LocationProbe() {
  const location = useLocation();
  return <div data-testid="location">{`${location.pathname}${location.search}`}</div>;
}

function renderSearch(entry = '/search') {
  return render(
    <MemoryRouter
      initialEntries={[entry]}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route
          path="/search"
          element={
            <>
              <SearchPage />
              <LocationProbe />
            </>
          }
        />
      </Routes>
    </MemoryRouter>,
  );
}

function page<T>(items: T[], total = items.length) {
  return { items, total, page: 1, page_size: 20 };
}

describe('SearchPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    catalogMock.listStores.mockResolvedValue(page(stores));
    catalogMock.listCategories.mockResolvedValue(page(categories));
    catalogMock.listProducts.mockResolvedValue(page([product]));
  });

  afterEach(() => cleanup());

  it('restores filters, paging and whitelist sort from the URL', async () => {
    renderSearch('/search?keyword=%20%E6%89%8B%E6%9C%BA%20&category_id=cat-1&store_id=store-1&page=2&sort=created_at');

    expect(await screen.findByTestId('product-card-product-1')).toBeInTheDocument();
    expect(catalogMock.listProducts).toHaveBeenCalledWith(
      {
        keyword: '手机',
        category_id: 'cat-1',
        store_id: 'store-1',
        page: 2,
        page_size: 20,
        sort: 'created_at',
      },
      expect.objectContaining({ signal: expect.any(AbortSignal) }),
    );
    expect(screen.getByLabelText('搜索关键词')).toHaveValue('手机');
    expect(document.title).toContain('手机');
  });

  it('submits keyword changes to the URL and resets page to 1 while preserving filters', async () => {
    renderSearch('/search?keyword=old&category_id=cat-1&store_id=store-1&page=3');
    await screen.findByTestId('product-card-product-1');

    fireEvent.change(screen.getByLabelText('搜索关键词'), { target: { value: '  新手机  ' } });
    fireEvent.click(screen.getByRole('button', { name: /搜\s*索/ }));

    await waitFor(() => {
      const location = screen.getByTestId('location').textContent ?? '';
      expect(location).toContain('keyword=');
      expect(location).toContain('category_id=cat-1');
      expect(location).toContain('store_id=store-1');
      expect(location).not.toContain('page=');
    });
    await waitFor(() =>
      expect(catalogMock.listProducts).toHaveBeenLastCalledWith(
        {
          keyword: '新手机',
          category_id: 'cat-1',
          store_id: 'store-1',
          page: 1,
          page_size: 20,
          sort: '-created_at',
        },
        expect.anything(),
      ),
    );
  });

  it('resets all filters from the reset button and shows the empty state', async () => {
    catalogMock.listProducts
      .mockResolvedValueOnce(page([]))
      .mockResolvedValue(page([product]));
    renderSearch('/search?keyword=phone&category_id=cat-1&store_id=store-1&page=2&sort=created_at');

    expect(await screen.findByText('没有找到匹配的商品')).toBeInTheDocument();
    fireEvent.click(
      within(screen.getByTestId('catalog-filter-bar')).getByRole('button', { name: /重\s*置/ }),
    );

    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent(/^\/search$/));
    await waitFor(() => expect(screen.getByTestId('product-card-product-1')).toBeInTheDocument());
    expect(catalogMock.listProducts).toHaveBeenLastCalledWith(
      {
        keyword: undefined,
        category_id: undefined,
        store_id: undefined,
        page: 1,
        page_size: 20,
        sort: '-created_at',
      },
      expect.anything(),
    );
  });

  it('keeps product search usable when filter metadata fails', async () => {
    catalogMock.listCategories.mockRejectedValueOnce(
      new ApiError({ code: 'INTERNAL_ERROR', httpStatus: 500 }),
    );
    renderSearch('/search?keyword=phone');

    expect(await screen.findByTestId('search-meta-error')).toHaveTextContent('筛选项加载失败');
    expect(await screen.findByTestId('product-card-product-1')).toBeInTheDocument();
  });
});
