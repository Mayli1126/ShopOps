export const DEFAULT_AUDIT_PAGE = 1;
export const DEFAULT_AUDIT_PAGE_SIZE = 20;
export const DEFAULT_AUDIT_SORT: 'created_at' | '-created_at' = '-created_at';

export const AUDIT_SORT_OPTIONS = [
  { value: '-created_at', label: '最新创建' },
  { value: 'created_at', label: '最早创建' },
] as const;

export interface AuditLogsUrlState {
  bizType: string;
  bizId: string;
  action: string;
  actorType: string;
  actorId: string;
  traceId: string;
  from: string;
  to: string;
  page: number;
  pageSize: number;
  sort: 'created_at' | '-created_at';
}

function parsePositiveInt(value: string | null, fallback: number, max?: number): number {
  if (!value || !/^\d+$/.test(value)) return fallback;
  const parsed = Number(value);
  if (!Number.isSafeInteger(parsed) || parsed < 1) return fallback;
  if (max !== undefined && parsed > max) return max;
  return parsed;
}

export function parseAuditLogsParams(searchParams: URLSearchParams): AuditLogsUrlState {
  const sort = searchParams.get('sort');
  return {
    bizType: (searchParams.get('biz_type') ?? '').trim(),
    bizId: (searchParams.get('biz_id') ?? '').trim(),
    action: (searchParams.get('action') ?? '').trim(),
    actorType: (searchParams.get('actor_type') ?? '').trim(),
    actorId: (searchParams.get('actor_id') ?? '').trim(),
    traceId: (searchParams.get('trace_id') ?? '').trim(),
    from: (searchParams.get('from') ?? '').trim(),
    to: (searchParams.get('to') ?? '').trim(),
    page: parsePositiveInt(searchParams.get('page'), DEFAULT_AUDIT_PAGE),
    pageSize: parsePositiveInt(
      searchParams.get('page_size'),
      DEFAULT_AUDIT_PAGE_SIZE,
      100,
    ),
    sort: sort === 'created_at' || sort === '-created_at' ? sort : DEFAULT_AUDIT_SORT,
  };
}

export function buildAuditLogsParams(state: AuditLogsUrlState): URLSearchParams {
  const params = new URLSearchParams();
  if (state.bizType) params.set('biz_type', state.bizType);
  if (state.bizId) params.set('biz_id', state.bizId);
  if (state.action) params.set('action', state.action);
  if (state.actorType) params.set('actor_type', state.actorType);
  if (state.actorId) params.set('actor_id', state.actorId);
  if (state.traceId) params.set('trace_id', state.traceId);
  if (state.from) params.set('from', state.from);
  if (state.to) params.set('to', state.to);
  if (state.page > DEFAULT_AUDIT_PAGE) params.set('page', String(state.page));
  if (state.pageSize !== DEFAULT_AUDIT_PAGE_SIZE) {
    params.set('page_size', String(state.pageSize));
  }
  if (state.sort !== DEFAULT_AUDIT_SORT) params.set('sort', state.sort);
  return params;
}
