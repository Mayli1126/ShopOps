import { describe, expect, it } from 'vitest';
import type { RunSseEvent } from '@/api/types';
import {
  applyRunEvent,
  INITIAL_RUN_STREAM_STATE,
  parseRunSseEvent,
  RUN_EVENT_LABELS,
} from './runEvents';

function event(overrides: Partial<RunSseEvent> = {}): RunSseEvent {
  return {
    seq: 1,
    event_id: 'evt-1',
    event_type: 'run.created',
    run_id: 'run-1',
    occurred_at: '2026-12-25T00:00:00.000Z',
    payload: {},
    ...overrides,
  };
}

describe('run event mapping', () => {
  it('validates SSE payloads and labels every RunEventType', () => {
    const parsed = parseRunSseEvent({
      event: 'run.created',
      rawData: '',
      data: {
        seq: 1,
        event_id: 'evt-1',
        event_type: 'run.created',
        run_id: 'run-1',
        occurred_at: '2026-12-25T00:00:00.000Z',
        payload: {},
      },
    });
    expect(parsed?.event_type).toBe('run.created');
    expect(RUN_EVENT_LABELS['run.created']).toBe('任务已创建');
    expect(Object.keys(RUN_EVENT_LABELS)).toHaveLength(10);

    expect(parseRunSseEvent({ event: 'x', rawData: '', data: { seq: 'bad' } })).toBeNull();
    expect(
      parseRunSseEvent({
        event: 'x',
        rawData: '',
        data: {
          seq: 1,
          event_id: 'e',
          event_type: 'unknown.event',
          run_id: 'r',
          occurred_at: 'now',
          payload: {},
        },
      }),
    ).toBeNull();
  });

  it('applies status, tool, hitl, failed and heartbeat events without hiding terminal state', () => {
    let state = applyRunEvent(INITIAL_RUN_STREAM_STATE, event({ event_type: 'run.status', payload: { status: 'RUNNING', progress: 35, current_node: 'plan' } }));
    expect(state.status).toBe('RUNNING');
    expect(state.progress).toBe(35);
    expect(state.currentNode).toBe('plan');

    state = applyRunEvent(state, event({ seq: 2, event_id: 'evt-2', event_type: 'tool.call', payload: { tool_name: 'list_low_stock_products' } }));
    expect(state.toolCallCount).toBe(1);
    expect(state.lastToolName).toBe('list_low_stock_products');

    state = applyRunEvent(state, event({ seq: 3, event_id: 'evt-3', event_type: 'hitl.required', payload: { approval_id: 'approval-1', approval_mode: 'APPROVAL' } }));
    expect(state.status).toBe('WAITING_APPROVAL');
    expect(state.waitingApprovalId).toBe('approval-1');

    state = applyRunEvent(state, event({ seq: 4, event_id: 'evt-4', event_type: 'heartbeat', payload: {} }));
    expect(state.lastHeartbeatAt).toBe('2026-12-25T00:00:00.000Z');
    expect(state.lastSeq).toBe(4);

    state = applyRunEvent(state, event({ seq: 5, event_id: 'evt-5', event_type: 'run.failed', payload: { error_code: 'MODEL_TIMEOUT', terminal_reason: 'TIMEOUT' } }));
    expect(state.status).toBe('FAILED');
    expect(state.errorCode).toBe('MODEL_TIMEOUT');
    expect(state.terminalReason).toBe('TIMEOUT');
  });
});
