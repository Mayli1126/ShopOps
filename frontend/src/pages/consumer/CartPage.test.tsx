import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Cart } from '@/api/types';
import { resetCartStoreForTests } from '@/stores/cartStore';
import { CartPage } from './CartPage';

vi.mock('@/api/consumer', () => ({
  consumerApi: {
    getCart: vi.fn(),
    updateCartItem: vi.fn(),
    removeCartItem: vi.fn(),
  },
}));

vi.mock('@/api/catalog', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/catalog')>();
  return {
    ...actual,
    catalogApi: {
      ...actual.catalogApi,
      listStores: vi.fn(),
    },
  };
});

import { catalogApi } from '@/api/catalog';
import { consumerApi } from '@/api/consumer';

const consumerMock = vi.mocked(consumerApi);
const catalogMock = vi.mocked(catalogApi);

const cart: Cart = {
  store_id: 'store-1',
  items: [
    {
      id: 'item-1',
      cart_id: 'cart-1',
      store_id: 'store-1',
      sku_id: 'sku-1',
      product_id: 'product-1',
      title: '星曜 X1 轻薄智能手机',
      spec_json: { 颜色: '雾海蓝' },
      image_url: '/seed/placeholders/digital_phone.svg',
      unit_price_cents: 1000,
      line_amount_cents: 2000,
      available: 5,
      quantity: 2,
      selected: true,
      valid: true,
    },
    {
      id: 'item-2',
      cart_id: 'cart-1',
      store_id: 'store-1',
      sku_id: 'sku-2',
      product_id: 'product-2',
      title: '失效商品',
      unit_price_cents: 500,
      line_amount_cents: 1000,
      available: 0,
      quantity: 2,
      selected: true,
      valid: false,
      invalid_reason: '商品已下架',
    },
  ],
  total_item_cents: 3000,
  selected_amount_cents: 2000,
  item_count: 4,
};

function renderCart(entry = '/cart?store_id=store-1') {
  return render(
    <MemoryRouter
      initialEntries={[entry]}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route path="/cart" element={<CartPage />} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('CartPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    resetCartStoreForTests();
    consumerMock.getCart.mockResolvedValue(cart);
    consumerMock.updateCartItem.mockResolvedValue({ ...cart.items[0], quantity: 3 });
    consumerMock.removeCartItem.mockResolvedValue({ id: 'item-1', status: 'ACCEPTED' });
    catalogMock.listStores.mockResolvedValue({
      items: [{ id: 'store-1', name: '演示店铺', status: 'ACTIVE' }],
      total: 1,
      page: 1,
      page_size: 100,
    });
  });

  afterEach(() => {
    cleanup();
    resetCartStoreForTests();
  });

  it('renders cart items, backend totals and valid/invalid states', async () => {
    renderCart();
    expect(await screen.findByTestId('cart-item-item-1')).toBeInTheDocument();
    expect(screen.getByText('星曜 X1 轻薄智能手机')).toBeInTheDocument();
    expect(screen.getByText('颜色：雾海蓝')).toBeInTheDocument();
    expect(screen.getByText('¥10.00')).toBeInTheDocument();
    expect(screen.getByText('小计 ¥20.00')).toBeInTheDocument();
    expect(screen.getByTestId('invalid-item-2')).toHaveTextContent('商品已下架');
    expect(screen.getByTestId('select-item-2')).toBeDisabled();
    expect(screen.getAllByText('¥20.00').length).toBeGreaterThanOrEqual(1);
    expect(screen.getByTestId('cart-checkout')).toBeEnabled();
    expect(consumerMock.getCart).toHaveBeenCalledWith('store-1', expect.anything());
  });

  it('updates quantity/selected through API and reloads the cart', async () => {
    renderCart();
    await screen.findByTestId('cart-item-item-1');

    fireEvent.click(screen.getByTestId('increase-item-1'));
    await waitFor(() =>
      expect(consumerMock.updateCartItem).toHaveBeenCalledWith('item-1', { quantity: 3 }),
    );
    await waitFor(() => expect(consumerMock.getCart).toHaveBeenCalledTimes(2));

    fireEvent.click(screen.getByTestId('select-item-1'));
    await waitFor(() =>
      expect(consumerMock.updateCartItem).toHaveBeenCalledWith('item-1', { selected: false }),
    );
  });

  it('removes an item after confirmation and shows empty state after reload', async () => {
    consumerMock.getCart
      .mockResolvedValueOnce(cart)
      .mockResolvedValue({ store_id: 'store-1', items: [], total_item_cents: 0, selected_amount_cents: 0 });
    renderCart();
    await screen.findByTestId('cart-item-item-1');

    fireEvent.click(screen.getByTestId('remove-item-1'));
    fireEvent.click(await screen.findByRole('button', { name: '确认删除' }));
    await waitFor(() => expect(consumerMock.removeCartItem).toHaveBeenCalledWith('item-1'));
    expect(await screen.findByText('购物车为空')).toBeInTheDocument();
  });

  it('blocks checkout for cross-store items and automatically loads all stores when store_id is omitted', async () => {
    consumerMock.getCart.mockResolvedValueOnce({
      ...cart,
      items: [{ ...cart.items[0], store_id: 'store-2' }],
    });
    const first = renderCart();
    expect(await screen.findByTestId('cart-cross-store')).toBeInTheDocument();
    expect(screen.getByTestId('cart-checkout')).toBeDisabled();
    first.unmount();

    consumerMock.getCart.mockClear();
    catalogMock.listStores.mockResolvedValueOnce({
      items: [
        { id: 'store-1', name: '演示店铺一', status: 'ACTIVE' },
        { id: 'store-2', name: '演示店铺二', status: 'ACTIVE' },
      ],
      total: 2,
      page: 1,
      page_size: 100,
    });
    consumerMock.getCart.mockImplementation(async (storeId) => {
      if (storeId === 'store-2') {
        return {
          store_id: 'store-2',
          items: [],
          total_item_cents: 0,
          selected_amount_cents: 0,
        };
      }
      return cart;
    });
    const second = renderCart('/cart');
    expect(await screen.findByTestId('cart-store-store-1')).toBeInTheDocument();
    expect(screen.queryByTestId('cart-store-store-2')).not.toBeInTheDocument();
    expect(catalogMock.listStores).toHaveBeenCalled();
    expect(consumerMock.getCart).toHaveBeenCalledWith('store-1', expect.anything());
    expect(consumerMock.getCart).toHaveBeenCalledWith('store-2', expect.anything());
    second.unmount();
  });

  it('shows error state with retry when cart loading fails', async () => {
    consumerMock.getCart
      .mockRejectedValueOnce(new Error('network down'))
      .mockResolvedValue(cart);
    renderCart();
    expect(await screen.findByText('购物车加载失败')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(await screen.findByTestId('cart-item-item-1')).toBeInTheDocument();
  });
});
