import { canWriteStoreBusiness } from '@/auth/access';
import type {
  AddressSnapshot,
  Logistics,
  LogisticsEvent,
  LogisticsEventCode,
  LogisticsStatus,
  MockLogisticsEventCode,
  Order,
  OrderItem,
  Review,
} from '@/api/types';
import type { StoreRole } from '@/types';
import { formatDateTime } from './consumerUtils';

export const LOGISTICS_STATUS_LABELS: Record<LogisticsStatus, string> = {
  CREATED: '待揽收',
  PICKED_UP: '已揽收',
  IN_TRANSIT: '运输中',
  OUT_FOR_DELIVERY: '派送中',
  DELIVERED: '已签收',
  STALLED: '物流停滞',
  EXCEPTION: '物流异常',
};

export const LOGISTICS_STATUS_COLORS: Record<LogisticsStatus, string> = {
  CREATED: 'default',
  PICKED_UP: 'blue',
  IN_TRANSIT: 'cyan',
  OUT_FOR_DELIVERY: 'blue',
  DELIVERED: 'green',
  STALLED: 'orange',
  EXCEPTION: 'red',
};

export const LOGISTICS_EVENT_LABELS: Record<LogisticsEventCode, string> = {
  CREATED: '物流单创建',
  PICKED_UP: '已揽收',
  IN_TRANSIT: '运输中',
  OUT_FOR_DELIVERY: '派送中',
  DELIVERED: '已签收',
  STALLED: '物流停滞',
  EXCEPTION: '物流异常',
};

export const MOCK_LOGISTICS_EVENT_LABELS: Record<MockLogisticsEventCode, string> = {
  PICKED_UP: '模拟揽收',
  IN_TRANSIT: '模拟运输中',
  OUT_FOR_DELIVERY: '模拟派送',
  DELIVERED: '模拟签收',
  EXCEPTION: '模拟异常',
};

export const MOCK_LOGISTICS_EVENT_CODES: MockLogisticsEventCode[] = [
  'PICKED_UP',
  'IN_TRANSIT',
  'OUT_FOR_DELIVERY',
  'DELIVERED',
  'EXCEPTION',
];

export function logisticsStatusLabel(status: string): string {
  return LOGISTICS_STATUS_LABELS[status as LogisticsStatus] ?? status;
}

export function logisticsStatusColor(status: string): string {
  return LOGISTICS_STATUS_COLORS[status as LogisticsStatus] ?? 'default';
}

export function logisticsEventLabel(eventCode: string): string {
  return LOGISTICS_EVENT_LABELS[eventCode as LogisticsEventCode] ?? eventCode;
}

export function mockLogisticsEventLabel(eventCode: MockLogisticsEventCode): string {
  return MOCK_LOGISTICS_EVENT_LABELS[eventCode] ?? eventCode;
}

const MOCK_LOGISTICS_OUTCOME_LABELS: Record<string, string> = {
  PROCESSED: '已处理',
  DUPLICATE: '重复事件',
  OUT_OF_ORDER: '乱序事件',
  IGNORED: '已忽略',
};

export function mockLogisticsOutcomeLabel(outcome: string): string {
  return MOCK_LOGISTICS_OUTCOME_LABELS[outcome] ?? outcome;
}

/** D23: events are ordered by event_time ASC, id ASC for timeline rendering. */
export function sortLogisticsEvents(events: LogisticsEvent[] = []): LogisticsEvent[] {
  return [...events].sort((a, b) => {
    const timeA = Date.parse(a.event_time);
    const timeB = Date.parse(b.event_time);
    if (!Number.isNaN(timeA) && !Number.isNaN(timeB) && timeA !== timeB) return timeA - timeB;
    if (Number.isNaN(timeA) || Number.isNaN(timeB)) {
      const textCompare = a.event_time.localeCompare(b.event_time);
      if (textCompare !== 0) return textCompare;
    }
    return a.id.localeCompare(b.id);
  });
}

/** Consumer logistics is fetched only after shipment; paid orders show pending shipment. */
export function shouldFetchLogistics(order: Pick<Order, 'status'>): boolean {
  return order.status === 'SHIPPED' || order.status === 'DELIVERED' || order.status === 'COMPLETED';
}

/** D23: SHIPPED and DELIVERED both allow confirm-receipt. */
export function canConfirmReceipt(order: Pick<Order, 'status'>): boolean {
  return order.status === 'SHIPPED' || order.status === 'DELIVERED';
}

export function canCreateReview(order: Pick<Order, 'status'>): boolean {
  return order.status === 'COMPLETED';
}

export function reviewedOrderItemIds(order: Pick<Order, 'reviews'>): Set<string> {
  return new Set((order.reviews ?? []).map((review) => review.order_item_id));
}

export function unreviewedOrderItems(order: Pick<Order, 'items' | 'reviews'>): OrderItem[] {
  const reviewed = reviewedOrderItemIds(order);
  return (order.items ?? []).filter((item) => !reviewed.has(item.id));
}

export function findReviewForItem(
  order: Pick<Order, 'reviews'>,
  orderItemId: string,
): Review | undefined {
  return (order.reviews ?? []).find((review) => review.order_item_id === orderItemId);
}

export function reviewStatusLabel(status?: string | null): string {
  if (status === 'PUBLISHED') return '已发布';
  if (status === 'HIDDEN') return '已隐藏';
  return status ?? '—';
}

/** Reject javascript:/data:/vbscript:/file: and protocol-relative external URLs. */
export function isSafeImageUrl(raw: string): boolean {
  const value = raw.trim();
  if (!value || value.length > 1024) return false;
  if (/[\u0000-\u001F\u007F]/.test(value)) return false;
  if (/^(javascript|data|vbscript|file):/i.test(value)) return false;
  if (/^https?:\/\//i.test(value)) return true;
  if (value.startsWith('/') && !value.startsWith('//')) return true;
  return false;
}

export const REVIEW_CONTENT_MAX_LENGTH = 2000;
export const REVIEW_IMAGES_MAX_COUNT = 9;
export const REVIEW_IMAGE_MAX_LENGTH = 1024;

export function parseReviewImagesText(text: string): { images: string[]; error?: string } {
  const images = text
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter((line) => line.length > 0);
  if (images.length > REVIEW_IMAGES_MAX_COUNT) {
    return { images, error: `最多添加 ${REVIEW_IMAGES_MAX_COUNT} 张图片` };
  }
  for (const image of images) {
    if (image.length > REVIEW_IMAGE_MAX_LENGTH) {
      return { images, error: '单张图片地址不能超过 1024 个字符' };
    }
    if (!isSafeImageUrl(image)) {
      return { images, error: '图片地址仅支持 http(s):// 或站内相对路径' };
    }
  }
  return { images };
}

export function maskPhone(phone?: string | null): string {
  if (!phone) return '—';
  const value = phone.trim();
  if (value.length <= 4) return '***';
  if (/^1[3-9]\d{9}$/.test(value)) return `${value.slice(0, 3)}****${value.slice(-4)}`;
  return `${value.slice(0, 2)}***${value.slice(-2)}`;
}

export function formatOpsAddress(snapshot?: AddressSnapshot | null): string {
  if (!snapshot) return '暂无收货地址信息';
  const region = [snapshot.province, snapshot.city, snapshot.district, snapshot.detail]
    .filter(Boolean)
    .join(' ');
  return `${snapshot.recipient} ${maskPhone(snapshot.phone)} ${region}`;
}

export const ACTIVE_REFUND_STATUSES = ['PENDING_APPROVAL', 'APPROVED', 'REFUNDING'] as const;

export function hasActiveRefund(order: Pick<Order, 'has_active_refund' | 'refunds'>): boolean {
  if (typeof order.has_active_refund === 'boolean') return order.has_active_refund;
  return (order.refunds ?? []).some((refund) =>
    (ACTIVE_REFUND_STATUSES as readonly string[]).includes(refund.status),
  );
}

export function canShipOrder(
  storeRole: StoreRole | null,
  platformRole?: string | null,
): boolean {
  return canWriteStoreBusiness(storeRole, platformRole, ['OPS']);
}

export function getMockLogisticsEventCodes(logistics: Logistics | null | undefined): MockLogisticsEventCode[] {
  const mock = logistics?.mock_logistics;
  if (!mock?.available) return [];
  const codes = mock.event_codes.filter((code): code is MockLogisticsEventCode =>
    (MOCK_LOGISTICS_EVENT_CODES as string[]).includes(code),
  );
  return Array.from(new Set(codes));
}

export function formatLogisticsTime(value?: string | null): string {
  return formatDateTime(value);
}
