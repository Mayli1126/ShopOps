import { describe, expect, it } from 'vitest';
import type { Logistics, LogisticsEvent, Order } from '@/api/types';
import {
  canConfirmReceipt,
  canCreateReview,
  canShipOrder,
  findReviewForItem,
  formatOpsAddress,
  getMockLogisticsEventCodes,
  hasActiveRefund,
  isSafeImageUrl,
  logisticsStatusLabel,
  maskPhone,
  mockLogisticsEventLabel,
  parseReviewImagesText,
  reviewedOrderItemIds,
  sortLogisticsEvents,
  unreviewedOrderItems,
} from './logisticsUtils';

function order(overrides: Partial<Order> = {}): Order {
  return {
    id: 'order-1',
    order_source: 'NORMAL',
    status: 'SHIPPED',
    payable_cents: 100,
    ...overrides,
  };
}

function event(id: string, event_time: string, event_code: LogisticsEvent['event_code'] = 'IN_TRANSIT'): LogisticsEvent {
  return { id, event_code, event_time };
}

describe('logistics utilities (D23)', () => {
  it('sorts events by event_time ASC then id ASC and maps status/event labels', () => {
    const sorted = sortLogisticsEvents([
      event('b', '2026-12-25T10:00:00'),
      event('a', '2026-12-25T10:00:00'),
      event('c', '2026-12-25T09:00:00'),
    ]);
    expect(sorted.map((item) => item.id)).toEqual(['c', 'a', 'b']);
    expect(logisticsStatusLabel('DELIVERED')).toBe('已签收');
    expect(logisticsStatusLabel('UNKNOWN')).toBe('UNKNOWN');
    expect(mockLogisticsEventLabel('PICKED_UP')).toBe('模拟揽收');
  });

  it('handles confirm-receipt/review status matrix and reviewed items', () => {
    expect(canConfirmReceipt(order({ status: 'SHIPPED' }))).toBe(true);
    expect(canConfirmReceipt(order({ status: 'DELIVERED' }))).toBe(true);
    expect(canConfirmReceipt(order({ status: 'PAID' }))).toBe(false);
    expect(canConfirmReceipt(order({ status: 'COMPLETED' }))).toBe(false);
    expect(canCreateReview(order({ status: 'COMPLETED' }))).toBe(true);
    expect(canCreateReview(order({ status: 'DELIVERED' }))).toBe(false);

    const orderWithReviews = order({
      status: 'COMPLETED',
      items: [
        { id: 'item-1', sku_id: 'sku-1', quantity: 1, line_amount_cents: 100, paid_amount_cents: 100 },
        { id: 'item-2', sku_id: 'sku-2', quantity: 1, line_amount_cents: 100, paid_amount_cents: 100 },
      ],
      reviews: [{ id: 'review-1', order_item_id: 'item-1', rating: 5 }],
    });
    expect([...reviewedOrderItemIds(orderWithReviews)]).toEqual(['item-1']);
    expect(unreviewedOrderItems(orderWithReviews).map((item) => item.id)).toEqual(['item-2']);
    expect(findReviewForItem(orderWithReviews, 'item-1')?.rating).toBe(5);
  });

  it('validates safe review image URLs and count/length limits', () => {
    expect(isSafeImageUrl('https://example.com/a.png')).toBe(true);
    expect(isSafeImageUrl('/seed/placeholders/digital_phone.svg')).toBe(true);
    expect(isSafeImageUrl('javascript:alert(1)')).toBe(false);
    expect(isSafeImageUrl('data:image/png;base64,abc')).toBe(false);
    expect(isSafeImageUrl('//evil.example/x.png')).toBe(false);
    expect(isSafeImageUrl('')).toBe(false);
    expect(parseReviewImagesText('/a.png\n\nhttps://b.example/b.png').images).toEqual([
      '/a.png',
      'https://b.example/b.png',
    ]);
    expect(parseReviewImagesText('javascript:alert(1)').error).toContain('http(s)');
    expect(parseReviewImagesText(Array.from({ length: 10 }, (_, i) => `/img-${i}.png`).join('\n')).error).toContain('最多');
    expect(parseReviewImagesText(`/${'a'.repeat(1025)}`).error).toContain('1024');
  });

  it('masks phone/address for ops and applies refund/ship/mock capability rules', () => {
    expect(maskPhone('13800138000')).toBe('138****8000');
    expect(maskPhone('1234')).toBe('***');
    expect(
      formatOpsAddress({
        recipient: '张三',
        phone: '13800138000',
        province: '浙江省',
        city: '杭州市',
        district: '西湖区',
        detail: '文三路 1 号',
      }),
    ).toBe('张三 138****8000 浙江省 杭州市 西湖区 文三路 1 号');

    expect(hasActiveRefund({ has_active_refund: true })).toBe(true);
    expect(hasActiveRefund({ has_active_refund: false })).toBe(false);
    expect(
      hasActiveRefund({
        refunds: [{ id: 'r1', order_id: 'o1', refund_type: 'REFUND_ONLY', status: 'REFUNDING', amount_cents: 100 }],
      }),
    ).toBe(true);
    expect(
      hasActiveRefund({
        refunds: [
          {
            id: 'r1',
            order_id: 'o1',
            refund_type: 'REFUND_ONLY',
            status: 'SUCCEEDED',
            amount_cents: 100,
          },
        ],
      }),
    ).toBe(false);

    expect(canShipOrder('STORE_ADMIN', 'NONE')).toBe(true);
    expect(canShipOrder('OPS', 'NONE')).toBe(true);
    expect(canShipOrder('CS', 'NONE')).toBe(false);
    expect(canShipOrder('APPROVER', 'NONE')).toBe(false);
    expect(canShipOrder('STORE_ADMIN', 'PLATFORM_ADMIN')).toBe(false);

    const logistics: Logistics = {
      id: 'l1',
      order_id: 'o1',
      tracking_no: 'T1',
      status: 'CREATED',
      mock_logistics: { available: true, provider: 'mock', event_codes: ['PICKED_UP', 'DELIVERED'] },
    };
    expect(getMockLogisticsEventCodes(logistics)).toEqual(['PICKED_UP', 'DELIVERED']);
    expect(
      getMockLogisticsEventCodes({
        ...logistics,
        mock_logistics: { available: false, provider: 'mock', event_codes: ['PICKED_UP'] },
      }),
    ).toEqual([]);
    expect(getMockLogisticsEventCodes({ ...logistics, mock_logistics: null })).toEqual([]);
  });
});
