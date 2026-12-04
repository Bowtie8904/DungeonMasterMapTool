import { describe, expect, it, vi } from 'vitest';
import { routeMessage, type MessageHandlers } from './message-router';
import type { ServerMessage } from '../protocol';

describe('server message routing', () => {
  it('hands a message to the handler of its type only', () => {
    const error = vi.fn();
    const pause = vi.fn();
    const handlers = { error, pause } as unknown as MessageHandlers;
    routeMessage(handlers, { type: 'error', message: 'Nope' });
    expect(error).toHaveBeenCalledWith({ type: 'error', message: 'Nope' });
    expect(pause).not.toHaveBeenCalled();
  });

  it('ignores a message type this client does not know, including inherited object keys', () => {
    const handlers = { error: vi.fn() } as unknown as MessageHandlers;
    expect(() => routeMessage(handlers, { type: 'fromANewerHost' } as unknown as ServerMessage)).not.toThrow();
    expect(() => routeMessage(handlers, { type: 'toString' } as unknown as ServerMessage)).not.toThrow();
  });
});
