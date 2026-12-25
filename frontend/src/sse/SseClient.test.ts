import { afterEach, describe, expect, it, vi } from 'vitest';
import { SseClient, type SseEvent } from './SseClient';

const encoder = new TextEncoder();

function responseFromChunks(chunks: string[]): Response {
  const stream = new ReadableStream<Uint8Array>({
    start(controller) {
      for (const chunk of chunks) controller.enqueue(encoder.encode(chunk));
      controller.close();
    },
  });
  return new Response(stream, {
    status: 200,
    headers: { 'Content-Type': 'text/event-stream' },
  });
}

function hangingResponse(signal?: AbortSignal | null, initialChunk?: string): Response {
  const stream = new ReadableStream<Uint8Array>({
    start(controller) {
      if (initialChunk) controller.enqueue(encoder.encode(initialChunk));
      signal?.addEventListener('abort', () => {
        controller.error(new DOMException('aborted', 'AbortError'));
      });
    },
  });
  return new Response(stream, {
    status: 200,
    headers: { 'Content-Type': 'text/event-stream' },
  });
}

function sseFrame(event: string, id: string, seq: number): string {
  return (
    `event: ${event}\n` +
    `id: ${id}\n` +
    `data: ${JSON.stringify({
      seq,
      event_id: id,
      event_type: event,
      run_id: 'run-1',
      occurred_at: '2026-12-25T00:00:00.000Z',
      payload: {},
    })}\n\n`
  );
}

describe('SseClient', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('sends auth headers, reconnects with Last-Event-ID and continues seq', async () => {
    const calls: Array<{ url: string; init: RequestInit }> = [];
    const fetchMock = vi.fn(async (input: string | URL | Request, init?: RequestInit) => {
      calls.push({ url: String(input), init: init ?? {} });
      if (calls.length === 1) return responseFromChunks([sseFrame('run.created', 'evt-1', 1)]);
      return hangingResponse(init?.signal, sseFrame('heartbeat', 'evt-2', 2));
    });
    const events: SseEvent[] = [];
    const states: string[] = [];
    const client = new SseClient({
      url: '/api/agent/runs/run-1/events',
      headers: async () => ({ Authorization: 'Bearer access-1' }),
      fetchImpl: fetchMock as unknown as typeof fetch,
      onEvent: (event) => events.push(event),
      onStateChange: (state) => states.push(state),
      baseDelayMs: 5,
      maxDelayMs: 10,
      maxRetries: 3,
      heartbeatTimeoutMs: 5000,
    });

    client.start();
    await vi.waitFor(() => expect(events).toHaveLength(2), { timeout: 1000 });
    await vi.waitFor(() => expect(calls).toHaveLength(2), { timeout: 1000 });

    const firstHeaders = calls[0].init.headers as Record<string, string>;
    const secondHeaders = calls[1].init.headers as Record<string, string>;
    expect(firstHeaders.Accept).toBe('text/event-stream');
    expect(firstHeaders.Authorization).toBe('Bearer access-1');
    expect(firstHeaders['Last-Event-ID']).toBeUndefined();
    expect(secondHeaders['Last-Event-ID']).toBe('evt-1');
    expect(client.getLastEventId()).toBe('evt-2');
    expect(states).toContain('open');
    expect(states).toContain('reconnecting');

    client.close();
    expect(client.getState()).toBe('closed');
  });

  it('falls back to polling after max retries and invokes onFallback', async () => {
    const fetchMock = vi.fn(async () => new Response('down', { status: 503 }));
    const states: string[] = [];
    const onFallback = vi.fn();
    const client = new SseClient({
      url: '/api/agent/runs/run-1/events',
      headers: {},
      fetchImpl: fetchMock as unknown as typeof fetch,
      onEvent: vi.fn(),
      onStateChange: (state) => states.push(state),
      onFallback,
      baseDelayMs: 2,
      maxDelayMs: 5,
      maxRetries: 1,
      heartbeatTimeoutMs: 5000,
    });

    client.start();
    await vi.waitFor(() => expect(onFallback).toHaveBeenCalledTimes(1), { timeout: 1000 });
    expect(fetchMock).toHaveBeenCalledTimes(2);
    expect(client.getState()).toBe('polling');
    expect(states).toContain('reconnecting');
    client.close();
  });

  it('reconnects when heartbeat times out without closing the stream', async () => {
    const fetchMock = vi.fn(async (_input: string | URL | Request, init?: RequestInit) => {
      return hangingResponse(init?.signal);
    });
    const errors: unknown[] = [];
    const client = new SseClient({
      url: '/api/agent/runs/run-1/events',
      headers: {},
      fetchImpl: fetchMock as unknown as typeof fetch,
      onEvent: vi.fn(),
      onError: (error) => errors.push(error),
      baseDelayMs: 2,
      maxDelayMs: 5,
      maxRetries: 2,
      heartbeatTimeoutMs: 15,
    });

    client.start();
    await vi.waitFor(() => expect(fetchMock.mock.calls.length).toBeGreaterThanOrEqual(2), {
      timeout: 1000,
    });
    expect(errors.length).toBeGreaterThanOrEqual(1);
    client.close();
  });
});
