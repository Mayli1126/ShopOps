import { apiData } from './client';
import type {
  MemberStatus,
  OperationAccepted,
  PageData,
  Store,
  StoreMember,
  StoreMemberRole,
} from './types';

export interface PageQuery {
  page?: number;
  page_size?: number;
}

export interface StoreCreateRequest {
  name: string;
  timezone?: string;
}

export interface StoreUpdateRequest {
  name?: string;
  timezone?: string;
}

export interface MemberCreateRequest {
  user_id: string;
  role: StoreMemberRole;
}

export interface MemberUpdateRequest {
  role?: StoreMemberRole;
  status?: MemberStatus;
}

function withQuery(path: string, query?: PageQuery): string {
  if (!query) return path;
  const params = new URLSearchParams();
  if (query.page !== undefined) params.set('page', String(query.page));
  if (query.page_size !== undefined) params.set('page_size', String(query.page_size));
  const suffix = params.toString();
  return suffix ? `${path}?${suffix}` : path;
}

export const storeApi = {
  list(query?: PageQuery): Promise<PageData<Store>> {
    return apiData<PageData<Store>>(withQuery('/api/stores', query), { storeScoped: false });
  },

  get(storeId: string): Promise<Store> {
    return apiData<Store>(`/api/stores/${encodeURIComponent(storeId)}`, { storeScoped: false });
  },

  create(body: StoreCreateRequest, idempotencyKey?: string): Promise<Store> {
    return apiData<Store>('/api/stores', {
      method: 'POST',
      storeScoped: false,
      body,
      idempotencyKey,
    });
  },

  update(storeId: string, body: StoreUpdateRequest, idempotencyKey?: string): Promise<Store> {
    return apiData<Store>(`/api/stores/${encodeURIComponent(storeId)}`, {
      method: 'PATCH',
      storeScoped: false,
      body,
      idempotencyKey,
    });
  },

  listMembers(storeId: string, query?: PageQuery): Promise<PageData<StoreMember>> {
    return apiData<PageData<StoreMember>>(
      withQuery(`/api/stores/${encodeURIComponent(storeId)}/members`, query),
      { storeScoped: false },
    );
  },

  addMember(storeId: string, body: MemberCreateRequest, idempotencyKey?: string): Promise<StoreMember> {
    return apiData<StoreMember>(
      `/api/stores/${encodeURIComponent(storeId)}/members`,
      {
        method: 'POST',
        storeScoped: false,
        body,
        idempotencyKey,
      },
    );
  },

  updateMember(
    storeId: string,
    userId: string,
    body: MemberUpdateRequest,
    idempotencyKey?: string,
  ): Promise<StoreMember> {
    return apiData<StoreMember>(
      `/api/stores/${encodeURIComponent(storeId)}/members/${encodeURIComponent(userId)}`,
      {
        method: 'PATCH',
        storeScoped: false,
        body,
        idempotencyKey,
      },
    );
  },

  removeMember(storeId: string, userId: string, idempotencyKey?: string): Promise<OperationAccepted> {
    return apiData<OperationAccepted>(
      `/api/stores/${encodeURIComponent(storeId)}/members/${encodeURIComponent(userId)}`,
      {
        method: 'DELETE',
        storeScoped: false,
        idempotencyKey,
      },
    );
  },
};
