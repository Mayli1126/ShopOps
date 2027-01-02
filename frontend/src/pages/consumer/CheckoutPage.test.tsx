import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { Address, Cart, CheckoutPreview, Order } from '@/api/types';
import { resetCartStoreForTests } from '@/stores/cartStore';
import { CheckoutPage } from './CheckoutPage';

vi.mock('@/api/consumer', () => ({
  consumerApi: {
    getCart: vi.fn(),
    listAddresses: vi.fn(),
    previewCheckout: vi.fn(),
    createOrder: vi.fn(),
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

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (reason?: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

const cart: Cart = {
  store_id: 'store-1',
  items: [
    {
      id: 'item-1',
      store_id: 'store-1',
      sku_id: 'sku-1',
      product_id: 'product-1',
      title: '星曜 X1 轻薄智能手机',
      spec_json: { 颜色: '雾海蓝' },
      image_url: '/seed/placeholders/digital_phone.svg',
      unit_price_cents: 10000,
      line_amount_cents: 20000,
      available: 5,
      quantity: 2,
      selected: true,
      valid: true,
    },
    {
      id: 'item-2',
      store_id: 'store-1',
      sku_id: 'sku-2',
      product_id: 'product-2',
      title: '未选中商品',
      unit_price_cents: 1000,
      quantity: 1,
      selected: false,
      valid: true,
    },
  ],
  total_item_cents: 21000,
  selected_amount_cents: 20000,
};

const addresses: Address[] = [
  {
    id: 'addr-1',
    recipient: '张三',
    phone: '13800138000',
    province: '浙江省',
    city: '杭州市',
    district: '西湖区',
    detail: '文三路 1 号',
    is_default: true,
  },
  {
    id: 'addr-2',
    recipient: '李四',
    phone: '13900139000',
    province: '江苏省',
    city: '南京市',
    detail: '中山路 2 号',
    is_default: false,
  },
];

const preview: CheckoutPreview = {
  total_item_cents: 10000,
  discount_cents: 100,
  freight_cents: 500,
  payable_cents: 9999,
  address_id: 'addr-1',
  items: [
    {
      cart_item_id: 'item-1',
      product_id: 'product-1',
      sku_id: 'sku-1',
      title: '星曜 X1 轻薄智能手机',
      spec_json: { 颜色: '雾海蓝' },
      image_url: '/seed/placeholders/digital_phone.svg',
      unit_price_cents: 10000,
      quantity: 2,
      line_amount_cents: 20000,
      valid: true,
    },
  ],
};

const order: Order = {
  id: 'order-1',
  store_id: 'store-1',
  order_source: 'NORMAL',
  status: 'PENDING_PAYMENT',
  payable_cents: 9999,
  items: [],
};

function LocationProbe() {
  const location = useLocation();
  return <div data-testid="location">{`${location.pathname}${location.search}`}</div>;
}

function renderCheckout(entry = '/checkout?store_id=store-1') {
  return render(
    <MemoryRouter
      initialEntries={[entry]}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route
          path="/checkout"
          element={
            <>
              <CheckoutPage />
              <LocationProbe />
            </>
          }
        />
        <Route
          path="/orders/:id"
          element={
            <div data-testid="order-detail-route">
              order-detail
              <LocationProbe />
            </div>
          }
        />
      </Routes>
    </MemoryRouter>,
  );
}

describe('CheckoutPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    resetCartStoreForTests();
    consumerMock.getCart.mockResolvedValue(cart);
    consumerMock.listAddresses.mockResolvedValue({
      items: addresses,
      total: 2,
      page: 1,
      page_size: 100,
    });
    consumerMock.previewCheckout.mockResolvedValue(preview);
    consumerMock.createOrder.mockResolvedValue(order);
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

  it('loads selected items/address and renders backend preview amounts without frontend math', async () => {
    renderCheckout();
    expect(await screen.findByTestId('checkout-payable')).toHaveTextContent('应付金额：¥99.99');
    expect(screen.getByTestId('checkout-item-item-1')).toHaveTextContent('星曜 X1 轻薄智能手机');
    expect(screen.getByText('商品金额：¥100.00')).toBeInTheDocument();
    expect(screen.getByText('优惠金额：-¥1.00')).toBeInTheDocument();
    expect(screen.getByText('运费：¥5.00')).toBeInTheDocument();
    expect(screen.getByTestId('coupon-placeholder')).toHaveTextContent('待 T18 接入');

    expect(consumerMock.getCart).toHaveBeenCalledWith('store-1', expect.anything());
    expect(consumerMock.previewCheckout).toHaveBeenCalledWith(
      { store_id: 'store-1', address_id: 'addr-1', cart_item_ids: ['item-1'] },
      expect.anything(),
    );
    const payload = consumerMock.previewCheckout.mock.calls[0][0] as unknown as Record<string, unknown>;
    expect(payload.coupon_id).toBeUndefined();
  });

  it('submits an order with a UUIDv7 idempotency key, prevents double submit and navigates to detail', async () => {
    const pending = deferred<Order>();
    consumerMock.createOrder.mockReturnValueOnce(pending.promise);
    renderCheckout();
    await screen.findByTestId('checkout-payable');

    const submit = screen.getByTestId('submit-order');
    fireEvent.click(submit);
    fireEvent.click(submit);
    await waitFor(() => expect(consumerMock.createOrder).toHaveBeenCalledTimes(1));
    const [payload, key] = consumerMock.createOrder.mock.calls[0];
    expect(payload).toEqual({
      store_id: 'store-1',
      address_id: 'addr-1',
      cart_item_ids: ['item-1'],
    });
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(key[14]).toBe('7');

    pending.resolve(order);
    expect(await screen.findByTestId('order-detail-route')).toBeInTheDocument();
    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('/orders/order-1'));
  });

  it('reuses the same idempotency key after a failed order submission and shows readable errors', async () => {
    consumerMock.createOrder
      .mockRejectedValueOnce(new ApiError({ code: 'INVENTORY_INSUFFICIENT', httpStatus: 409 }))
      .mockResolvedValueOnce(order);
    renderCheckout();
    await screen.findByTestId('checkout-payable');

    fireEvent.click(screen.getByTestId('submit-order'));
    expect(await screen.findByTestId('order-submit-error')).toBeInTheDocument();
    expect(consumerMock.createOrder).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByTestId('submit-order'));
    await waitFor(() => expect(consumerMock.createOrder).toHaveBeenCalledTimes(2));
    expect(consumerMock.createOrder.mock.calls[0][1]).toBe(consumerMock.createOrder.mock.calls[1][1]);
    expect(await screen.findByTestId('order-detail-route')).toBeInTheDocument();
  });

  it('requires an address and shows preview errors without allowing submit', async () => {
    consumerMock.listAddresses.mockResolvedValueOnce({ items: [], total: 0, page: 1, page_size: 100 });
    const first = renderCheckout();
    expect(await screen.findByText('还没有收货地址')).toBeInTheDocument();
    expect(consumerMock.previewCheckout).not.toHaveBeenCalled();
    first.unmount();

    consumerMock.previewCheckout.mockRejectedValueOnce(
      new ApiError({ code: 'CART_ITEM_INVALID', httpStatus: 422 }),
    );
    renderCheckout();
    expect(await screen.findByTestId('checkout-preview-error')).toHaveTextContent('结算预览失败');
    expect(screen.getByTestId('submit-order')).toBeDisabled();
    expect(consumerMock.createOrder).not.toHaveBeenCalled();
  });

  it('guides back to cart when store_id is missing and does not call APIs', async () => {
    renderCheckout('/checkout');
    expect(await screen.findByText('请先从购物车选择商品结算')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '前往购物车' }).closest('a')).toHaveAttribute('href', '/cart');
    expect(consumerMock.getCart).not.toHaveBeenCalled();
    expect(consumerMock.listAddresses).not.toHaveBeenCalled();
  });
});
