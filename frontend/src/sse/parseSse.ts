export interface ParsedSseEvent {
  event: string;
  data: string;
  id?: string;
  retry?: number;
}

/** Incremental text/event-stream parser (handles split chunks and multi-line data). */
export class SseParser {
  private buffer = '';
  private eventName = '';
  private dataLines: string[] = [];
  private eventId: string | undefined;
  private retry: number | undefined;

  feed(chunk: string): ParsedSseEvent[] {
    this.buffer += chunk;
    const events: ParsedSseEvent[] = [];
    let newlineIndex = this.buffer.indexOf('\n');
    while (newlineIndex >= 0) {
      let line = this.buffer.slice(0, newlineIndex);
      this.buffer = this.buffer.slice(newlineIndex + 1);
      if (line.endsWith('\r')) line = line.slice(0, -1);
      const parsed = this.processLine(line);
      if (parsed) events.push(parsed);
      newlineIndex = this.buffer.indexOf('\n');
    }
    return events;
  }

  private processLine(line: string): ParsedSseEvent | null {
    if (line === '') return this.dispatch();
    if (line.startsWith(':')) return null;

    const separator = line.indexOf(':');
    const field = separator >= 0 ? line.slice(0, separator) : line;
    let value = separator >= 0 ? line.slice(separator + 1) : '';
    if (value.startsWith(' ')) value = value.slice(1);

    if (field === 'event') {
      this.eventName = value;
    } else if (field === 'data') {
      this.dataLines.push(value);
    } else if (field === 'id') {
      if (!value.includes('\u0000')) this.eventId = value;
    } else if (field === 'retry') {
      if (/^\d+$/.test(value)) this.retry = Number(value);
    }
    return null;
  }

  private dispatch(): ParsedSseEvent | null {
    if (this.dataLines.length === 0) {
      this.eventName = '';
      this.eventId = undefined;
      this.retry = undefined;
      return null;
    }
    const event: ParsedSseEvent = {
      event: this.eventName || 'message',
      data: this.dataLines.join('\n'),
    };
    if (this.eventId !== undefined) event.id = this.eventId;
    if (this.retry !== undefined) event.retry = this.retry;
    this.eventName = '';
    this.dataLines = [];
    this.eventId = undefined;
    this.retry = undefined;
    return event;
  }
}
