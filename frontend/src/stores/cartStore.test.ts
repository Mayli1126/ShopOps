import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Cart } from '@/api/types';
import { resetCartStoreForTests, useCartStore } from './cartStore';

vi.mock('@/api/consumer', () => ({
  consumerApi: {
    getCart: vi.fn(),
  },
}));

import { consumerApi } from '@/api/consumer';

const consumerMock = vi.mocked(consumerApi);

const cart: Cart = {
  store_id: 'store-1',
  items: [
    { id: 'item-1', sku_id: 'sku-1', quantity: 2, selected: true, valid: true },
    { id: 'item-2', sku_id: 'sku-2', quantity: 3, selected: false, valid: false },
  ],
};

describe('cartStore badge state', () => {
  beforeEach(() => {
    resetCartStoreForTests();
    vi.clearAllMocks();
  });

  afterEach(() => resetCartStoreForTests());

  it('uses valid quantity sum for badge count and refreshes from cart API', async () => {
    useCartStore.getState().setCartSummary('store-1', cart);
    expect(useCartStore.getState()).toMatchObject({ storeId: 'store-1', count: 2 });

    consumerMock.getCart.mockResolvedValueOnce({
      ...cart,
      items: [
        ...cart.items,
        { id: 'item-3', sku_id: 'sku-3', quantity: 4, selected: true, valid: true },
      ],
    });
    await useCartStore.getState().refreshCart('store-1');
    expect(useCartStore.getState()).toMatchObject({ storeId: 'store-1', count: 6 });
    expect(consumerMock.getCart).toHaveBeenCalledWith('store-1');
  });

  it('clears badge state and switches store counts', () => {
    useCartStore.getState().setCartSummary('store-1', cart);
    useCartStore.getState().setStoreId('store-2');
    expect(useCartStore.getState()).toMatchObject({ storeId: 'store-2', count: 0 });
    useCartStore.getState().setCartSummary('store-2', { ...cart, store_id: 'store-2', items: [] });
    expect(useCartStore.getState().count).toBe(0);
    useCartStore.getState().clearCart();
    expect(useCartStore.getState()).toMatchObject({ storeId: null, count: 0 });
  });
});
