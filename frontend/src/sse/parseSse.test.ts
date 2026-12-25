import { describe, expect, it } from 'vitest';
import { SseParser } from './parseSse';

describe('SseParser', () => {
  it('parses fragmented chunks, CRLF, multi-line data, comments, id and retry', () => {
    const parser = new SseParser();
    const first = parser.feed(': keepalive\r\nevent: run.status\r\nid: evt-1\r\ndata: line1\r\ndata: line2\r\n');
    expect(first).toEqual([]);
    const rest = parser.feed('retry: 2500\r\n\r\n');
    expect(rest).toEqual([
      {
        event: 'run.status',
        data: 'line1\nline2',
        id: 'evt-1',
        retry: 2500,
      },
    ]);
  });

  it('dispatches multiple events in one chunk and defaults event name to message', () => {
    const parser = new SseParser();
    const events = parser.feed(
      'data: {"a":1}\n\n' +
        'event: heartbeat\ndata: {"b":2}\n\n' +
        ': comment only\n\n',
    );
    expect(events).toEqual([
      { event: 'message', data: '{"a":1}' },
      { event: 'heartbeat', data: '{"b":2}' },
    ]);
  });

  it('supports split CRLF and ignores invalid retry values', () => {
    const parser = new SseParser();
    expect(parser.feed('event: x\r')).toEqual([]);
    const events = parser.feed('\ndata: value\r\nretry: nope\r\n\r\n');
    expect(events).toEqual([{ event: 'x', data: 'value' }]);
  });
});
