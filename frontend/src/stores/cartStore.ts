import { create } from 'zustand';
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
}));

export function resetCartStoreForTests(): void {
  useCartStore.setState({ storeId: null, count: 0 });
}
