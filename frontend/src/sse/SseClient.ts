import { SseParser } from './parseSse';

export type SseConnectionState =
  | 'idle'
  | 'connecting'
  | 'open'
  | 'reconnecting'
  | 'polling'
  | 'closed';

export interface SseEvent {
  event: string;
  data: unknown;
  rawData: string;
  id?: string;
  retry?: number;
}

export interface SseClientOptions {
  url: string;
  headers: Record<string, string> | (() => Promise<Record<string, string>>);
  initialLastEventId?: string | null;
  fetchImpl?: typeof fetch;
  onEvent: (event: SseEvent) => void;
  onStateChange?: (state: SseConnectionState) => void;
  onError?: (error: unknown) => void;
  onFallback?: () => void;
  maxRetries?: number;
  baseDelayMs?: number;
  maxDelayMs?: number;
  heartbeatTimeoutMs?: number;
}

/** Fetch-based SSE client; supports Authorization and Last-Event-ID headers. */
export class SseClient {
  private readonly options: Required<Pick<SseClientOptions, 'maxRetries' | 'baseDelayMs' | 'maxDelayMs' | 'heartbeatTimeoutMs'>> & SseClientOptions;
  private state: SseConnectionState = 'idle';
  private stopped = true;
  private attempt = 0;
  private lastEventId: string | null;
  private controller: AbortController | null = null;
  private reconnectTimer: ReturnType<typeof setTimeout> | null = null;
  private heartbeatTimer: ReturnType<typeof setTimeout> | null = null;
  private serverRetryMs: number | null = null;

  constructor(options: SseClientOptions) {
    this.options = {
      maxRetries: 5,
      baseDelayMs: 1000,
      maxDelayMs: 15000,
      heartbeatTimeoutMs: 45000,
      ...options,
    };
    this.lastEventId = options.initialLastEventId ?? null;
  }

  getState(): SseConnectionState {
    return this.state;
  }

  getLastEventId(): string | null {
    return this.lastEventId;
  }

  start(): void {
    if (!this.stopped && this.state !== 'closed' && this.state !== 'idle') return;
    this.stopped = false;
    this.attempt = 0;
    void this.connect();
  }

  reconnect(): void {
    if (this.stopped) return;
    this.clearTimers();
    this.controller?.abort();
    this.controller = null;
    void this.connect();
  }

  close(): void {
    this.stopped = true;
    this.clearTimers();
    this.controller?.abort();
    this.controller = null;
    this.setState('closed');
  }

  private setState(next: SseConnectionState): void {
    if (this.state === next) return;
    this.state = next;
    this.options.onStateChange?.(next);
  }

  private clearTimers(): void {
    if (this.reconnectTimer !== null) {
      clearTimeout(this.reconnectTimer);
      this.reconnectTimer = null;
    }
    if (this.heartbeatTimer !== null) {
      clearTimeout(this.heartbeatTimer);
      this.heartbeatTimer = null;
    }
  }

  private resetHeartbeat(): void {
    if (this.heartbeatTimer !== null) clearTimeout(this.heartbeatTimer);
    if (this.options.heartbeatTimeoutMs <= 0) return;
    this.heartbeatTimer = setTimeout(() => {
      this.heartbeatTimer = null;
      this.controller?.abort();
    }, this.options.heartbeatTimeoutMs);
  }

  private async resolveHeaders(): Promise<Record<string, string>> {
    const base = typeof this.options.headers === 'function'
      ? await this.options.headers()
      : this.options.headers;
    return {
      Accept: 'text/event-stream',
      ...base,
      ...(this.lastEventId ? { 'Last-Event-ID': this.lastEventId } : {}),
    };
  }

  private scheduleReconnect(): void {
    if (this.stopped) return;
    this.attempt += 1;
    if (this.attempt > this.options.maxRetries) {
      this.setState('polling');
      this.options.onFallback?.();
      return;
    }
    this.setState('reconnecting');
    const exponential = this.options.baseDelayMs * 2 ** (this.attempt - 1);
    const delay = Math.min(
      this.options.maxDelayMs,
      this.serverRetryMs ?? exponential,
    );
    this.reconnectTimer = setTimeout(() => {
      this.reconnectTimer = null;
      void this.connect();
    }, delay);
  }

  private handleFrame(
    frame: { event: string; data: string; id?: string; retry?: number },
    parser: SseParser,
    decoder: TextDecoder,
  ): void {
    void parser;
    void decoder;
    if (frame.id !== undefined) this.lastEventId = frame.id;
    if (frame.retry !== undefined) this.serverRetryMs = frame.retry;
    this.attempt = 0;
    this.resetHeartbeat();

    let data: unknown = undefined;
    if (frame.data !== '') {
      try {
        data = JSON.parse(frame.data) as unknown;
      } catch {
        data = frame.data;
      }
    }
    try {
      this.options.onEvent({
        event: frame.event,
        data,
        rawData: frame.data,
        id: frame.id,
        retry: frame.retry,
      });
    } catch (error) {
      this.options.onError?.(error);
    }
  }

  private async connect(): Promise<void> {
    if (this.stopped) return;
    if (this.reconnectTimer !== null) {
      clearTimeout(this.reconnectTimer);
      this.reconnectTimer = null;
    }
    this.setState(this.attempt > 0 ? 'reconnecting' : 'connecting');

    const controller = new AbortController();
    this.controller = controller;
    const fetchFn = this.options.fetchImpl ?? globalThis.fetch;
    const parser = new SseParser();
    const decoder = new TextDecoder();

    try {
      if (!fetchFn) throw new Error('fetch unavailable');
      const headers = await this.resolveHeaders();
      if (this.stopped) return;
      const response = await fetchFn(this.options.url, {
        method: 'GET',
        headers,
        signal: controller.signal,
        credentials: 'same-origin',
      });
      if (!response.ok || !response.body) {
        throw new Error(`SSE HTTP ${response.status}`);
      }
      this.setState('open');
      this.resetHeartbeat();

      const reader = response.body.getReader();
      while (!this.stopped) {
        const { done, value } = await reader.read();
        if (done) break;
        if (value) {
          const text = decoder.decode(value, { stream: true });
          for (const frame of parser.feed(text)) {
            this.handleFrame(frame, parser, decoder);
            if (this.stopped) break;
          }
        }
      }
      if (!this.stopped) this.scheduleReconnect();
    } catch (error) {
      if (this.stopped) return;
      this.options.onError?.(error);
      this.scheduleReconnect();
    } finally {
      if (this.heartbeatTimer !== null) {
        clearTimeout(this.heartbeatTimer);
        this.heartbeatTimer = null;
      }
      if (this.controller === controller) this.controller = null;
    }
  }
}
