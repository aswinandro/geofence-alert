import { describe, expect, it } from 'vitest';

import { SseParser } from './sse';

describe('SseParser', () => {
  it('parses named events and ignores keep-alive comments', () => {
    const parser = new SseParser();
    const messages = parser.push('event:hello\ndata:{"a":1}\n\n:keep-alive\n\nevent:assets\ndata:[]\n\n');
    expect(messages).toEqual([
      { event: 'hello', data: '{"a":1}' },
      { event: 'assets', data: '[]' },
    ]);
  });

  it('joins an event split across chunks at any point, including between \\r and \\n', () => {
    const parser = new SseParser();
    const text = 'event: alerts\r\ndata: [{"x":"y"}]\r\n\r\n';
    const out = [];
    for (const ch of text) {
      out.push(...parser.push(ch));
    }
    expect(out).toEqual([{ event: 'alerts', data: '[{"x":"y"}]' }]);
  });

  it('joins multi-line data and defaults the event name', () => {
    const parser = new SseParser();
    expect(parser.push('data: one\ndata: two\n\n')).toEqual([{ event: 'message', data: 'one\ntwo' }]);
  });

  it('drops an event name that came without data', () => {
    const parser = new SseParser();
    expect(parser.push('event: lonely\n\ndata: x\n\n')).toEqual([{ event: 'message', data: 'x' }]);
  });
});
