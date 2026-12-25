import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { MallProductDetail } from '@/api/types';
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

import { catalogApi } from '@/api/catalog';

const catalogMock = vi.mocked(catalogApi);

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

function renderDetail(entry = '/products/product-1') {
  return render(
    <MemoryRouter
      initialEntries={[entry]}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route path="/products/:id" element={<ProductDetailPage />} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('ProductDetailPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    catalogMock.getProduct.mockResolvedValue(detail);
  });

  afterEach(() => cleanup());

  it('renders real detail fields, picks an available SKU, switches price/specs and disables T08 actions', async () => {
    renderDetail();

    expect(await screen.findByRole('heading', { name: '星曜 X1 轻薄智能手机' })).toBeInTheDocument();
    expect(document.title).toBe('星曜 X1 轻薄智能手机 - ShopOps 商城');
    expect(screen.getByText('星曜')).toBeInTheDocument();
    expect(screen.getByText('合成演示商品描述')).toBeInTheDocument();
    expect(screen.getByText('6.5 英寸高刷屏')).toBeInTheDocument();
    expect(screen.getByText('5000mAh 长续航')).toBeInTheDocument();
    expect(screen.getByText('¥20.00')).toBeInTheDocument();
    expect(screen.getByTestId('sku-stock-tag')).toHaveTextContent('有货（可售 2）');
    expect(screen.getByText('颜色：月光白')).toBeInTheDocument();
    expect(screen.getByTestId('sku-option-sku-unavailable')).toBeDisabled();

    const addToCart = screen.getByTestId('add-to-cart-disabled');
    const buyNow = screen.getByTestId('buy-now-disabled');
    expect(addToCart).toBeDisabled();
    expect(addToCart).toHaveTextContent('待 T08 接入');
    expect(buyNow).toBeDisabled();
    expect(buyNow).toHaveTextContent('待 T08 接入');

    fireEvent.click(screen.getByTestId('sku-option-sku-blue'));
    expect(await screen.findByText('¥30.00')).toBeInTheDocument();
    expect(screen.getByTestId('sku-stock-tag')).toHaveTextContent('有货（可售 5）');
    expect(screen.getByText('颜色：雾海蓝')).toBeInTheDocument();
    expect(screen.getByText('存储：512GB')).toBeInTheDocument();
    expect(screen.queryByText(/成本/)).not.toBeInTheDocument();
    expect(screen.queryByText(/合规/)).not.toBeInTheDocument();
  });

  it('shows a non-purchasable state for offline/deleted products and not-found responses', async () => {
    catalogMock.getProduct.mockRejectedValueOnce(
      new ApiError({ code: 'PRODUCT_NOT_ONLINE', httpStatus: 404 }),
    );
    const offline = renderDetail();
    expect(await screen.findByText('商品已下架')).toBeInTheDocument();
    expect(screen.getByText('该商品已下架或已删除，暂不可购买。')).toBeInTheDocument();
    expect(screen.queryByTestId('add-to-cart-disabled')).not.toBeInTheDocument();
    offline.unmount();

    catalogMock.getProduct.mockRejectedValueOnce(
      new ApiError({ code: 'NOT_FOUND', httpStatus: 404 }),
    );
    renderDetail();
    expect(await screen.findByText('商品不存在')).toBeInTheDocument();
    expect(screen.queryByTestId('add-to-cart-disabled')).not.toBeInTheDocument();
  });

  it('defensively treats a 200 non-ONLINE product as non-purchasable', async () => {
    catalogMock.getProduct.mockResolvedValueOnce({ ...detail, status: 'OFFLINE' });
    renderDetail();
    expect(await screen.findByText('商品已下架或不可售')).toBeInTheDocument();
    expect(screen.queryByTestId('add-to-cart-disabled')).not.toBeInTheDocument();
  });

  it('disables buying when all SKUs are out of stock', async () => {
    catalogMock.getProduct.mockResolvedValueOnce({
      ...detail,
      skus: detail.skus.map((sku) => ({ ...sku, available: 0 })),
    });
    renderDetail();

    expect(await screen.findByText('当前规格暂时缺货')).toBeInTheDocument();
    expect(screen.getByTestId('sku-stock-tag')).toHaveTextContent('暂时缺货');
    expect(screen.getByTestId('add-to-cart-disabled')).toBeDisabled();
    expect(screen.getByTestId('buy-now-disabled')).toBeDisabled();
  });
});
