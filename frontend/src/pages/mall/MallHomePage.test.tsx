import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { MallCategory, MallProduct, MallStore } from '@/api/types';
import { MallHomePage } from './MallHomePage';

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

const stores: MallStore[] = [
  { id: 'store-1', name: '演示店铺一', status: 'ACTIVE' },
  { id: 'store-2', name: '演示店铺二', status: 'ACTIVE' },
];

const categories: MallCategory[] = [
  { id: 'cat-root', name: '数码电器', parent_id: null, sort_no: 1, status: 'ACTIVE' },
  { id: 'cat-phone', name: '手机', parent_id: 'cat-root', sort_no: 1, status: 'ACTIVE' },
];

const product: MallProduct = {
  id: 'product-1',
  store_id: 'store-1',
  title: '星曜 X1 轻薄智能手机',
  brand: '星曜',
  min_price_cents: 129900,
  status: 'ONLINE',
  images_json: ['/seed/placeholders/digital_phone.svg'],
};

function LocationProbe() {
  const location = useLocation();
  return <div data-testid="location">{`${location.pathname}${location.search}`}</div>;
}

function renderHome(entry = '/') {
  return render(
    <MemoryRouter
      initialEntries={[entry]}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route
          path="/"
          element={
            <>
              <MallHomePage />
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

describe('MallHomePage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    catalogMock.listStores.mockResolvedValue(page(stores));
    catalogMock.listCategories.mockResolvedValue(page(categories));
    catalogMock.listProducts.mockResolvedValue(page([product], 1));
  });

  afterEach(() => cleanup());

  it('loads categories and products for the first browsable store by default', async () => {
    renderHome();

    expect(await screen.findByTestId('product-card-product-1')).toBeInTheDocument();
    expect(screen.getByText('星曜 X1 轻薄智能手机')).toBeInTheDocument();
    expect(screen.getByTestId('category-link-cat-root')).toHaveTextContent('数码电器');
    expect(screen.getByTestId('category-link-cat-phone')).toHaveTextContent('手机');
    expect(screen.getByText('秒杀活动（待 T15 接入）')).toBeInTheDocument();
    expect(screen.getByText('优惠券（待 T18 接入）')).toBeInTheDocument();
    expect(screen.getByText('¥1,299.00 起')).toBeInTheDocument();

    expect(catalogMock.listStores).toHaveBeenCalledWith(
      { page: 1, page_size: 100 },
      expect.objectContaining({ signal: expect.any(AbortSignal) }),
    );
    expect(catalogMock.listProducts).toHaveBeenCalledWith(
      { store_id: 'store-1', page: 1, page_size: 20, sort: '-created_at' },
      expect.objectContaining({ signal: expect.any(AbortSignal) }),
    );
  });

  it('uses URL store_id/page/sort over the default store', async () => {
    renderHome('/?store_id=store-2&page=2&sort=created_at');

    expect(await screen.findByTestId('product-card-product-1')).toBeInTheDocument();
    expect(catalogMock.listProducts).toHaveBeenCalledWith(
      { store_id: 'store-2', page: 2, page_size: 20, sort: 'created_at' },
      expect.objectContaining({ signal: expect.any(AbortSignal) }),
    );
  });

  it('shows an explicit empty state when there are no browsable stores or products', async () => {
    catalogMock.listStores.mockResolvedValueOnce(page([]));
    catalogMock.listCategories.mockResolvedValueOnce(page([]));
    const { unmount } = renderHome();
    expect(await screen.findByText('暂无可浏览店铺')).toBeInTheDocument();
    expect(catalogMock.listProducts).not.toHaveBeenCalled();
    unmount();

    catalogMock.listStores.mockResolvedValueOnce(page(stores));
    catalogMock.listProducts.mockResolvedValueOnce(page([]));
    renderHome();
    expect(await screen.findByText('该店铺暂无已上架商品')).toBeInTheDocument();
    expect(screen.queryByTestId('product-card-product-1')).not.toBeInTheDocument();
  });

  it('writes pagination changes to the URL and reloads the selected page', async () => {
    catalogMock.listProducts.mockResolvedValue(page([product], 45));
    renderHome();
    await screen.findByTestId('product-card-product-1');

    fireEvent.click(screen.getByTitle('2'));
    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('/?page=2'));
    await waitFor(() =>
      expect(catalogMock.listProducts).toHaveBeenLastCalledWith(
        { store_id: 'store-1', page: 2, page_size: 20, sort: '-created_at' },
        expect.anything(),
      ),
    );
  });

  it('supports retrying a failed product list without fabricating data', async () => {
    catalogMock.listProducts
      .mockRejectedValueOnce(new ApiError({ code: 'INTERNAL_ERROR', httpStatus: 500 }))
      .mockResolvedValue(page([product], 1));

    renderHome();
    expect(await screen.findByText('商品列表加载失败')).toBeInTheDocument();
    expect(screen.queryByTestId('product-card-product-1')).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(await screen.findByTestId('product-card-product-1')).toBeInTheDocument();
    await waitFor(() => expect(catalogMock.listProducts).toHaveBeenCalledTimes(2));
  });

  it('handles an unknown store_id in the URL without silently showing another store', async () => {
    renderHome('/?store_id=missing-store');
    expect(await screen.findByText('店铺不存在或不可浏览')).toBeInTheDocument();
    expect(catalogMock.listProducts).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole('button', { name: '查看默认店铺' }));
    expect(await screen.findByTestId('product-card-product-1')).toBeInTheDocument();
    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent(/^\/$/));
    expect(catalogMock.listProducts).toHaveBeenLastCalledWith(
      { store_id: 'store-1', page: 1, page_size: 20, sort: '-created_at' },
      expect.anything(),
    );
  });
});
