import { apiData } from './client';
import type { Notification, NotificationStatus, PageData } from './types';

export interface NotificationRequestOptions {
  signal?: AbortSignal;
}

export interface NotificationListQuery {
  status?: NotificationStatus;
  page?: number;
  page_size?: number;
  sort?: 'created_at' | '-created_at';
}

function positiveInt(value: number | undefined): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 1;
}

function buildQuery(path: string, query: NotificationListQuery): string {
  const params = new URLSearchParams();
  if (query.status) params.set('status', query.status);
  if (positiveInt(query.page)) params.set('page', String(query.page));
  if (positiveInt(query.page_size)) params.set('page_size', String(query.page_size));
  if (query.sort === 'created_at' || query.sort === '-created_at') params.set('sort', query.sort);
  const suffix = params.toString();
  return suffix ? `${path}?${suffix}` : path;
}

export function buildNotificationsQuery(query: NotificationListQuery = {}): string {
  return buildQuery('/api/mall/notifications', query);
}

export function buildOpsNotificationsQuery(query: NotificationListQuery = {}): string {
  return buildQuery('/api/ops/notifications', query);
}

const NO_STORE_SCOPE = { storeScoped: false } as const;
const STORE_SCOPED = { storeScoped: true } as const;

export const notificationsApi = {
  list(
    query: NotificationListQuery = {},
    options: NotificationRequestOptions = {},
  ): Promise<PageData<Notification>> {
    return apiData<PageData<Notification>>(buildNotificationsQuery(query), {
      ...NO_STORE_SCOPE,
      signal: options.signal,
    });
  },

  markRead(
    id: string,
    idempotencyKey: string | undefined,
    options: NotificationRequestOptions = {},
  ): Promise<Notification> {
    return apiData<Notification>(`/api/mall/notifications/${encodeURIComponent(id)}/read`, {
      ...NO_STORE_SCOPE,
      method: 'POST',
      idempotencyKey,
      signal: options.signal,
    });
  },
};

export const opsNotificationsApi = {
  list(
    query: NotificationListQuery = {},
    options: NotificationRequestOptions = {},
  ): Promise<PageData<Notification>> {
    return apiData<PageData<Notification>>(buildOpsNotificationsQuery(query), {
      ...STORE_SCOPED,
      signal: options.signal,
    });
  },

  markRead(
    id: string,
    idempotencyKey: string | undefined,
    options: NotificationRequestOptions = {},
  ): Promise<Notification> {
    return apiData<Notification>(`/api/ops/notifications/${encodeURIComponent(id)}/read`, {
      ...STORE_SCOPED,
      method: 'POST',
      idempotencyKey,
      signal: options.signal,
    });
  },
};
