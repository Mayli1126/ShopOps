import { describe, expect, it } from 'vitest';
import type { Cart, CartItem, Order } from '@/api/types';
import {
  canCancelOrder,
  canEditOrderAddress,
  cartHasCrossStoreItems,
  formatAddressSnapshot,
  formatDateTime,
  formatPriceCents,
  isValidPhone,
  orderStatusColor,
  orderStatusLabel,
  selectedValidCartItems,
  validCartQuantity,
} from './consumerUtils';

function item(overrides: Partial<CartItem> = {}): CartItem {
  return {
    id: 'item-1',
    store_id: 'store-1',
    sku_id: 'sku-1',
    quantity: 2,
    selected: true,
    valid: true,
    ...overrides,
  };
}

const cart: Cart = {
  store_id: 'store-1',
  items: [
    item(),
    item({ id: 'item-2', quantity: 3, selected: false }),
    item({ id: 'item-invalid', quantity: 4, valid: false, selected: true }),
    item({ id: 'item-other-store', store_id: 'store-2', quantity: 1, selected: false }),
  ],
};

describe('consumer utilities', () => {
  it('counts only valid quantities and selected valid items', () => {
    expect(validCartQuantity(cart)).toBe(6);
    expect(validCartQuantity(null)).toBe(0);
    expect(selectedValidCartItems(cart).map((row) => row.id)).toEqual(['item-1']);
    expect(cartHasCrossStoreItems(cart, 'store-1')).toBe(true);
    expect(cartHasCrossStoreItems({ store_id: 'store-2', items: [item({ store_id: 'store-2' })] }, 'store-2')).toBe(false);
    expect(cartHasCrossStoreItems({ store_id: 'store-1', items: [item()] }, 'store-1')).toBe(false);
  });

  it('validates phone, formats prices/dates and maps order states', () => {
    expect(isValidPhone(' 13800138000 ')).toBe(true);
    expect(isValidPhone('12800138000')).toBe(false);
    expect(isValidPhone('1380013800')).toBe(false);
    expect(formatPriceCents(12345)).toBe('¥123.45');
    expect(formatDateTime('2026-12-25T10:20:30')).toBe('2026-12-25 10:20');
    expect(formatDateTime(null)).toBe('—');
    expect(orderStatusLabel('PENDING_PAYMENT')).toBe('待支付');
    expect(orderStatusLabel('UNKNOWN')).toBe('UNKNOWN');
    expect(orderStatusColor('CANCELLED')).toBe('default');
    expect(formatAddressSnapshot({ recipient: '张三', phone: '13800138000', province: '浙江省', city: '杭州市', district: '西湖区', detail: '1 号' })).toBe('浙江省 杭州市 西湖区 1 号');
  });

  it('restricts cancel to pending payment and address edits to pre-shipment states', () => {
    const order = (status: Order['status']): Order => ({
      id: 'order-1',
      order_source: 'NORMAL',
      status,
      payable_cents: 100,
    });
    expect(canCancelOrder(order('PENDING_PAYMENT'))).toBe(true);
    expect(canCancelOrder(order('PAID'))).toBe(false);
    expect(canEditOrderAddress(order('PENDING_PAYMENT'))).toBe(true);
    expect(canEditOrderAddress(order('PAID'))).toBe(true);
    expect(canEditOrderAddress(order('SHIPPED'))).toBe(false);
    expect(canEditOrderAddress(order('CANCELLED'))).toBe(false);
  });
});
