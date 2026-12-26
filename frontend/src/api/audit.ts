import { apiData } from './client';
import type { AuditLog, PageData } from './types';

export interface AuditRequestOptions {
  signal?: AbortSignal;
}

export interface AuditLogListQuery {
  biz_type?: string;
  biz_id?: string;
  action?: string;
  actor_type?: string;
  actor_id?: string;
  trace_id?: string;
  from?: string;
  to?: string;
  page?: number;
  page_size?: number;
  sort?: 'created_at' | '-created_at';
}

function positiveInt(value: number | undefined): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 1;
}

export function buildAuditLogsQuery(query: AuditLogListQuery = {}): string {
  const params = new URLSearchParams();
  if (query.biz_type?.trim()) params.set('biz_type', query.biz_type.trim());
  if (query.biz_id?.trim()) params.set('biz_id', query.biz_id.trim());
  if (query.action?.trim()) params.set('action', query.action.trim());
  if (query.actor_type?.trim()) params.set('actor_type', query.actor_type.trim());
  if (query.actor_id?.trim()) params.set('actor_id', query.actor_id.trim());
  if (query.trace_id?.trim()) params.set('trace_id', query.trace_id.trim());
  if (query.from?.trim()) params.set('from', query.from.trim());
  if (query.to?.trim()) params.set('to', query.to.trim());
  if (positiveInt(query.page)) params.set('page', String(query.page));
  if (positiveInt(query.page_size)) params.set('page_size', String(query.page_size));
  if (query.sort === 'created_at' || query.sort === '-created_at') params.set('sort', query.sort);
  const suffix = params.toString();
  return suffix ? `/api/ops/audit-logs?${suffix}` : '/api/ops/audit-logs';
}

export const auditApi = {
  list(
    query: AuditLogListQuery = {},
    options: AuditRequestOptions = {},
  ): Promise<PageData<AuditLog>> {
    return apiData<PageData<AuditLog>>(buildAuditLogsQuery(query), {
      storeScoped: true,
      signal: options.signal,
    });
  },
};
