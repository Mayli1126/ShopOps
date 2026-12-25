import dayjs from 'dayjs';
import { formatPriceCents, formatSkuSpecs } from '@/pages/mall/catalogUtils';
import type { Address, AddressSnapshot, Cart, CartItem, Order, OrderStatus } from '@/api/types';

export { formatPriceCents, formatSkuSpecs };

export const ADDRESS_PHONE_PATTERN = /^1[3-9]\d{9}$/;

export const ORDER_STATUS_LABELS: Record<OrderStatus, string> = {
  PENDING_PAYMENT: '待支付',
  PAID: '已支付',
  SHIPPED: '已发货',
  DELIVERED: '已送达',
  COMPLETED: '已完成',
  CANCELLED: '已取消',
};

const ORDER_STATUS_COLORS: Record<OrderStatus, string> = {
  PENDING_PAYMENT: 'orange',
  PAID: 'blue',
  SHIPPED: 'cyan',
  DELIVERED: 'green',
  COMPLETED: 'green',
  CANCELLED: 'default',
};

const PAYMENT_STATUS_LABELS: Record<string, string> = {
  PENDING: '支付处理中',
  SUCCEEDED: '支付成功',
  FAILED: '支付失败',
  TIMEOUT: '支付超时',
  CANCELLED: '支付已取消',
};

const REFUND_STATUS_LABELS: Record<string, string> = {
  PENDING_APPROVAL: '待审批',
  APPROVED: '已批准',
  AWAITING_RETURN: '待退货',
  INSPECTING: '质检中',
  REFUNDING: '退款处理中',
  SUCCEEDED: '退款成功',
  FAILED: '退款失败',
  REJECTED: '已拒绝',
  CANCELLED: '已取消',
};

export function orderStatusLabel(status: string): string {
  return ORDER_STATUS_LABELS[status as OrderStatus] ?? status;
}

export function orderStatusColor(status: string): string {
  return ORDER_STATUS_COLORS[status as OrderStatus] ?? 'default';
}

export function paymentStatusLabel(status: string): string {
  return PAYMENT_STATUS_LABELS[status] ?? status;
}

export function refundStatusLabel(status: string): string {
  return REFUND_STATUS_LABELS[status] ?? status;
}

export function formatDateTime(value?: string | null): string {
  if (!value) return '—';
  const parsed = dayjs(value);
  return parsed.isValid() ? parsed.format('YYYY-MM-DD HH:mm') : value;
}

export function isValidPhone(value: string): boolean {
  return ADDRESS_PHONE_PATTERN.test(value.trim());
}

export function isCartItemValid(item: CartItem): boolean {
  return item.valid !== false;
}

export function selectedValidCartItems(cart: Cart | null | undefined): CartItem[] {
  return (cart?.items ?? []).filter((item) => item.selected && isCartItemValid(item));
}

export function validCartQuantity(cart: Cart | null | undefined): number {
  const items = cart?.items ?? [];
  return items
    .filter(isCartItemValid)
    .reduce((sum, item) => sum + Math.max(0, item.quantity), 0);
}

export function cartHasCrossStoreItems(cart: Cart | null | undefined, storeId: string): boolean {
  return (cart?.items ?? []).some((item) => item.store_id && item.store_id !== storeId);
}

export function canCancelOrder(order: Pick<Order, 'status'>): boolean {
  return order.status === 'PENDING_PAYMENT';
}

export function canEditOrderAddress(order: Pick<Order, 'status'>): boolean {
  return order.status === 'PENDING_PAYMENT' || order.status === 'PAID';
}

export function formatAddress(address: Address): string {
  return [address.province, address.city, address.district, address.detail]
    .filter((part) => Boolean(part))
    .join(' ');
}

export function formatAddressSnapshot(snapshot?: AddressSnapshot | null): string {
  if (!snapshot) return '暂无收货地址信息';
  return [snapshot.province, snapshot.city, snapshot.district, snapshot.detail]
    .filter((part) => Boolean(part))
    .join(' ');
}
