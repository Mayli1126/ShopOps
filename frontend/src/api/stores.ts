import { apiData } from './client';
import type { PageData, Store, StoreMember } from './types';

export const storeApi = {
  list(): Promise<PageData<Store>> {
    return apiData<PageData<Store>>('/api/stores', { storeScoped: false });
  },

  get(storeId: string): Promise<Store> {
    return apiData<Store>(`/api/stores/${storeId}`, { storeScoped: false });
  },

  listMembers(storeId: string): Promise<PageData<StoreMember>> {
    return apiData<PageData<StoreMember>>(`/api/ops/stores/${storeId}/members`);
  },
};
