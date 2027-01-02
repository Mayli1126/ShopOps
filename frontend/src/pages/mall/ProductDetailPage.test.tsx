import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { MallProductDetail } from '@/api/types';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import { resetCartStoreForTests, useCartStore } from '@/stores/cartStore';
import { ProductDetailPage } from './ProductDetailPage';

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

vi.mock('@/api/consumer', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/consumer')>();
  return {
    ...actual,
    consumerApi: {
      ...actual.consumerApi,
      addCartItem: vi.fn(),
      getCart: vi.fn(),
    },
  };
});

import { catalogApi } from '@/api/catalog';
import { consumerApi } from '@/api/consumer';

const catalogMock = vi.mocked(catalogApi);
const consumerMock = vi.mocked(consumerApi);

function spec(value: Record<string, unknown>): Record<string, never> {
  return value as unknown as Record<string, never>;
}

const detail: MallProductDetail = {
  id: 'product-1',
  store_id: 'store-1',
  title: '星曜 X1 轻薄智能手机',
  brand: '星曜',
  description: '合成演示商品描述',
  selling_points_json: ['6.5 英寸高刷屏', '5000mAh 长续航'],
  images_json: ['/seed/placeholders/digital_phone.svg'],
  status: 'ONLINE',
  min_price_cents: 1000,
  skus: [
    {
      id: 'sku-unavailable',
      product_id: 'product-1',
      sku_code: 'SKU-BLACK',
      spec_json: spec({ 颜色: '曜石黑' }),
      price_cents: 1000,
      status: 'ACTIVE',
      available: 0,
    },
    {
      id: 'sku-white',
      product_id: 'product-1',
      sku_code: 'SKU-WHITE',
      spec_json: spec({ 颜色: '月光白', 存储: '256GB' }),
      price_cents: 2000,
      status: 'ACTIVE',
      available: 2,
    },
    {
      id: 'sku-blue',
      product_id: 'product-1',
      sku_code: 'SKU-BLUE',
      spec_json: spec({ 颜色: '雾海蓝', 存储: '512GB' }),
      price_cents: 3000,
      status: 'ACTIVE',
      available: 5,
    },
  ],
};

function LocationProbe() {
  const location = useLocation();
  return <div data-testid="location">{`${location.pathname}${location.search}`}</div>;
}

function renderDetail(entry = '/products/product-1') {
  return render(
    <MemoryRouter
      initialEntries={[entry]}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route
          path="/products/:id"
          element={
            <>
              <ProductDetailPage />
              <LocationProbe />
            </>
          }
        />
        <Route path="/login" element={<LocationProbe />} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('ProductDetailPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    resetAuthStoreForTests();
    resetCartStoreForTests();
    useAuthStore.setState({
      status: 'authenticated',
      user: { id: 'u-1', username: 'consumer', platform_role: 'NONE' },
    });
    catalogMock.getProduct.mockResolvedValue(detail);
    catalogMock.listStores.mockResolvedValue({
      items: [{ id: 'store-1', name: '演示店铺 01 · 星河优选', status: 'ACTIVE' }],
      total: 1,
      page: 1,
      page_size: 100,
    });
    consumerMock.addCartItem.mockResolvedValue({
      id: 'item-1',
      store_id: 'store-1',
      sku_id: 'sku-blue',
      quantity: 1,
      selected: true,
      valid: true,
    });
    consumerMock.getCart.mockResolvedValue({
      store_id: 'store-1',
      items: [
        { id: 'item-1', sku_id: 'sku-blue', quantity: 1, selected: true, valid: true },
      ],
    });
  });

  afterEach(() => {
    cleanup();
    resetAuthStoreForTests();
    resetCartStoreForTests();
  });

  it('renders real detail fields, picks an available SKU, switches price/specs and calls real add-to-cart', async () => {
    renderDetail();

    expect(await screen.findByRole('heading', { name: '星曜 X1 轻薄智能手机' })).toBeInTheDocument();
    expect(await screen.findByText('演示店铺 01 · 星河优选')).toBeInTheDocument();
    expect(screen.getByTestId('enter-store-link')).toHaveAttribute('href', '/?store_id=store-1');
    expect(document.title).toBe('星曜 X1 轻薄智能手机 - ShopOps 商城');
    expect(screen.getByText('星曜')).toBeInTheDocument();
    expect(screen.getByText('合成演示商品描述')).toBeInTheDocument();
    expect(screen.getByText('6.5 英寸高刷屏')).toBeInTheDocument();
    expect(screen.getByText('5000mAh 长续航')).toBeInTheDocument();
    expect(screen.getByText('¥20.00')).toBeInTheDocument();
    expect(screen.getByTestId('sku-stock-tag')).toHaveTextContent('有货（可售 2）');
    expect(screen.getByText('颜色：月光白')).toBeInTheDocument();
    expect(screen.getByTestId('sku-option-sku-unavailable')).toBeDisabled();

    const addToCart = screen.getByTestId('add-to-cart');
    expect(addToCart).toBeEnabled();
    expect(screen.queryByTestId('buy-now-disabled')).not.toBeInTheDocument();

    fireEvent.click(screen.getByTestId('sku-option-sku-blue'));
    expect(await screen.findByText('¥30.00')).toBeInTheDocument();
    expect(screen.getByTestId('sku-stock-tag')).toHaveTextContent('有货（可售 5）');
    expect(screen.getByText('颜色：雾海蓝')).toBeInTheDocument();
    expect(screen.getByText('存储：512GB')).toBeInTheDocument();

    fireEvent.click(addToCart);
    expect(await screen.findByTestId('add-to-cart-success')).toHaveTextContent('已加入购物车');
    expect(consumerMock.addCartItem).toHaveBeenCalledWith({
      store_id: 'store-1',
      sku_id: 'sku-blue',
      quantity: 1,
    });
    await waitFor(() => expect(useCartStore.getState().count).toBe(1));
    expect(screen.queryByText(/成本/)).not.toBeInTheDocument();
    expect(screen.queryByText(/合规/)).not.toBeInTheDocument();
  });

  it('redirects anonymous users to login with next path without calling add-to-cart', async () => {
    useAuthStore.setState({ status: 'anonymous', user: null });
    renderDetail();
    await screen.findByRole('heading', { name: '星曜 X1 轻薄智能手机' });

    fireEvent.click(screen.getByTestId('add-to-cart'));
    await waitFor(() =>
      expect(screen.getByTestId('location')).toHaveTextContent(
        '/login?next=%2Fproducts%2Fproduct-1',
      ),
    );
    expect(consumerMock.addCartItem).not.toHaveBeenCalled();
  });

  it('shows readable error without fake success when add-to-cart fails', async () => {
    consumerMock.addCartItem.mockRejectedValueOnce(
      new ApiError({ code: 'INVENTORY_INSUFFICIENT', httpStatus: 409 }),
    );
    renderDetail();
    await screen.findByRole('heading', { name: '星曜 X1 轻薄智能手机' });

    fireEvent.click(screen.getByTestId('add-to-cart'));
    expect(await screen.findByTestId('add-to-cart-error')).toHaveTextContent('加入购物车失败');
    expect(screen.queryByTestId('add-to-cart-success')).not.toBeInTheDocument();
    expect(useCartStore.getState().count).toBe(0);
  });

  it('shows a non-purchasable state for offline/deleted products and not-found responses', async () => {
    catalogMock.getProduct.mockRejectedValueOnce(
      new ApiError({ code: 'PRODUCT_NOT_ONLINE', httpStatus: 404 }),
    );
    const offline = renderDetail();
    expect(await screen.findByText('商品已下架')).toBeInTheDocument();
    expect(screen.getByText('该商品已下架或已删除，暂不可购买。')).toBeInTheDocument();
    expect(screen.queryByTestId('add-to-cart')).not.toBeInTheDocument();
    offline.unmount();

    catalogMock.getProduct.mockRejectedValueOnce(
      new ApiError({ code: 'NOT_FOUND', httpStatus: 404 }),
    );
    renderDetail();
    expect(await screen.findByText('商品不存在')).toBeInTheDocument();
    expect(screen.queryByTestId('add-to-cart')).not.toBeInTheDocument();
  });

  it('defensively treats a 200 non-ONLINE product as non-purchasable', async () => {
    catalogMock.getProduct.mockResolvedValueOnce({ ...detail, status: 'OFFLINE' });
    renderDetail();
    expect(await screen.findByText('商品已下架或不可售')).toBeInTheDocument();
    expect(screen.queryByTestId('add-to-cart')).not.toBeInTheDocument();
  });

  it('disables add-to-cart when all SKUs are out of stock', async () => {
    catalogMock.getProduct.mockResolvedValueOnce({
      ...detail,
      skus: detail.skus.map((sku) => ({ ...sku, available: 0 })),
    });
    renderDetail();

    expect(await screen.findByText('当前规格暂时缺货')).toBeInTheDocument();
    expect(screen.getByTestId('sku-stock-tag')).toHaveTextContent('暂时缺货');
    expect(screen.getByTestId('add-to-cart')).toBeDisabled();
    expect(screen.queryByTestId('buy-now-disabled')).not.toBeInTheDocument();
  });
});
