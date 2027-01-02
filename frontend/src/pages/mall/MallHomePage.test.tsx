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
    catalogMock.listProducts.mockImplementation(async (query) => {
      if (query?.store_id === 'store-2') {
        return page([{ ...product, id: 'product-2', store_id: 'store-2', title: '青禾极简台灯', brand: '青禾' }], 1);
      }
      return page([product], 1);
    });
  });

  afterEach(() => cleanup());

  it('loads cross-store recommendations across active stores by default', async () => {
    const product2: MallProduct = {
      ...product,
      id: 'product-2',
      store_id: 'store-2',
      title: '青禾极简台灯',
      brand: '青禾',
      min_price_cents: 29900,
    };
    catalogMock.listProducts.mockImplementation(async (query) => {
      if (query?.store_id === 'store-1') return page([product], 10);
      if (query?.store_id === 'store-2') return page([product2], 15);
      return page([product, product2], 25);
    });

    renderHome();

    expect(await screen.findByTestId('product-card-product-1')).toBeInTheDocument();
    expect(screen.getByTestId('product-card-product-2')).toBeInTheDocument();
    expect(screen.getByText('为你推荐')).toBeInTheDocument();
    expect(screen.getByText('星曜 X1 轻薄智能手机')).toBeInTheDocument();
    expect(screen.getByText('青禾极简台灯')).toBeInTheDocument();
    expect(screen.getByTestId('category-link-cat-root')).toHaveTextContent('数码电器');
    expect(screen.getByTestId('category-link-cat-phone')).toHaveTextContent('手机');
    expect(screen.getByText('限时秒杀')).toBeInTheDocument();
    expect(screen.getByText('优惠券')).toBeInTheDocument();
    expect(screen.getByText('¥1,299.00 起')).toBeInTheDocument();

    expect(catalogMock.listStores).toHaveBeenCalledWith(
      { page: 1, page_size: 100 },
      expect.objectContaining({ signal: expect.any(AbortSignal) }),
    );
    expect(catalogMock.listProducts).toHaveBeenCalledWith(
      expect.objectContaining({ store_id: 'store-1', page: 1, sort: '-created_at' }),
      expect.objectContaining({ signal: expect.any(AbortSignal) }),
    );
    expect(catalogMock.listProducts).toHaveBeenCalledWith(
      expect.objectContaining({ store_id: 'store-2', page: 1, sort: '-created_at' }),
      expect.objectContaining({ signal: expect.any(AbortSignal) }),
    );
  });

  it('switches to a dedicated store view when URL includes store_id', async () => {
    catalogMock.listProducts.mockResolvedValueOnce(page([product], 1));
    renderHome('/?store_id=store-2&page=2&sort=created_at');

    expect(await screen.findByTestId('mall-store-view')).toBeInTheDocument();
    expect(await screen.findByTestId('product-card-product-1')).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: '演示店铺二' })).toBeInTheDocument();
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

    catalogMock.listStores.mockResolvedValueOnce(page([stores[0]]));
    catalogMock.listProducts.mockResolvedValueOnce(page([]));
    renderHome();
    expect(await screen.findByText('暂无已上架商品')).toBeInTheDocument();
    expect(screen.queryByTestId('product-card-product-1')).not.toBeInTheDocument();
  });

  it('writes pagination changes to the URL and reloads cross-store page 2 without store_id', async () => {
    catalogMock.listProducts.mockImplementation(async (query) => {
      if (query?.store_id === 'store-2') {
        return page([{ ...product, id: 'product-2', store_id: 'store-2' }], 25);
      }
      return page([product], 20);
    });
    renderHome();
    await screen.findByTestId('product-card-product-1');

    fireEvent.click(screen.getByTitle('2'));
    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('/?page=2'));
    await waitFor(() =>
      expect(catalogMock.listProducts).toHaveBeenLastCalledWith(
        { page: 2, page_size: 20, sort: '-created_at' },
        expect.anything(),
      ),
    );
  });

  it('supports retrying a failed product list without fabricating data', async () => {
    catalogMock.listProducts
      .mockRejectedValueOnce(new ApiError({ code: 'INTERNAL_ERROR', httpStatus: 500 }))
      .mockRejectedValueOnce(new ApiError({ code: 'INTERNAL_ERROR', httpStatus: 500 }));

    renderHome();
    expect(await screen.findByText('商品列表加载失败')).toBeInTheDocument();
    expect(screen.queryByTestId('product-card-product-1')).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(await screen.findByTestId('product-card-product-1')).toBeInTheDocument();
  });

  it('handles an unknown store_id in the URL without silently showing another store', async () => {
    renderHome('/?store_id=missing-store');
    expect(await screen.findByText('店铺不存在或不可浏览')).toBeInTheDocument();
    expect(catalogMock.listProducts).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole('button', { name: '返回全站推荐' }));
    expect(await screen.findByTestId('product-card-product-1')).toBeInTheDocument();
    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent(/^\/$/));
  });
});
