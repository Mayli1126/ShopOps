import { apiData } from './client';
import { newTraceId } from './ids';
import type { RunDetail } from './types';

export interface CreateRunRequest {
  store_id?: string;
  goal: string;
  conversation_id?: string;
  execution_mode?: 'SINGLE' | 'MULTI';
}

export interface RunCreatedData {
  run_id: string;
  status: string;
  trace_id: string;
}

export const agentApi = {
  createRun(body: CreateRunRequest, idempotencyKey?: string): Promise<RunCreatedData> {
    const traceId = newTraceId();
    return apiData<RunCreatedData>('/api/agent/runs', {
      method: 'POST',
      body,
      traceId,
      idempotencyKey,
    });
  },

  getRun(runId: string, options?: { signal?: AbortSignal; traceId?: string }): Promise<RunDetail> {
    return apiData<RunDetail>(`/api/agent/runs/${encodeURIComponent(runId)}`, {
      traceId: options?.traceId,
      signal: options?.signal,
    });
  },

  eventsPath(runId: string): string {
    return `/api/agent/runs/${encodeURIComponent(runId)}/events`;
  },
};
