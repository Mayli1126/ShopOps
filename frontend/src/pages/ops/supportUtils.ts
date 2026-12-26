import { canWriteStoreBusiness } from '@/auth/access';
import type {
  NotificationStatus,
  SupportIntent,
  SupportMessageStatus,
  SupportPriority,
  SupportSenderType,
  SupportTicketStatus,
} from '@/api/types';
import type { StoreRole } from '@/types';

export const SUPPORT_TICKET_STATUS_LABELS: Record<SupportTicketStatus, string> = {
  OPEN: '待处理',
  PROCESSING: '处理中',
  WAITING_USER: '等待用户',
  MANUAL: '人工处理',
  RESOLVED: '已解决',
  CLOSED: '已关闭',
};

export const SUPPORT_TICKET_STATUS_COLORS: Record<SupportTicketStatus, string> = {
  OPEN: 'red',
  PROCESSING: 'blue',
  WAITING_USER: 'orange',
  MANUAL: 'gold',
  RESOLVED: 'green',
  CLOSED: 'default',
};

export const SUPPORT_INTENT_LABELS: Record<SupportIntent, string> = {
  ORDER_STATUS: '订单状态',
  LOGISTICS: '物流',
  PRODUCT_INFO: '商品咨询',
  INVENTORY: '库存',
  REFUND_RETURN: '退款/退货',
  MODIFY_ADDRESS: '修改地址',
  COMPLAINT: '投诉',
  URGENT: '紧急',
  HUMAN: '人工客服',
};

export const SUPPORT_PRIORITY_LABELS: Record<SupportPriority, string> = {
  P1: 'P1 紧急',
  P2: 'P2 高',
  P3: 'P3 普通',
};

export const SUPPORT_PRIORITY_COLORS: Record<SupportPriority, string> = {
  P1: 'red',
  P2: 'orange',
  P3: 'default',
};

export const SUPPORT_SENDER_TYPE_LABELS: Record<SupportSenderType, string> = {
  USER: '用户',
  AGENT: 'Agent',
  STAFF: '客服',
  SYSTEM: '系统',
};

export const SUPPORT_MESSAGE_STATUS_LABELS: Record<SupportMessageStatus, string> = {
  DRAFT: '草稿',
  SENT: '已发送',
};

export const NOTIFICATION_STATUS_LABELS: Record<NotificationStatus, string> = {
  CREATED: '已创建',
  SENT: '已发送',
  READ: '已读',
  FAILED: '发送失败',
};

export const NOTIFICATION_STATUS_COLORS: Record<NotificationStatus, string> = {
  CREATED: 'default',
  SENT: 'blue',
  READ: 'green',
  FAILED: 'red',
};

export const SUPPORT_TICKET_STATUSES = Object.keys(
  SUPPORT_TICKET_STATUS_LABELS,
) as SupportTicketStatus[];
export const SUPPORT_INTENTS = Object.keys(SUPPORT_INTENT_LABELS) as SupportIntent[];
export const SUPPORT_PRIORITIES = Object.keys(SUPPORT_PRIORITY_LABELS) as SupportPriority[];
export const NOTIFICATION_STATUSES = Object.keys(
  NOTIFICATION_STATUS_LABELS,
) as NotificationStatus[];

export function supportTicketStatusLabel(status: string): string {
  return SUPPORT_TICKET_STATUS_LABELS[status as SupportTicketStatus] ?? status;
}

export function supportTicketStatusColor(status: string): string {
  return SUPPORT_TICKET_STATUS_COLORS[status as SupportTicketStatus] ?? 'default';
}

export function supportIntentLabel(intent?: string | null): string {
  if (!intent) return '未分类';
  return SUPPORT_INTENT_LABELS[intent as SupportIntent] ?? intent;
}

export function supportPriorityLabel(priority?: string | null): string {
  if (!priority) return '未设置';
  return SUPPORT_PRIORITY_LABELS[priority as SupportPriority] ?? priority;
}

export function supportPriorityColor(priority?: string | null): string {
  if (!priority) return 'default';
  return SUPPORT_PRIORITY_COLORS[priority as SupportPriority] ?? 'default';
}

export function supportSenderTypeLabel(senderType: string): string {
  return SUPPORT_SENDER_TYPE_LABELS[senderType as SupportSenderType] ?? senderType;
}

export function supportMessageStatusLabel(status: string): string {
  return SUPPORT_MESSAGE_STATUS_LABELS[status as SupportMessageStatus] ?? status;
}

export function notificationStatusLabel(status: string): string {
  return NOTIFICATION_STATUS_LABELS[status as NotificationStatus] ?? status;
}

export function notificationStatusColor(status: string): string {
  return NOTIFICATION_STATUS_COLORS[status as NotificationStatus] ?? 'default';
}

/** D26/D16 support permissions. */
export function canSendSupportMessage(
  storeRole: StoreRole | null,
  platformRole?: string | null,
): boolean {
  return canWriteStoreBusiness(storeRole, platformRole, ['OPS', 'CS']);
}

export function canAssignSupportTicket(
  storeRole: StoreRole | null,
  platformRole?: string | null,
): boolean {
  return canWriteStoreBusiness(storeRole, platformRole, ['OPS', 'CS']);
}

export function canTransferSupportTicket(
  storeRole: StoreRole | null,
  platformRole?: string | null,
): boolean {
  return canWriteStoreBusiness(storeRole, platformRole, ['OPS', 'CS']);
}

export function canResolveSupportTicket(
  storeRole: StoreRole | null,
  platformRole?: string | null,
): boolean {
  return canWriteStoreBusiness(storeRole, platformRole, ['OPS', 'CS', 'APPROVER']);
}

export function canCloseSupportTicket(
  storeRole: StoreRole | null,
  platformRole?: string | null,
): boolean {
  return canWriteStoreBusiness(storeRole, platformRole, ['OPS', 'CS', 'APPROVER']);
}

export function canReplySupportTicket(status: string): boolean {
  return status !== 'CLOSED';
}

export const SUPPORT_CONTENT_MAX_LENGTH = 5000;
export const SUPPORT_REASON_MAX_LENGTH = 512;
const UUID_PATTERN = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export function isSupportUuid(value: string): boolean {
  return UUID_PATTERN.test(value.trim());
}

export function validateSupportContent(
  raw: string,
  emptyMessage = '请输入消息内容',
): { value?: string; error?: string } {
  const trimmed = raw.trim();
  if (!trimmed) return { error: emptyMessage };
  if (trimmed.length > SUPPORT_CONTENT_MAX_LENGTH) {
    return { error: `内容不能超过 ${SUPPORT_CONTENT_MAX_LENGTH} 个字符` };
  }
  return { value: trimmed };
}

export function validateSupportReason(
  raw: string,
  required: boolean,
): { value?: string; error?: string } {
  const trimmed = raw.trim();
  if (required && !trimmed) return { error: '请填写原因' };
  if (trimmed.length > SUPPORT_REASON_MAX_LENGTH) {
    return { error: `原因不能超过 ${SUPPORT_REASON_MAX_LENGTH} 个字符` };
  }
  return { value: trimmed };
}

export const DEFAULT_SUPPORT_PAGE = 1;
export const DEFAULT_SUPPORT_PAGE_SIZE = 20;
export const DEFAULT_SUPPORT_SORT: 'created_at' | '-created_at' = '-created_at';

export const SUPPORT_SORT_OPTIONS = [
  { value: '-created_at', label: '最新创建' },
  { value: 'created_at', label: '最早创建' },
] as const;

function parsePositiveInt(value: string | null, fallback: number, max?: number): number {
  if (!value || !/^\d+$/.test(value)) return fallback;
  const parsed = Number(value);
  if (!Number.isSafeInteger(parsed) || parsed < 1) return fallback;
  if (max !== undefined && parsed > max) return max;
  return parsed;
}

function parseSort(value: string | null): 'created_at' | '-created_at' {
  return value === 'created_at' || value === '-created_at' ? value : DEFAULT_SUPPORT_SORT;
}

function buildPaging(params: URLSearchParams, page: number, pageSize: number, sort: string): void {
  if (page > DEFAULT_SUPPORT_PAGE) params.set('page', String(page));
  if (pageSize !== DEFAULT_SUPPORT_PAGE_SIZE) params.set('page_size', String(pageSize));
  if (sort !== DEFAULT_SUPPORT_SORT) params.set('sort', sort);
}

export interface ConsumerSupportListUrlState {
  page: number;
  pageSize: number;
  sort: 'created_at' | '-created_at';
}

export function parseConsumerSupportParams(
  searchParams: URLSearchParams,
): ConsumerSupportListUrlState {
  return {
    page: parsePositiveInt(searchParams.get('page'), DEFAULT_SUPPORT_PAGE),
    pageSize: parsePositiveInt(
      searchParams.get('page_size'),
      DEFAULT_SUPPORT_PAGE_SIZE,
      100,
    ),
    sort: parseSort(searchParams.get('sort')),
  };
}

export function buildConsumerSupportParams(state: ConsumerSupportListUrlState): URLSearchParams {
  const params = new URLSearchParams();
  buildPaging(params, state.page, state.pageSize, state.sort);
  return params;
}

export interface OpsSupportListUrlState {
  status: SupportTicketStatus | '';
  priority: SupportPriority | '';
  intent: SupportIntent | '';
  page: number;
  pageSize: number;
  sort: 'created_at' | '-created_at';
}

export function parseOpsSupportParams(searchParams: URLSearchParams): OpsSupportListUrlState {
  const status = searchParams.get('status') ?? '';
  const priority = searchParams.get('priority') ?? '';
  const intent = searchParams.get('intent') ?? '';
  return {
    status: (SUPPORT_TICKET_STATUSES as string[]).includes(status)
      ? (status as SupportTicketStatus)
      : '',
    priority: (SUPPORT_PRIORITIES as string[]).includes(priority)
      ? (priority as SupportPriority)
      : '',
    intent: (SUPPORT_INTENTS as string[]).includes(intent) ? (intent as SupportIntent) : '',
    page: parsePositiveInt(searchParams.get('page'), DEFAULT_SUPPORT_PAGE),
    pageSize: parsePositiveInt(
      searchParams.get('page_size'),
      DEFAULT_SUPPORT_PAGE_SIZE,
      100,
    ),
    sort: parseSort(searchParams.get('sort')),
  };
}

export function buildOpsSupportParams(state: OpsSupportListUrlState): URLSearchParams {
  const params = new URLSearchParams();
  if (state.status) params.set('status', state.status);
  if (state.priority) params.set('priority', state.priority);
  if (state.intent) params.set('intent', state.intent);
  buildPaging(params, state.page, state.pageSize, state.sort);
  return params;
}

export interface NotificationListUrlState {
  status: NotificationStatus | '';
  page: number;
  pageSize: number;
  sort: 'created_at' | '-created_at';
}

export function parseNotificationListParams(
  searchParams: URLSearchParams,
): NotificationListUrlState {
  const status = searchParams.get('status') ?? '';
  return {
    status: (NOTIFICATION_STATUSES as string[]).includes(status)
      ? (status as NotificationStatus)
      : '',
    page: parsePositiveInt(searchParams.get('page'), DEFAULT_SUPPORT_PAGE),
    pageSize: parsePositiveInt(
      searchParams.get('page_size'),
      DEFAULT_SUPPORT_PAGE_SIZE,
      100,
    ),
    sort: parseSort(searchParams.get('sort')),
  };
}

export function buildNotificationListParams(state: NotificationListUrlState): URLSearchParams {
  const params = new URLSearchParams();
  if (state.status) params.set('status', state.status);
  buildPaging(params, state.page, state.pageSize, state.sort);
  return params;
}
