import dayjs from 'dayjs';
import type {
  ApprovalBizType,
  ApprovalEventType,
  ApprovalMode,
  ApprovalRiskLevel,
  ApprovalStatus,
} from '@/api/types';

export const APPROVAL_MODE_LABELS: Record<ApprovalMode, string> = {
  APPROVAL: '审批（APPROVAL）',
  CONFIRMATION: '确认（CONFIRMATION）',
};

export const APPROVAL_STATUS_LABELS: Record<ApprovalStatus, string> = {
  PENDING: '待处理',
  APPROVED: '已通过',
  REJECTED: '已拒绝',
  REVISION_REQUESTED: '要求修改',
  CANCELLED: '已取消',
  EXPIRED: '已过期',
  EXECUTED: '已执行',
  EXECUTION_FAILED: '执行失败',
};

export const APPROVAL_STATUS_COLORS: Record<ApprovalStatus, string> = {
  PENDING: 'orange',
  APPROVED: 'blue',
  REJECTED: 'red',
  REVISION_REQUESTED: 'gold',
  CANCELLED: 'default',
  EXPIRED: 'default',
  EXECUTED: 'green',
  EXECUTION_FAILED: 'red',
};

export const APPROVAL_RISK_LABELS: Record<ApprovalRiskLevel, string> = {
  LOW: '低风险',
  MEDIUM: '中风险',
  HIGH: '高风险',
};

export const APPROVAL_RISK_COLORS: Record<ApprovalRiskLevel, string> = {
  LOW: 'green',
  MEDIUM: 'orange',
  HIGH: 'red',
};

export const APPROVAL_BIZ_TYPE_LABELS: Record<ApprovalBizType, string> = {
  ad_campaign: '广告活动',
  ad_import_batch: '广告导入批次',
  coupon: '优惠券',
  flash_sale_activity: '秒杀活动',
  inventory: '库存',
  order: '订单',
  product: '商品',
  sku: 'SKU',
  support_ticket: '客服工单',
};

export const APPROVAL_BIZ_TYPES = Object.keys(APPROVAL_BIZ_TYPE_LABELS) as ApprovalBizType[];

export const APPROVAL_EVENT_TYPE_LABELS: Record<ApprovalEventType, string> = {
  CREATED: '创建审批',
  APPROVED: '批准',
  CONFIRMED: '确认',
  REJECTED: '拒绝',
  REVISION_REQUESTED: '要求修改',
  CANCELLED: '取消',
  EXPIRED: '过期',
  EXECUTED: '执行成功',
  EXECUTION_RETRY_SCHEDULED: '执行重试已调度',
  EXECUTION_FAILED: '执行失败',
};

export const APPROVAL_STATUSES = Object.keys(APPROVAL_STATUS_LABELS) as ApprovalStatus[];
export const APPROVAL_MODES = Object.keys(APPROVAL_MODE_LABELS) as ApprovalMode[];
export const APPROVAL_SORT_OPTIONS = [
  { value: '-created_at', label: '最新创建' },
  { value: 'created_at', label: '最早创建' },
] as const;

export const DEFAULT_APPROVAL_PAGE = 1;
export const DEFAULT_APPROVAL_PAGE_SIZE = 20;
export const DEFAULT_APPROVAL_SORT: '-created_at' | 'created_at' = '-created_at';

export interface ApprovalListUrlState {
  status: ApprovalStatus | '';
  mode: ApprovalMode | '';
  bizType: ApprovalBizType | '';
  page: number;
  pageSize: number;
  sort: '-created_at' | 'created_at';
}

function parsePositiveInt(value: string | null, fallback: number, max?: number): number {
  if (!value || !/^\d+$/.test(value)) return fallback;
  const parsed = Number(value);
  if (!Number.isSafeInteger(parsed) || parsed < 1) return fallback;
  if (max !== undefined && parsed > max) return max;
  return parsed;
}

export function parseApprovalListParams(searchParams: URLSearchParams): ApprovalListUrlState {
  const status = searchParams.get('status') ?? '';
  const mode = searchParams.get('mode') ?? '';
  const bizType = searchParams.get('biz_type') ?? '';
  const sort = searchParams.get('sort');
  return {
    status: (APPROVAL_STATUSES as string[]).includes(status) ? (status as ApprovalStatus) : '',
    mode: (APPROVAL_MODES as string[]).includes(mode) ? (mode as ApprovalMode) : '',
    bizType: (APPROVAL_BIZ_TYPES as string[]).includes(bizType) ? (bizType as ApprovalBizType) : '',
    page: parsePositiveInt(searchParams.get('page'), DEFAULT_APPROVAL_PAGE),
    pageSize: parsePositiveInt(searchParams.get('page_size'), DEFAULT_APPROVAL_PAGE_SIZE, 100),
    sort: sort === 'created_at' || sort === '-created_at' ? sort : DEFAULT_APPROVAL_SORT,
  };
}

export function buildApprovalListParams(state: ApprovalListUrlState): URLSearchParams {
  const params = new URLSearchParams();
  if (state.status) params.set('status', state.status);
  if (state.mode) params.set('mode', state.mode);
  if (state.bizType) params.set('biz_type', state.bizType);
  if (state.page > DEFAULT_APPROVAL_PAGE) params.set('page', String(state.page));
  if (state.pageSize !== DEFAULT_APPROVAL_PAGE_SIZE) params.set('page_size', String(state.pageSize));
  if (state.sort !== DEFAULT_APPROVAL_SORT) params.set('sort', state.sort);
  return params;
}

export const TERMINAL_APPROVAL_STATUSES: ApprovalStatus[] = [
  'EXECUTED',
  'EXECUTION_FAILED',
  'REJECTED',
  'REVISION_REQUESTED',
  'CANCELLED',
  'EXPIRED',
];

export function isApprovalTerminal(status: string): boolean {
  return (TERMINAL_APPROVAL_STATUSES as string[]).includes(status);
}

export function approvalStatusLabel(status: string): string {
  return APPROVAL_STATUS_LABELS[status as ApprovalStatus] ?? status;
}

export function approvalStatusColor(status: string): string {
  return APPROVAL_STATUS_COLORS[status as ApprovalStatus] ?? 'default';
}

export function approvalModeLabel(mode: string): string {
  return APPROVAL_MODE_LABELS[mode as ApprovalMode] ?? mode;
}

export function approvalRiskLabel(risk?: string | null): string {
  if (!risk) return '未标注';
  return APPROVAL_RISK_LABELS[risk as ApprovalRiskLevel] ?? risk;
}

export function approvalRiskColor(risk?: string | null): string {
  return APPROVAL_RISK_COLORS[risk as ApprovalRiskLevel] ?? 'default';
}

export function approvalBizTypeLabel(bizType?: string | null): string {
  if (!bizType) return '—';
  return APPROVAL_BIZ_TYPE_LABELS[bizType as ApprovalBizType] ?? bizType;
}

export function approvalEventLabel(eventType: string): string {
  return APPROVAL_EVENT_TYPE_LABELS[eventType as ApprovalEventType] ?? eventType;
}

export function formatApprovalTime(value?: string | null): string {
  if (!value) return '—';
  const parsed = dayjs(value);
  return parsed.isValid() ? parsed.format('YYYY-MM-DD HH:mm:ss') : value;
}

export function displayUserName(
  name?: string | null,
  id?: string | null,
  currentUserId?: string | null,
): string {
  if (name?.trim()) return name.trim();
  if (id && currentUserId && id === currentUserId) return '当前用户';
  if (id) return id;
  return '系统';
}

const SENSITIVE_KEY_PATTERN =
  /(password|passwd|secret|token|authorization|cookie|api[_-]?key|access[_-]?key|private[_-]?key|prompt)/i;
const PII_KEY_PATTERN = /(phone|mobile|tel|email|id_card|recipient|address)/i;
const PHONE_IN_TEXT = /(?<!\d)(1[3-9]\d)\d{4}(\d{4})(?!\d)/g;
const EMAIL_IN_TEXT = /([A-Za-z0-9._%+-])[A-Za-z0-9._%+-]*(@[A-Za-z0-9.-]+\.[A-Za-z]{2,})/g;

function maskPiiText(value: string, key: string): string {
  if (/phone|mobile|tel/i.test(key)) {
    if (/^1[3-9]\d{9}$/.test(value)) return `${value.slice(0, 3)}****${value.slice(-4)}`;
    return value.length <= 2 ? '***' : `${value.slice(0, 1)}***${value.slice(-1)}`;
  }
  if (/email/i.test(key)) {
    const [local, domain] = value.split('@');
    if (!domain) return '***';
    return `${local.slice(0, 1)}***@${domain}`;
  }
  if (/id_card/i.test(key)) {
    return value.length <= 4 ? '***' : `${value.slice(0, 2)}********${value.slice(-2)}`;
  }
  if (/recipient|address/i.test(key)) {
    return value.length <= 1 ? '***' : `${value.slice(0, 1)}***`;
  }
  return value.length <= 2 ? '***' : `${value.slice(0, 1)}***${value.slice(-1)}`;
}

function maskPiiInFreeText(value: string): string {
  return value
    .replace(PHONE_IN_TEXT, '$1****$2')
    .replace(EMAIL_IN_TEXT, '$1***$2');
}

/**
 * Recursive frontend defense-in-depth sanitizer. Backend already redacts these
 * fields, but the UI must never render raw secrets, tokens or full PII.
 */
export function sanitizeApprovalValue(value: unknown, key = ''): unknown {
  if (key && SENSITIVE_KEY_PATTERN.test(key)) return '[已脱敏]';
  if (value === null || value === undefined) return value;
  if (typeof value === 'string') {
    if (key && PII_KEY_PATTERN.test(key)) return maskPiiText(value, key);
    return maskPiiInFreeText(value);
  }
  if (typeof value === 'number' || typeof value === 'boolean') {
    if (key && PII_KEY_PATTERN.test(key)) return '***';
    return value;
  }
  if (Array.isArray(value)) {
    return value.map((entry) => sanitizeApprovalValue(entry, key));
  }
  if (typeof value === 'object') {
    const result: Record<string, unknown> = {};
    for (const [entryKey, entryValue] of Object.entries(value as Record<string, unknown>)) {
      result[entryKey] = sanitizeApprovalValue(entryValue, entryKey);
    }
    return result;
  }
  return value;
}

export function sanitizeApprovalText(value: unknown): string {
  if (value === null || value === undefined) return '';
  const text = typeof value === 'string' ? value : String(value);
  const sanitized = sanitizeApprovalValue(text);
  return typeof sanitized === 'string' ? sanitized : text;
}

export function formatSanitizedJson(value: unknown): string {
  if (value === null || value === undefined) return '';
  try {
    return JSON.stringify(sanitizeApprovalValue(value), null, 2);
  } catch {
    return '无法展示（数据格式异常）';
  }
}
