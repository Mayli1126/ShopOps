import type { RefundStatus, RefundType } from '@/api/types';
import { REFUND_STATUSES, REFUND_TYPES } from '@/pages/consumer/refundUtils';

export const DEFAULT_OPS_REFUND_PAGE = 1;
export const DEFAULT_OPS_REFUND_PAGE_SIZE = 20;
export const DEFAULT_OPS_REFUND_SORT: '-created_at' | 'created_at' = '-created_at';

export const OPS_REFUND_SORT_OPTIONS = [
  { value: '-created_at', label: '最新创建' },
  { value: 'created_at', label: '最早创建' },
] as const;

export interface OpsRefundsUrlState {
  status: RefundStatus | '';
  refundType: RefundType | '';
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

export function parseOpsRefundsParams(searchParams: URLSearchParams): OpsRefundsUrlState {
  const status = searchParams.get('status') ?? '';
  const refundType = searchParams.get('refund_type') ?? '';
  const sort = searchParams.get('sort');
  return {
    status: (REFUND_STATUSES as string[]).includes(status) ? (status as RefundStatus) : '',
    refundType: (REFUND_TYPES as string[]).includes(refundType) ? (refundType as RefundType) : '',
    from: (searchParams.get('from') ?? '').trim(),
    to: (searchParams.get('to') ?? '').trim(),
    page: parsePositiveInt(searchParams.get('page'), DEFAULT_OPS_REFUND_PAGE),
    pageSize: parsePositiveInt(
      searchParams.get('page_size'),
      DEFAULT_OPS_REFUND_PAGE_SIZE,
      100,
    ),
    sort: sort === 'created_at' || sort === '-created_at' ? sort : DEFAULT_OPS_REFUND_SORT,
  };
}

export function buildOpsRefundsParams(state: OpsRefundsUrlState): URLSearchParams {
  const params = new URLSearchParams();
  if (state.status) params.set('status', state.status);
  if (state.refundType) params.set('refund_type', state.refundType);
  if (state.from) params.set('from', state.from);
  if (state.to) params.set('to', state.to);
  if (state.page > DEFAULT_OPS_REFUND_PAGE) params.set('page', String(state.page));
  if (state.pageSize !== DEFAULT_OPS_REFUND_PAGE_SIZE) {
    params.set('page_size', String(state.pageSize));
  }
  if (state.sort !== DEFAULT_OPS_REFUND_SORT) params.set('sort', state.sort);
  return params;
}
