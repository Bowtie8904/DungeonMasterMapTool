import { beforeEach, expect, it, vi } from 'vitest';
import { chatHandlers } from './handlers/chat';
import { routeMessage, type MessageHandlers } from './message-router';
import { openRollBreakdown, renderLogEntry } from '../chat';
import { PlayerChat } from './player-chat';

vi.mock('../chat', () => ({ renderLogEntry: vi.fn(), openRollBreakdown: vi.fn() }));
vi.mock('../chat-action-reports', () => ({ ChatActionReports: class { reset() {} } }));

class Card {
  dataset: Record<string, string> = {};
  parentElement?: Container;
  details: Record<string, object> = {};
  constructor(readonly label: string) {}
  get isConnected() { return !!this.parentElement; }
  getBoundingClientRect() { return { top: 0, bottom: 30 }; }
  querySelector(selector: string) { return this.details[selector] ?? null; }
  remove() {
    if (this.parentElement) this.parentElement.children.splice(this.parentElement.children.indexOf(this), 1);
    this.parentElement = undefined;
  }
}
class Container {
  children: Card[] = [];
  insertBefore(card: Card, before: Card | null) {
    card.remove();
    const index = before ? this.children.indexOf(before) : this.children.length;
    this.children.splice(index, 0, card);
    card.parentElement = this;
  }
}
beforeEach(() => vi.clearAllMocks());

/** The App's message handling with a player chat over the given log state. */
function chatHandlersOver(panel: object) {
  const chat = Object.assign(Object.create(PlayerChat.prototype) as PlayerChat,
    { panel, host: { playerId: 'player', conn: {}, chatVisible: () => true, toast: vi.fn() } });
  return chatHandlers({ store: { applyRollUpdate: vi.fn(), state: null }, chat,
    sheets: { deliverRoll: vi.fn(), deliverRollUpdate: vi.fn() } } as never) as MessageHandlers;
}

it.each(['rollUpdate', 'chatUpdate'] as const)('keeps %s in its original DOM position without duplicate log entries', type => {
  const kind = type === 'rollUpdate' ? 'roll' : 'chat';
  const log = [1, 2, 3].map(id => ({ kind, m: { id, ts: id, text: `Original ${id}`, total: id } }));
  const middle = log[1];
  const cards = log.map(entry => new Card(String(entry.m.id)));
  const content = new Container();
  cards.forEach(card => content.insertBefore(card, null));
  const cache = new WeakMap<object, Card>(log.map((entry, index) => [entry, cards[index]]));
  const replacement = new Card('updated 2');
  vi.mocked(renderLogEntry).mockReturnValue(replacement as unknown as HTMLElement);
  const panel = {
    log, logCards: cache, logContent: content,
    logEl: { scrollTop: 17, getBoundingClientRect: () => ({ top: 0 }) },
    followChat: false, chatScrollTop: 17, captureChatScroll: vi.fn(), restoreChatScroll: vi.fn(),
  };
  routeMessage(chatHandlersOver(panel), (type === 'rollUpdate'
    ? { type, id: 2, ts: 2, total: 99 }
    : { type, message: { id: 2, ts: 2, text: 'Updated' } }) as never);
  expect(log).toHaveLength(3);
  expect(log[1]).toBe(middle);
  expect(log.map(entry => entry.m.id)).toEqual([1, 2, 3]);
  expect(content.children.map(card => card.label)).toEqual(['1', 'updated 2', '3']);
  expect(panel.chatScrollTop).toBe(17);
  expect(panel.restoreChatScroll).toHaveBeenCalledOnce();
});

it.each(['rollUpdate', 'chatUpdate'] as const)('reopens an open roll breakdown across repeated %s messages', type => {
  const kind = type === 'rollUpdate' ? 'roll' : 'chat';
  const entry = { kind, m: { id: 2, ts: 2, total: 1 } };
  const original = new Card('original');
  original.details = { '.roll-area.breakdown-open': {} };
  const areas: object[] = [];
  const content = new Container();
  content.insertBefore(original, null);
  const cache = new WeakMap<object, Card>([[entry, original]]);
  const replacement = () => {
    const card = new Card('updated');
    const area = { card };
    areas.push(area);
    card.details = { '.roll-area': area };
    return card;
  };
  vi.mocked(renderLogEntry).mockImplementation(() => replacement() as unknown as HTMLElement);
  const handlers = chatHandlersOver({
    log: [entry], logCards: cache, logContent: content,
    logEl: { scrollTop: 0, getBoundingClientRect: () => ({ top: 0 }) },
    followChat: false, chatScrollTop: 0, captureChatScroll: vi.fn(), restoreChatScroll: vi.fn(),
  });
  const update = () => routeMessage(handlers, (type === 'rollUpdate'
    ? { type, id: 2, ts: 2, total: 99 }
    : { type, message: { id: 2, ts: 2, text: 'Updated' } }) as never);
  update();
  expect(openRollBreakdown).toHaveBeenCalledOnce();
  expect(openRollBreakdown).toHaveBeenCalledWith(areas[0]);
  expect(content.children[0]).toBe((areas[0] as { card: Card }).card);
  // Closed meanwhile (the new card has no open area): the next update leaves it closed.
  update();
  expect(openRollBreakdown).toHaveBeenCalledOnce();
});
