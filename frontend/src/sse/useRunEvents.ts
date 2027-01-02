import { useCallback, useEffect, useRef, useState } from 'react';
import { agentApi } from '@/api/agent';
import { resolveRequestUrl } from '@/api/client';
import { getRequestStoreId } from '@/auth/storeContext';
import { getAccessToken } from '@/auth/tokenMemory';
import type { RunDetail } from '@/api/types';
import { SseClient, type SseEvent } from './SseClient';
import {
  applyRunEvent,
  INITIAL_RUN_STREAM_STATE,
  isTerminalRunStatus,
  parseRunSseEvent,
  type RunStreamState,
} from './runEvents';

export interface UseRunEventsResult {
  state: RunStreamState;
  mode: 'sse' | 'polling' | 'idle';
  connectionState: string;
  error: unknown;
  refresh: () => Promise<void>;
}

async function authHeaders(): Promise<Record<string, string>> {
  const headers: Record<string, string> = { Accept: 'text/event-stream' };
  const token = getAccessToken();
  if (token) headers.Authorization = `Bearer ${token}`;
  const storeId = getRequestStoreId();
  if (storeId) headers['X-Store-Id'] = storeId;
  return headers;
}

export function useRunEvents(runId: string | undefined): UseRunEventsResult {
  const [state, setState] = useState<RunStreamState>(INITIAL_RUN_STREAM_STATE);
  const [mode, setMode] = useState<'sse' | 'polling' | 'idle'>('idle');
  const [connectionState, setConnectionState] = useState('idle');
  const [error, setError] = useState<unknown>(null);
  const clientRef = useRef<SseClient | null>(null);

  const syncFromDetail = useCallback((detail: RunDetail) => {
    setState((previous) => ({
      ...previous,
      status: detail.status,
      progress: typeof detail.progress === 'number' ? detail.progress : previous.progress,
      currentNode: detail.current_node ?? previous.currentNode,
      errorCode: detail.error_code ?? previous.errorCode,
      terminalReason: detail.terminal_reason ?? previous.terminalReason,
    }));
  }, []);

  const fetchDetail = useCallback(async () => {
    if (!runId) return;
    try {
      const detail = await agentApi.getRun(runId);
      syncFromDetail(detail);
      setError(null);
    } catch (caught) {
      setError(caught);
    }
  }, [runId, syncFromDetail]);

  useEffect(() => {
    if (!runId) return undefined;
    let disposed = false;
    setState(INITIAL_RUN_STREAM_STATE);
    setMode('sse');
    void fetchDetail();

    const seenEventIds = new Set<string>();
    const client = new SseClient({
      url: resolveRequestUrl(agentApi.eventsPath(runId)),
      headers: authHeaders,
      onEvent: (sse: SseEvent) => {
        if (disposed) return;
        const event = parseRunSseEvent(sse);
        if (!event) return;
        if (seenEventIds.has(event.event_id)) return;
        seenEventIds.add(event.event_id);
        setState((previous) => applyRunEvent(previous, event));
      },
      onStateChange: (next) => setConnectionState(next),
      onError: (caught) => setError(caught),
      onFallback: () => {
        if (!disposed) setMode('polling');
      },
    });
    clientRef.current = client;
    client.start();

    return () => {
      disposed = true;
      client.close();
      clientRef.current = null;
    };
  }, [fetchDetail, runId]);

  useEffect(() => {
    if (isTerminalRunStatus(state.status)) {
      clientRef.current?.close();
      clientRef.current = null;
      setMode('idle');
    }
  }, [state.status]);

  useEffect(() => {
    if (mode !== 'polling' || !runId || isTerminalRunStatus(state.status)) return undefined;
    const timer = setInterval(() => {
      void fetchDetail();
    }, 5000);
    return () => clearInterval(timer);
  }, [fetchDetail, mode, runId, state.status]);

  return {
    state,
    mode,
    connectionState,
    error,
    refresh: fetchDetail,
  };
}
