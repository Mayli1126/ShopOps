import { canWriteStoreBusiness } from '@/auth/access';
import type {
  AnomalyActionStatus,
  AnomalyPriority,
  AnomalyTicketStatus,
  AnomalyType,
} from '@/api/types';
import type { StoreRole } from '@/types';

export const ANOMALY_TYPE_LABELS: Record<AnomalyType, string> = {
  LATE_SHIPMENT: '延迟发货',
  LOGISTICS_STALLED: '物流停滞',
  REFUND_SURGE: '退款激增',
  AMOUNT_MISMATCH: '金额不一致',
  STATE_INCONSISTENCY: '状态不一致',
  PAYMENT_EXCEPTION: '支付异常',
};

export const ANOMALY_TICKET_STATUS_LABELS: Record<AnomalyTicketStatus, string> = {
  OPEN: '待处理',
  ANALYZING: '分析中',
  PENDING_APPROVAL: '待审批',
  PENDING_CONFIRMATION: '待确认',
  EXECUTING: '执行中',
  VERIFYING: '复检中',
  CLOSED: '已关闭',
  REJECTED: '已拒绝',
  FAILED: '处理失败',
  REPLAN: '待重新规划',
  MANUAL: '人工处理',
};

export const ANOMALY_TICKET_STATUS_COLORS: Record<AnomalyTicketStatus, string> = {
  OPEN: 'red',
  ANALYZING: 'blue',
  PENDING_APPROVAL: 'orange',
  PENDING_CONFIRMATION: 'orange',
  EXECUTING: 'cyan',
  VERIFYING: 'blue',
  CLOSED: 'green',
  REJECTED: 'default',
  FAILED: 'red',
  REPLAN: 'gold',
  MANUAL: 'gold',
};

export const ANOMALY_ACTION_STATUS_LABELS: Record<AnomalyActionStatus, string> = {
  REQUESTED: '已请求',
  WAITING: '等待确认',
  EXECUTED: '已执行',
  FAILED: '执行失败',
  REJECTED: '已拒绝',
  CANCELLED: '已取消',
};

export const ANOMALY_ACTION_STATUS_COLORS: Record<AnomalyActionStatus, string> = {
  REQUESTED: 'blue',
  WAITING: 'orange',
  EXECUTED: 'green',
  FAILED: 'red',
  REJECTED: 'default',
  CANCELLED: 'default',
};

export const ANOMALY_PRIORITY_LABELS: Record<AnomalyPriority, string> = {
  P1: 'P1 紧急',
  P2: 'P2 高',
  P3: 'P3 普通',
};

export const ANOMALY_PRIORITY_COLORS: Record<AnomalyPriority, string> = {
  P1: 'red',
  P2: 'orange',
  P3: 'default',
};

export const ANOMALY_ACTION_TYPE_LABELS: Record<string, string> = {
  EXPEDITE_WAREHOUSE: '催仓',
  CONTACT_CUSTOMER: '联系客户',
  MARK_ORDER_RISK: '标记订单风险',
  MANUAL_TAKEOVER: '转人工',
};

export const ANOMALY_TYPES = Object.keys(ANOMALY_TYPE_LABELS) as AnomalyType[];
export const ANOMALY_TICKET_STATUSES = Object.keys(
  ANOMALY_TICKET_STATUS_LABELS,
) as AnomalyTicketStatus[];
export const ANOMALY_PRIORITIES = Object.keys(ANOMALY_PRIORITY_LABELS) as AnomalyPriority[];
export const ANOMALY_SCOPE_OPTIONS = [
  { value: '', label: '全量范围' },
  { value: 'ORDER', label: '订单（ORDER）' },
  { value: 'PRODUCT', label: '商品（PRODUCT）' },
  { value: 'STORE', label: '店铺（STORE）' },
] as const;

export function anomalyTypeLabel(type: string): string {
  return ANOMALY_TYPE_LABELS[type as AnomalyType] ?? type;
}

export function anomalyTicketStatusLabel(status: string): string {
  return ANOMALY_TICKET_STATUS_LABELS[status as AnomalyTicketStatus] ?? status;
}

export function anomalyTicketStatusColor(status: string): string {
  return ANOMALY_TICKET_STATUS_COLORS[status as AnomalyTicketStatus] ?? 'default';
}

export function anomalyActionStatusLabel(status: string): string {
  return ANOMALY_ACTION_STATUS_LABELS[status as AnomalyActionStatus] ?? status;
}

export function anomalyActionStatusColor(status: string): string {
  return ANOMALY_ACTION_STATUS_COLORS[status as AnomalyActionStatus] ?? 'default';
}

export function anomalyPriorityLabel(priority: string): string {
  return ANOMALY_PRIORITY_LABELS[priority as AnomalyPriority] ?? priority;
}

export function anomalyPriorityColor(priority: string): string {
  return ANOMALY_PRIORITY_COLORS[priority as AnomalyPriority] ?? 'default';
}

export function anomalyActionTypeLabel(actionType: string): string {
  return ANOMALY_ACTION_TYPE_LABELS[actionType] ?? actionType;
}

/** D26/D16 anomaly permissions. */
export function canScanAnomalies(storeRole: StoreRole | null, platformRole?: string | null): boolean {
  return canWriteStoreBusiness(storeRole, platformRole, ['OPS']);
}

export function canAckAnomaly(storeRole: StoreRole | null, platformRole?: string | null): boolean {
  return canWriteStoreBusiness(storeRole, platformRole, ['OPS']);
}

export function canSaveAnomalyPlan(
  storeRole: StoreRole | null,
  platformRole?: string | null,
): boolean {
  return canWriteStoreBusiness(storeRole, platformRole, ['OPS']);
}

export function canTakeoverAnomaly(
  storeRole: StoreRole | null,
  platformRole?: string | null,
): boolean {
  return canWriteStoreBusiness(storeRole, platformRole, ['OPS', 'APPROVER']);
}

export function canCloseAnomaly(
  storeRole: StoreRole | null,
  platformRole?: string | null,
): boolean {
  return canWriteStoreBusiness(storeRole, platformRole, ['OPS', 'APPROVER']);
}

export function canExecuteAnomalyActions(
  storeRole: StoreRole | null,
  platformRole?: string | null,
): boolean {
  return canWriteStoreBusiness(storeRole, platformRole, ['OPS', 'CS']);
}

export function canProposeAnomalyAction(
  storeRole: StoreRole | null,
  platformRole?: string | null,
): boolean {
  return canWriteStoreBusiness(storeRole, platformRole, ['OPS']);
}

export function canAckAnomalyStatus(status: string): boolean {
  return status === 'OPEN';
}

export function canModifyAnomalyStatus(status: string): boolean {
  return status !== 'CLOSED';
}

export const ANOMALY_REASON_MAX_LENGTH = 512;
export const ANOMALY_PLAN_MAX_LENGTH = 8000;

export const DEFAULT_ANOMALY_PAGE = 1;
export const DEFAULT_ANOMALY_PAGE_SIZE = 20;
export const DEFAULT_ANOMALY_SORT: 'created_at' | '-created_at' = '-created_at';

export const ANOMALY_SORT_OPTIONS = [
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

export interface AnomaliesUrlState {
  status: AnomalyTicketStatus | '';
  anomalyType: AnomalyType | '';
  riskLevel: '' | 'LOW' | 'MEDIUM' | 'HIGH';
  priority: AnomalyPriority | '';
  from: string;
  to: string;
  page: number;
  pageSize: number;
  sort: 'created_at' | '-created_at';
}

export function parseAnomaliesParams(searchParams: URLSearchParams): AnomaliesUrlState {
  const status = searchParams.get('status') ?? '';
  const anomalyType = searchParams.get('anomaly_type') ?? '';
  const riskLevel = searchParams.get('risk_level') ?? '';
  const priority = searchParams.get('priority') ?? '';
  const sort = searchParams.get('sort');
  return {
    status: (ANOMALY_TICKET_STATUSES as string[]).includes(status)
      ? (status as AnomalyTicketStatus)
      : '',
    anomalyType: (ANOMALY_TYPES as string[]).includes(anomalyType)
      ? (anomalyType as AnomalyType)
      : '',
    riskLevel: ['LOW', 'MEDIUM', 'HIGH'].includes(riskLevel)
      ? (riskLevel as 'LOW' | 'MEDIUM' | 'HIGH')
      : '',
    priority: (ANOMALY_PRIORITIES as string[]).includes(priority)
      ? (priority as AnomalyPriority)
      : '',
    from: (searchParams.get('from') ?? '').trim(),
    to: (searchParams.get('to') ?? '').trim(),
    page: parsePositiveInt(searchParams.get('page'), DEFAULT_ANOMALY_PAGE),
    pageSize: parsePositiveInt(
      searchParams.get('page_size'),
      DEFAULT_ANOMALY_PAGE_SIZE,
      100,
    ),
    sort: sort === 'created_at' || sort === '-created_at' ? sort : DEFAULT_ANOMALY_SORT,
  };
}

export function buildAnomaliesParams(state: AnomaliesUrlState): URLSearchParams {
  const params = new URLSearchParams();
  if (state.status) params.set('status', state.status);
  if (state.anomalyType) params.set('anomaly_type', state.anomalyType);
  if (state.riskLevel) params.set('risk_level', state.riskLevel);
  if (state.priority) params.set('priority', state.priority);
  if (state.from) params.set('from', state.from);
  if (state.to) params.set('to', state.to);
  if (state.page > DEFAULT_ANOMALY_PAGE) params.set('page', String(state.page));
  if (state.pageSize !== DEFAULT_ANOMALY_PAGE_SIZE) {
    params.set('page_size', String(state.pageSize));
  }
  if (state.sort !== DEFAULT_ANOMALY_SORT) params.set('sort', state.sort);
  return params;
}
