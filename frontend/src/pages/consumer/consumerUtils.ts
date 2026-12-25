import dayjs from 'dayjs';
import { formatPriceCents, formatSkuSpecs } from '@/pages/mall/catalogUtils';
import type {
  Address,
  AddressSnapshot,
  Cart,
  CartItem,
  MockPaymentOutcome,
  Order,
  OrderStatus,
  Payment,
  PaymentStatus,
  PaymentSummary,
} from '@/api/types';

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

const PAYMENT_STATUS_COLORS: Record<PaymentStatus, string> = {
  PENDING: 'orange',
  SUCCEEDED: 'green',
  FAILED: 'red',
  TIMEOUT: 'default',
  CANCELLED: 'default',
};

export function paymentStatusColor(status: string): string {
  return PAYMENT_STATUS_COLORS[status as PaymentStatus] ?? 'default';
}

function toPaymentSummary(payment: Payment): PaymentSummary {
  return {
    id: payment.id,
    order_id: payment.order_id,
    amount_cents: payment.amount_cents,
    attempt_no: payment.attempt_no,
    status: payment.status,
    channel: payment.channel ?? null,
    paid_at: payment.paid_at ?? null,
    mock_payment: payment.mock_payment ?? null,
  };
}

/** Safe latest-payment summary for list/detail (D22 prefers order.latest_payment). */
export function latestPaymentSummary(order: Order): PaymentSummary | null {
  if (order.latest_payment) return order.latest_payment;
  const payments = order.payments ?? [];
  if (payments.length === 0) return null;
  const latest = [...payments].sort((a, b) => b.attempt_no - a.attempt_no)[0];
  return toPaymentSummary(latest);
}

export function isPaymentExpired(order: Pick<Order, 'payment_deadline_at'>, now = Date.now()): boolean {
  if (!order.payment_deadline_at) return false;
  const deadline = Date.parse(order.payment_deadline_at);
  if (Number.isNaN(deadline)) return false;
  return now >= deadline;
}

export type PaymentUiState =
  | 'pay'
  | 'repay'
  | 'pending_payment'
  | 'awaiting_refresh'
  | 'paid'
  | 'cancelled'
  | 'expired'
  | 'none';

/**
 * D22 payment button matrix:
 * - Only PENDING_PAYMENT + unexpired can initiate/retry.
 * - FAILED/TIMEOUT can retry; PENDING waits for callback; SUCCEEDED with
 *   pending order is an anomaly that only refreshes; terminal order states
 *   and expired deadlines never expose pay/mock actions.
 */
export function getPaymentUiState(
  order: Pick<Order, 'status' | 'payment_deadline_at'>,
  summary: PaymentSummary | null,
  now = Date.now(),
): PaymentUiState {
  if (order.status === 'PAID') return 'paid';
  if (order.status === 'CANCELLED') return 'cancelled';
  if (order.status !== 'PENDING_PAYMENT') return 'none';
  if (isPaymentExpired(order, now)) return 'expired';
  if (!summary) return 'pay';
  switch (summary.status) {
    case 'FAILED':
    case 'TIMEOUT':
      return 'repay';
    case 'PENDING':
      return 'pending_payment';
    case 'SUCCEEDED':
      return 'awaiting_refresh';
    case 'CANCELLED':
      return 'cancelled';
    default:
      return 'pay';
  }
}

/** Mock actions are driven solely by backend mock_payment metadata (never env vars). */
export function getMockPaymentOutcomes(
  order: Pick<Order, 'status' | 'payment_deadline_at'>,
  summary: PaymentSummary | null,
  now = Date.now(),
): MockPaymentOutcome[] {
  if (!summary?.mock_payment?.available) return [];
  if (order.status !== 'PENDING_PAYMENT') return [];
  if (summary.status !== 'PENDING') return [];
  if (isPaymentExpired(order, now)) return [];
  const outcomes = summary.mock_payment.outcomes.filter(
    (outcome): outcome is MockPaymentOutcome => outcome === 'SUCCESS' || outcome === 'FAILED',
  );
  return Array.from(new Set(outcomes));
}

export function mockPaymentOutcomeLabel(outcome: MockPaymentOutcome): string {
  return outcome === 'SUCCESS' ? '模拟支付成功' : '模拟支付失败';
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
