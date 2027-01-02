import { apiData } from './client';
import { newIdempotencyKey } from './ids';
import type { PageData } from './types';

export type MemoryType = 'STORE_PREFERENCE' | 'BAD_CASE_NOTE' | 'SESSION_NOTE';
export type MemoryStatus = 'PROPOSED' | 'ACTIVE' | 'ARCHIVED';

export interface AgentMemoryItem {
  memory_id: string;
  store_id: string;
  memory_type: MemoryType;
  content: string;
  source_type: string;
  source_id: string;
  confidence: number;
  status: MemoryStatus;
  expires_at?: string | null;
  created_by?: string | null;
  updated_by?: string | null;
  version: number;
  deleted_at?: string | null;
  created_at?: string | null;
  updated_at?: string | null;
}

export interface CreateMemoryInput {
  store_id: string;
  memory_type: MemoryType;
  content: string;
  source_type: string;
  source_id: string;
  confidence: number;
}

export interface UpdateMemoryInput {
  content?: string;
  status?: MemoryStatus;
  confidence?: number;
  version: number;
}

export const memoriesApi = {
  list(
    query: { store_id: string; memory_type?: MemoryType; status?: MemoryStatus; page?: number; page_size?: number },
    signal?: AbortSignal,
  ): Promise<PageData<AgentMemoryItem>> {
    const params = new URLSearchParams({ store_id: query.store_id });
    if (query.memory_type) params.set('memory_type', query.memory_type);
    if (query.status) params.set('status', query.status);
    if (query.page) params.set('page', String(query.page));
    if (query.page_size) params.set('page_size', String(query.page_size));
    return apiData<PageData<AgentMemoryItem>>(`/api/agent/memories?${params.toString()}`, { signal });
  },

  create(body: CreateMemoryInput): Promise<AgentMemoryItem> {
    return apiData<AgentMemoryItem>('/api/agent/memories', {
      method: 'POST',
      body,
      idempotencyKey: newIdempotencyKey(),
    });
  },

  update(memoryId: string, body: UpdateMemoryInput): Promise<AgentMemoryItem> {
    return apiData<AgentMemoryItem>(`/api/agent/memories/${encodeURIComponent(memoryId)}`, {
      method: 'PATCH',
      body,
      idempotencyKey: newIdempotencyKey(),
    });
  },

  remove(memoryId: string): Promise<AgentMemoryItem> {
    return apiData<AgentMemoryItem>(`/api/agent/memories/${encodeURIComponent(memoryId)}`, {
      method: 'DELETE',
      idempotencyKey: newIdempotencyKey(),
    });
  },
};
