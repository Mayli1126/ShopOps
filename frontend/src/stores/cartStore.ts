import { create } from 'zustand';
import { catalogApi } from '@/api/catalog';
import { consumerApi } from '@/api/consumer';
import type { Cart } from '@/api/types';
import { validCartQuantity } from '@/pages/consumer/consumerUtils';

export interface CartBadgeState {
  storeId: string | null;
  count: number;
  setCartSummary: (storeId: string, cart: Cart) => void;
  setStoreId: (storeId: string | null) => void;
  clearCart: () => void;
  refreshCart: (storeId: string) => Promise<void>;
  refreshAllCarts: () => Promise<void>;
}

export const useCartStore = create<CartBadgeState>()((set, get) => ({
  storeId: null,
  count: 0,

  setCartSummary(storeId: string, cart: Cart) {
    set({ storeId, count: validCartQuantity(cart) });
  },

  setStoreId(storeId: string | null) {
    if (get().storeId === storeId) return;
    set({ storeId, count: 0 });
  },

  clearCart() {
    set({ storeId: null, count: 0 });
  },

  async refreshCart(storeId: string) {
    const cart = await consumerApi.getCart(storeId);
    if (get().storeId && get().storeId !== storeId) return;
    set({ storeId, count: validCartQuantity(cart) });
  },

  async refreshAllCarts() {
    const storePage = await catalogApi.listStores({ page: 1, page_size: 100 });
    const stores = storePage.items ?? [];
    if (stores.length === 0) {
      set({ storeId: null, count: 0 });
      return;
    }
    const carts = await Promise.all(
      stores.map((store) => consumerApi.getCart(store.id).catch(() => null)),
    );
    let total = 0;
    let firstNonEmptyStore: string | null = null;
    carts.forEach((cart, idx) => {
      if (!cart) return;
      const qty = validCartQuantity(cart);
      total += qty;
      if (qty > 0 && !firstNonEmptyStore) {
        firstNonEmptyStore = stores[idx].id;
      }
    });
    set({ storeId: firstNonEmptyStore ?? get().storeId, count: total });
  },
}));

export function resetCartStoreForTests(): void {
  useCartStore.setState({ storeId: null, count: 0 });
}
