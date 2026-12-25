import type { OrderStatus } from '@/api/types';

export type OpsRiskLevel = 'LOW' | 'MEDIUM' | 'HIGH';

export const OPS_RISK_LABELS: Record<OpsRiskLevel, string> = {
  LOW: '低风险',
  MEDIUM: '中风险',
  HIGH: '高风险',
};

export const OPS_RISK_COLORS: Record<OpsRiskLevel, string> = {
  LOW: 'green',
  MEDIUM: 'orange',
  HIGH: 'red',
};

export const OPS_RISK_LEVELS: OpsRiskLevel[] = ['LOW', 'MEDIUM', 'HIGH'];

export const OPS_ORDER_STATUSES: OrderStatus[] = [
  'PENDING_PAYMENT',
  'PAID',
  'SHIPPED',
  'DELIVERED',
  'COMPLETED',
  'CANCELLED',
];

export const OPS_ORDER_SORT_OPTIONS = [
  { value: '-created_at', label: '最新创建' },
  { value: 'created_at', label: '最早创建' },
] as const;

export const DEFAULT_OPS_ORDER_PAGE = 1;
export const DEFAULT_OPS_ORDER_PAGE_SIZE = 20;
export const DEFAULT_OPS_ORDER_SORT: '-created_at' | 'created_at' = '-created_at';

export interface OpsOrdersUrlState {
  status: OrderStatus | '';
  riskLevel: OpsRiskLevel | '';
  from: string;
  to: string;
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

export function parseOpsOrdersParams(searchParams: URLSearchParams): OpsOrdersUrlState {
  const status = searchParams.get('status') ?? '';
  const riskLevel = searchParams.get('risk_level') ?? '';
  const sort = searchParams.get('sort');
  return {
    status: (OPS_ORDER_STATUSES as string[]).includes(status) ? (status as OrderStatus) : '',
    riskLevel: (OPS_RISK_LEVELS as string[]).includes(riskLevel) ? (riskLevel as OpsRiskLevel) : '',
    from: (searchParams.get('from') ?? '').trim(),
    to: (searchParams.get('to') ?? '').trim(),
    page: parsePositiveInt(searchParams.get('page'), DEFAULT_OPS_ORDER_PAGE),
    pageSize: parsePositiveInt(searchParams.get('page_size'), DEFAULT_OPS_ORDER_PAGE_SIZE, 100),
    sort: sort === 'created_at' || sort === '-created_at' ? sort : DEFAULT_OPS_ORDER_SORT,
  };
}

export function buildOpsOrdersParams(state: OpsOrdersUrlState): URLSearchParams {
  const params = new URLSearchParams();
  if (state.status) params.set('status', state.status);
  if (state.riskLevel) params.set('risk_level', state.riskLevel);
  if (state.from) params.set('from', state.from);
  if (state.to) params.set('to', state.to);
  if (state.page > DEFAULT_OPS_ORDER_PAGE) params.set('page', String(state.page));
  if (state.pageSize !== DEFAULT_OPS_ORDER_PAGE_SIZE) {
    params.set('page_size', String(state.pageSize));
  }
  if (state.sort !== DEFAULT_OPS_ORDER_SORT) params.set('sort', state.sort);
  return params;
}

export function opsRiskLabel(risk?: string | null): string {
  if (!risk) return '未标注';
  return OPS_RISK_LABELS[risk as OpsRiskLevel] ?? risk;
}

export function opsRiskColor(risk?: string | null): string {
  return OPS_RISK_COLORS[risk as OpsRiskLevel] ?? 'default';
}
