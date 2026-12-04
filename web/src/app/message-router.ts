import type { ServerMessage } from '../protocol';

export type MessageType = ServerMessage['type'];

/** The server message of one type. */
export type MessageOf<K extends MessageType> = Extract<ServerMessage, { type: K }>;

/**
 * One handler per server message type. The map is exhaustive: a message type in `ServerMessage` without a handler, or a
 * handler for a type that is not in it, does not compile.
 */
export type MessageHandlers = { [K in MessageType]: (msg: MessageOf<K>) => void };

/**
 * The handlers one feature module contributes, written as `{ ... } satisfies MessageHandlerGroup`. `satisfies` types each
 * handler's message and rejects a key that is no message type.
 */
export type MessageHandlerGroup = Partial<MessageHandlers>;

/** The handler of a message the page takes no action on. */
export function ignoreMessage(): void {}

/** Hands a message to the handler of its type; a type this client does not know (from a newer host) is ignored. */
export function routeMessage(handlers: MessageHandlers, msg: ServerMessage): void {
  if (!Object.prototype.hasOwnProperty.call(handlers, msg.type)) return;
  (handlers[msg.type] as (message: ServerMessage) => void)(msg);
}
