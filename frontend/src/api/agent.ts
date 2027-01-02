import { apiData } from './client';
import { newIdempotencyKey, newTraceId } from './ids';
import type { PageData, RunDetail } from './types';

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

export interface RunSummary {
  run_id: string;
  trace_id: string;
  store_id?: string;
  user_id?: string;
  conversation_id?: string | null;
  goal?: string;
  status: string;
  execution_mode?: string;
  routing_reason?: string | null;
  routing_confidence?: number | null;
  current_node?: string | null;
  progress?: number | null;
  error_code?: string | null;
  error_message?: string | null;
  terminal_reason?: string | null;
  parent_run_id?: string | null;
  agent_name?: string | null;
  created_at?: string | null;
  started_at?: string | null;
  finished_at?: string | null;
  updated_at?: string | null;
}

export interface ListRunsQuery {
  store_id?: string;
  conversation_id?: string;
  status?: string;
  page?: number;
  page_size?: number;
}

export interface RunCheckpoint {
  version: number;
  node: string;
  approval_id?: string | null;
  wait_id?: string | null;
  created_at?: string | null;
}

export interface RunModelCall {
  step_no?: number;
  agent_name?: string | null;
  provider?: string | null;
  model?: string | null;
  purpose?: string | null;
  prompt_version?: string | null;
  input_tokens?: number;
  output_tokens?: number;
  cost_microcents?: number;
  latency_ms?: number;
  status?: string;
  error_code?: string | null;
  created_at?: string | null;
}

export interface RunToolCall {
  step_no?: number;
  agent_name?: string | null;
  tool_name?: string;
  call_id?: string;
  args_hash?: string | null;
  args_json_redacted?: Record<string, unknown> | null;
  result_json_redacted?: Record<string, unknown> | null;
  status?: string;
  error_code?: string | null;
  approval_id?: string | null;
  duration_ms?: number | null;
  finished_at?: string | null;
  created_at?: string | null;
}

export interface RunApprovalRef {
  approval_id: string;
  tool_name?: string | null;
  status?: string | null;
  approval_mode?: string | null;
  action_type?: string | null;
}

export interface RunVerification {
  check_id: string;
  passed: boolean;
  severity?: string | null;
  message?: string | null;
  [key: string]: unknown;
}

export interface RunFailure {
  error_code: string;
  stage?: string;
  message?: string;
}

export interface RunTraceData {
  run_id: string;
  trace_id: string;
  model_calls: RunModelCall[];
  tool_calls: RunToolCall[];
  approvals: RunApprovalRef[];
  verifications: RunVerification[];
  totals?: {
    input_tokens?: number;
    output_tokens?: number;
    cost_microcents?: number;
    latency_ms?: number;
  };
  failures: RunFailure[];
}

export interface RunCancelResult {
  run_id: string;
  status: string;
  executed_actions?: Record<string, unknown>[];
  unrollbackable_actions?: Record<string, unknown>[];
  message?: string;
}

export const agentApi = {
  createRun(body: CreateRunRequest, idempotencyKey?: string): Promise<RunCreatedData> {
    const traceId = newTraceId();
    return apiData<RunCreatedData>('/api/agent/runs', {
      method: 'POST',
      body,
      traceId,
      idempotencyKey: idempotencyKey ?? newIdempotencyKey(),
    });
  },

  listRuns(query: ListRunsQuery = {}, signal?: AbortSignal): Promise<PageData<RunSummary>> {
    const params = new URLSearchParams();
    if (query.store_id) params.set('store_id', query.store_id);
    if (query.conversation_id) params.set('conversation_id', query.conversation_id);
    if (query.status) params.set('status', query.status);
    if (query.page) params.set('page', String(query.page));
    if (query.page_size) params.set('page_size', String(query.page_size));
    const suffix = params.toString();
    return apiData<PageData<RunSummary>>(suffix ? `/api/agent/runs?${suffix}` : '/api/agent/runs', {
      signal,
    });
  },

  getRun(runId: string, options?: { signal?: AbortSignal; traceId?: string }): Promise<RunDetail> {
    return apiData<RunDetail>(`/api/agent/runs/${encodeURIComponent(runId)}`, {
      traceId: options?.traceId,
      signal: options?.signal,
    });
  },

  cancelRun(runId: string): Promise<RunCancelResult> {
    return apiData<RunCancelResult>(`/api/agent/runs/${encodeURIComponent(runId)}/cancel`, {
      method: 'POST',
      body: {},
      idempotencyKey: newIdempotencyKey(),
    });
  },

  resumeRun(runId: string): Promise<{ run_id: string; status: string }> {
    return apiData<{ run_id: string; status: string }>(
      `/api/agent/runs/${encodeURIComponent(runId)}/resume`,
      {
        method: 'POST',
        body: {},
        idempotencyKey: newIdempotencyKey(),
      },
    );
  },

  getTrace(runId: string, signal?: AbortSignal): Promise<RunTraceData> {
    return apiData<RunTraceData>(`/api/agent/runs/${encodeURIComponent(runId)}/trace`, {
      signal,
    });
  },

  getCheckpoints(runId: string, signal?: AbortSignal): Promise<{ items: RunCheckpoint[] }> {
    return apiData<{ items: RunCheckpoint[] }>(
      `/api/agent/runs/${encodeURIComponent(runId)}/checkpoints`,
      { signal },
    );
  },

  eventsPath(runId: string): string {
    return `/api/agent/runs/${encodeURIComponent(runId)}/events`;
  },
};
