import type { RunEventType, RunSseEvent, RunStatus } from '@/api/types';
import type { SseEvent } from './SseClient';

export const RUN_EVENT_LABELS: Record<RunEventType, string> = {
  'run.created': '任务已创建',
  'run.status': '任务状态更新',
  'agent.step': 'Agent 步骤',
  'model.delta': '模型输出增量',
  'tool.call': '工具调用',
  'tool.result': '工具结果',
  'hitl.required': '等待人工处理',
  'run.completed': '任务生命周期完成',
  'run.failed': '任务失败',
  'heartbeat': '心跳',
};

export interface RunStreamState {
  status: RunStatus | 'UNKNOWN';
  progress: number;
  currentNode: string | null;
  lastSeq: number;
  lastEventId: string | null;
  toolCallCount: number;
  lastToolName: string | null;
  waitingApprovalId: string | null;
  errorCode: string | null;
  terminalReason: string | null;
  lastHeartbeatAt: string | null;
}

export const INITIAL_RUN_STREAM_STATE: RunStreamState = {
  status: 'UNKNOWN',
  progress: 0,
  currentNode: null,
  lastSeq: 0,
  lastEventId: null,
  toolCallCount: 0,
  lastToolName: null,
  waitingApprovalId: null,
  errorCode: null,
  terminalReason: null,
  lastHeartbeatAt: null,
};

const RUN_STATUSES: RunStatus[] = [
  'PENDING',
  'RUNNING',
  'WAITING_APPROVAL',
  'WAITING_CONFIRMATION',
  'WAITING_EVENT',
  'VERIFYING',
  'RESUMING',
  'SUCCEEDED',
  'FAILED',
  'MANUAL',
  'CANCELLED',
];

function asRecord(value: unknown): Record<string, unknown> | null {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
    ? (value as Record<string, unknown>)
    : null;
}

function asString(value: unknown): string | null {
  return typeof value === 'string' && value.length > 0 ? value : null;
}

function asNumber(value: unknown): number | null {
  return typeof value === 'number' && Number.isFinite(value) ? value : null;
}

export function parseRunSseEvent(sseEvent: SseEvent): RunSseEvent | null {
  const data = asRecord(sseEvent.data);
  if (!data) return null;
  const seq = asNumber(data.seq);
  const eventId = asString(data.event_id);
  const eventType = asString(data.event_type);
  const runId = asString(data.run_id);
  const occurredAt = asString(data.occurred_at);
  const payload = asRecord(data.payload);
  if (
    seq === null ||
    eventId === null ||
    eventType === null ||
    !(eventType in RUN_EVENT_LABELS) ||
    runId === null ||
    occurredAt === null ||
    payload === null
  ) {
    return null;
  }
  return {
    seq,
    event_id: eventId,
    event_type: eventType as RunEventType,
    run_id: runId,
    occurred_at: occurredAt,
    payload,
  };
}

export function applyRunEvent(state: RunStreamState, event: RunSseEvent): RunStreamState {
  const payload = event.payload;
  const next: RunStreamState = {
    ...state,
    lastSeq: Math.max(state.lastSeq, event.seq),
    lastEventId: event.event_id,
  };

  switch (event.event_type) {
    case 'run.created': {
      const status = asString(payload.status);
      if (status && RUN_STATUSES.includes(status as RunStatus)) next.status = status as RunStatus;
      break;
    }
    case 'run.status': {
      const status = asString(payload.status);
      if (status && RUN_STATUSES.includes(status as RunStatus)) next.status = status as RunStatus;
      const progress = asNumber(payload.progress);
      if (progress !== null) next.progress = Math.max(0, Math.min(100, progress));
      const node = asString(payload.current_node) ?? asString(payload.node);
      if (node !== null) next.currentNode = node;
      break;
    }
    case 'agent.step': {
      next.currentNode = asString(payload.node) ?? asString(payload.step) ?? next.currentNode;
      break;
    }
    case 'tool.call': {
      next.toolCallCount += 1;
      next.lastToolName = asString(payload.tool_name) ?? next.lastToolName;
      break;
    }
    case 'tool.result': {
      next.lastToolName = asString(payload.tool_name) ?? next.lastToolName;
      break;
    }
    case 'hitl.required': {
      next.waitingApprovalId = asString(payload.approval_id);
      const mode = asString(payload.approval_mode) ?? asString(payload.mode);
      next.status = mode === 'CONFIRMATION' ? 'WAITING_CONFIRMATION' : 'WAITING_APPROVAL';
      break;
    }
    case 'run.completed': {
      next.status = 'SUCCEEDED';
      next.progress = 100;
      break;
    }
    case 'run.failed': {
      next.status = 'FAILED';
      next.errorCode = asString(payload.error_code);
      next.terminalReason = asString(payload.terminal_reason);
      break;
    }
    case 'heartbeat': {
      next.lastHeartbeatAt = event.occurred_at;
      break;
    }
    case 'model.delta': {
      break;
    }
    default:
      break;
  }
  return next;
}

export function isTerminalRunStatus(status: RunStreamState['status']): boolean {
  return status === 'SUCCEEDED' || status === 'FAILED' || status === 'MANUAL' || status === 'CANCELLED';
}
