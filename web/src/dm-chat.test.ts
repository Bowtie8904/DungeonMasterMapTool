import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { installFakeDom, settle, FakeElement } from './test-support/fake-dom';
import { DmChatPage, dmCommand, startDmChat, type DmChatHostBridge, type DmServerMessage, type SocketLike } from './dm-chat';
import { ChatPanel } from './chat-panel';
import { renderLogEntry, setSourcePreviewHost } from './chat';
import type { ChatMessage, RollMessage } from './protocol';
import { sharedText } from './daggerheart/text-catalog';

class FakeSocket implements SocketLike {
  readyState = 0;
  sent: Array<Record<string, unknown>> = [];
  closed = false;
  onopen: ((event: unknown) => void) | null = null;
  onmessage: ((event: { data: unknown }) => void) | null = null;
  onclose: ((event: { code: number; reason?: string }) => void) | null = null;
  constructor(readonly url: string) {}
  send(data: string): void { this.sent.push(JSON.parse(data)); }
  close(): void { this.closed = true; this.readyState = 3; }
  open(): void { this.readyState = 1; this.onopen?.({}); }
  receive(message: DmServerMessage | Record<string, unknown>): void { this.onmessage?.({ data: JSON.stringify(message) }); }
  drop(code = 1006): void { this.readyState = 3; this.onclose?.({ code }); }
}

const chat = (id: number, extra: Partial<ChatMessage> = {}): ChatMessage & { type: 'chat' } =>
  ({ type: 'chat', id, ts: id * 1000, fromId: 'p1', from: 'Mara', text: `Message ${id}`, ...extra });
const roll = (id: number, extra: Partial<RollMessage> = {}): RollMessage & { type: 'roll' } =>
  ({ type: 'roll', id, ts: id * 1000, fromId: 'dm', from: 'DM', expression: '1d20+2', rolls: [7], total: 9, ...extra });
const roster = (players: Array<[string, string, number]>) => ({ type: 'roster' as const,
  players: players.map(([playerId, playerName, connections]) => ({ playerId, playerName, connections, pingMs: 0 })) });

let body: FakeElement;
let sockets: FakeSocket[];

function page(host?: DmChatHostBridge, token = 'grant-token'): { page: DmChatPage; socket: FakeSocket } {
  const created = new DmChatPage(token, url => {
    const socket = new FakeSocket(url);
    sockets.push(socket);
    return socket;
  }, () => host);
  body.append(created.element as unknown as FakeElement);
  created.start();
  sockets[0]?.open();
  return { page: created, socket: sockets[0] };
}

const cards = () => body.querySelectorAll('.log-content article.entry');
const cardOf = (id: number) => cards().find(card => card.dataset.messageId === String(id));
const input = (p: DmChatPage) => p.chat.input as unknown as FakeElement;
const pressEnter = async (p: DmChatPage) => {
  for (const handler of input(p).listeners.get('keydown') ?? []) await handler({ key: 'Enter' } as never);
};
const type = async (p: DmChatPage, text: string) => { input(p).value = text; await pressEnter(p); };
const options = () => body.querySelector('select')!.children as FakeElement[];

beforeEach(() => {
  body = installFakeDom().body;
  sockets = [];
  vi.stubGlobal('location', { protocol: 'http:', host: '127.0.0.1:7080', hash: '#grant-token', pathname: '/', search: '?dm-chat=1' });
  vi.stubGlobal('window', { setTimeout: (fn: () => void, ms: number) => setTimeout(fn, ms), addEventListener: () => {}, innerWidth: 320, innerHeight: 640 });
  (FakeElement.prototype as unknown as { dispatchEvent(event: Event): boolean }).dispatchEvent = function (this: FakeElement, event: Event) {
    void this.dispatch(event.type);
    return true;
  };
  vi.stubGlobal('fetch', vi.fn(async () => ({ ok: true, json: async () => ({ available: 1 }) })));
});
afterEach(() => {
  setSourcePreviewHost(null);
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe('DM chat page', () => {
  it('connects with the grant and shows dmHistory (200, oldest first) replacing the log, with player portraits', () => {
    const { socket } = page();
    expect(socket.url).toBe('ws://127.0.0.1:7080/ws?dm-chat=grant-token');
    socket.receive({ type: 'dmChatHello', sessionName: 'Friday', historyLimit: 200 });
    socket.receive(chat(1));
    const history = Array.from({ length: 200 }, (_, i) => chat(i + 10, i === 0 ? { fromArtwork: '/a/portrait_1.img' } : {}));
    socket.receive({ type: 'dmHistory', messages: history });
    expect(cards().map(card => card.dataset.messageId)).toEqual(history.map(m => String(m.id)));
    expect(cardOf(10)!.querySelector('.message-avatar img')).toMatchObject({ src: '/a/portrait_1.img' });
    expect(cardOf(11)!.querySelector('.message-avatar')!.text()).toBe('M');
    socket.receive({ type: 'dmHistory', messages: [chat(500)] });
    expect(cards().map(card => card.dataset.messageId)).toEqual(['500']);
  });

  it('shows the real values of a secret roll with the "players see ?" note', async () => {
    const breakdowns: Array<Record<string, unknown>> = [];
    const { socket } = page({ showBreakdown: json => breakdowns.push(JSON.parse(json)) });
    socket.receive({ type: 'dmHistory', messages: [roll(1, { secret: true, expression: '1d20', rolls: [0], total: 0,
      secretReal: { expression: '1d20+2', rolls: [17], total: 19 } })] });
    const card = cardOf(1)!;
    expect(card.querySelector('.roll-total strong')!.text()).toBe('19');
    expect(card.querySelector('.roll-die strong')!.text()).toBe('17');
    expect(card.querySelector('.roll-title')!.text()).toBe(sharedText('roll.title.secret'));
    expect(card.querySelector('.roll-secret-note')!.text()).toContain(sharedText('chat.roll.secretNote'));
    await card.querySelector('.roll-area')!.click();
    expect(breakdowns).toMatchObject([{ formula: '1d20+2', total: '19' }]);
    // What players get (no secretReal) stays masked.
    const masked = renderLogEntry({ kind: 'roll', m: roll(2, { secret: true, rolls: [0], total: 0 }) }, 'p1') as unknown as FakeElement;
    expect(masked.querySelector('.roll-total strong')!.text()).toBe('?');
    expect(masked.querySelector('.roll-secret-note')).toBeNull();
  });

  it('shows the read-only Player actions footer and updates it live from chatActions', () => {
    const { socket } = page();
    socket.receive({ type: 'dmHistory', messages: [roll(1, { dmActions: [
      { playerId: 'p1', name: 'Mara', actions: [{ label: 'Spend Hope', disabled: false, detail: '' }, { label: 'Reroll', disabled: true, detail: 'Used' }] },
    ] }), chat(2)] });
    const footer = () => cardOf(1)!.querySelector('details.dm-actions');
    expect(footer()!.querySelector('.dm-actions-title')!.text()).toBe('Player actions (2)');
    expect(footer()!.querySelector('.dm-actions-preview')!.text()).toBe('Mara: Spend Hope  ·  Mara: Reroll (unavailable)');
    expect(footer()!.querySelector('.dm-action-label.unavailable')!.text()).toBe('Reroll');
    expect(footer()!.buttons()).toEqual([]);
    expect(cardOf(2)!.querySelector('details.dm-actions')).toBeNull();
    socket.receive({ type: 'chatActions', id: 2, ts: 2000, players: [{ playerId: 'p2', name: 'Theo', actions: [{ label: 'Help', disabled: false, detail: '' }] }] });
    expect(cardOf(2)!.querySelector('.dm-actions-title')!.text()).toBe('Player actions (1)');
    socket.receive({ type: 'chatActions', id: 1, ts: 1000, players: [] });
    expect(footer()).toBeNull();
  });

  it('keeps the breakdown and disclosures open across chatActions, rollUpdate and chatUpdate', async () => {
    const breakdowns: Array<Record<string, unknown>> = [];
    let hidden = 0;
    const { socket, page: dm } = page({ showBreakdown: json => breakdowns.push(JSON.parse(json)), hideBreakdown: () => { hidden++; } });
    const actions = [{ playerId: 'p1', name: 'Mara', actions: [{ label: 'Spend Hope', disabled: false, detail: '' }] }];
    socket.receive({ type: 'dmHistory', messages: [roll(1, { dmActions: actions }), chat(2, { dmActions: actions })] });
    await cardOf(1)!.querySelector('.roll-area')!.click();
    expect(cardOf(1)!.querySelector('.roll-area.breakdown-open')).not.toBeNull();
    cardOf(1)!.querySelector('details.dm-actions')!.open = true;
    cardOf(2)!.querySelector('details.dm-actions')!.open = true;
    socket.receive({ type: 'chatActions', id: 1, ts: 1000, players: [...actions, { playerId: 'p2', name: 'Theo', actions: [{ label: 'Help', disabled: false, detail: '' }] }] });
    socket.receive({ type: 'rollUpdate', id: 1, ts: 1000, total: 12 });
    expect(cardOf(1)!.querySelector('.roll-total strong')!.text()).toBe('12');
    expect(cardOf(1)!.querySelector('.roll-area.breakdown-open')).not.toBeNull();
    expect(breakdowns.at(-1)).toMatchObject({ total: '12' });
    expect(cardOf(1)!.querySelector('details.dm-actions')!.open).toBe(true);
    expect(cardOf(1)!.querySelector('.dm-actions-title')!.text()).toBe('Player actions (2)');
    socket.receive({ type: 'chatUpdate', message: { ...chat(2), text: 'Edited' } });
    expect(cardOf(2)!.querySelector('.message-text')!.text()).toBe('Edited');
    expect(cardOf(2)!.querySelector('details.dm-actions')!.open).toBe(true);
    expect(cards().map(card => card.dataset.messageId)).toEqual(['1', '2']);
    // The DM app closed its popup (Escape): the roll is no longer open.
    const before = hidden;
    dm.api.closeBreakdown();
    expect(cardOf(1)!.querySelector('.roll-area.breakdown-open')).toBeNull();
    expect(hidden).toBe(before + 1);
  });

  it('offers Apply damage on player damage rolls in its own window and shows what was applied with Undo', async () => {
    const opened: string[] = [];
    const { socket } = page({ openApplyDamage: request => opened.push(request) });
    const damage = roll(1, { fromId: 'p1', from: 'Kael', label: 'Longsword damage', source: 'damage,magicdamage', total: 14, actorId: 'hero' });
    socket.receive({ type: 'dmHistory', messages: [damage, roll(2), roll(3, { fromId: 'p1', source: 'damage,takedamage' })] });
    const button = () => cardOf(1)!.querySelector('button.apply-damage');
    expect(button()!.text()).toBe('Apply damage');
    expect(button()!.classList.contains('primary')).toBe(true);
    expect(cardOf(2)!.querySelector('button.apply-damage'), 'the DM own roll').toBeNull();
    expect(cardOf(3)!.querySelector('button.apply-damage'), 'damage players take').toBeNull();

    // The picker opens in the DM app's own window, not in the chat.
    await button()!.click();
    expect(opened.map(request => JSON.parse(request))).toEqual([
      { id: 1, ts: 1000, actorId: 'hero', roller: 'Kael', title: 'Longsword damage', damage: 14, type: 'magic' }]);
    expect(body.querySelector('dialog')).toBeNull();
    expect(socket.sent).toEqual([]);

    socket.receive({ type: 'dmDamage', id: 1, ts: 1000, applied: [
      { entry: 'e1', tokenId: 't1', name: 'Skeleton Warrior', color: { key: 'red', name: 'Red', hex: '#e6194b' }, hp: 3, defeated: false, label: 'Severe · 3 HP' }] });
    expect(cardOf(1)!.querySelector('.dm-damage-text')!.text()).toBe('Red Skeleton Warrior: 3 HP');
    expect(button()!.text()).toBe('Apply again');
    expect(button()!.classList.contains('primary')).toBe(false);
    await cardOf(1)!.querySelector('button.dm-damage-undo')!.click();
    expect(socket.sent.at(-1)).toMatchObject({ type: 'dmUndoDamage', id: 1, ts: 1000, entry: 'e1' });
  });

  it('deletes any message for everyone and removes it on chatDeleted', async () => {
    const { socket } = page();
    socket.receive({ type: 'dmHistory', messages: [chat(1), roll(2)] });
    for (const card of cards()) expect(card.querySelector('.message-header button.message-delete')!.ariaLabel).toBe('Delete for everyone');
    await cardOf(2)!.querySelector('button.message-delete')!.click();
    expect(socket.sent).toEqual([{ type: 'dmDelete', id: 2, ts: 2000 }]);
    socket.receive({ type: 'chatDeleted', id: 2, ts: 2000 });
    expect(cards().map(card => card.dataset.messageId)).toEqual(['1']);
  });

  it('empties the log on chatCleared', () => {
    const { page: dm, socket } = page();
    socket.receive({ type: 'dmHistory', messages: [chat(1), roll(2)] });
    socket.receive({ type: 'chatCleared' });
    expect(cards()).toEqual([]);
    expect(dm.chat.log).toEqual([]);
  });

  it('parses every DM command', () => {
    expect(dmCommand('Hello there', undefined, false)).toEqual({ type: 'dmChat', text: 'Hello there' });
    expect(dmCommand('Psst', 'p1', false)).toEqual({ type: 'dmChat', text: 'Psst', toId: 'p1' });
    expect(dmCommand('/em looms over the table', undefined, false)).toEqual({ type: 'dmEmote', text: 'looms over the table' });
    expect(dmCommand('/em', 'p1', false)).toEqual({ type: 'dmEmote', text: '', toId: 'p1' });
    expect(dmCommand('/r 2d6+3', undefined, false)).toEqual({ type: 'dmRoll', expression: '2d6+3', secret: false });
    expect(dmCommand('/ROLL 1d20', 'p1', false)).toEqual({ type: 'dmRoll', expression: '1d20', secret: false, toId: 'p1' });
    expect(dmCommand('/sr 1d20', undefined, false)).toEqual({ type: 'dmRoll', expression: '1d20', secret: true });
    expect(dmCommand('/secret 1d8', undefined, false)).toEqual({ type: 'dmRoll', expression: '1d8', secret: true });
    expect(dmCommand('/r 1d8', undefined, true)).toEqual({ type: 'dmRoll', expression: '1d8', secret: true });
    expect(dmCommand('/r', undefined, false)).toEqual({ error: sharedText('dmChat.command.diceRequired') });
    const coin = { command: 'coin', name: 'Coin flip', owner: 'dm', arguments: [{ name: 'heads', default: '1' }, { name: 'tails', default: '2' }],
      dice: [{ name: 'Coin', count: 1, sides: 2, faces: ['{1}', '{2}'] }] };
    expect(dmCommand('/coin', undefined, false, [coin])).toEqual({ type: 'dmRoll', preset: 'coin', args: [], secret: false });
    expect(dmCommand('/COIN "left side" right', 'p1', true, [coin]))
      .toEqual({ type: 'dmRoll', preset: 'coin', args: ['left side', 'right'], secret: true, toId: 'p1' });
    expect(dmCommand('/coin a b c', undefined, false, [coin])).toEqual({ error: sharedText('dicePresets.roll.tooManyArguments', { command: 'coin', count: 2 }) });
    expect(dmCommand('/coins', undefined, false, [coin])).toEqual({ type: 'dmChat', text: '/coins' });
    expect(dmCommand('/coin', undefined, false)).toEqual({ type: 'dmChat', text: '/coin' });
    expect(dmCommand('/reaction agility', 'p1', false)).toEqual({ type: 'dmReaction', trait: 'agility' });
    expect(dmCommand('/reaction 12 strength', undefined, false)).toEqual({ type: 'dmReaction', trait: 'strength', difficulty: 12 });
    expect(dmCommand('/reaction END', undefined, false)).toEqual({ type: 'dmReaction', action: 'end' });
    for (const bad of ['/reaction', '/reaction 14', '/reaction agility strength', '/reaction agility 140'])
      expect(dmCommand(bad, undefined, false)).toEqual({ error: sharedText('dmChat.command.reactionUsage') });
    expect(dmCommand('/group agility 14', 'p1', false)).toEqual({ type: 'dmGroup', trait: 'agility', difficulty: 14 });
    expect(dmCommand('/group 12 Strength', undefined, false)).toEqual({ type: 'dmGroup', trait: 'Strength', difficulty: 12 });
    expect(dmCommand('/group End', undefined, false)).toEqual({ type: 'dmGroup', action: 'end' });
    for (const bad of ['/group', '/group 14', '/group agility strength', '/group 12 14', '/group 140', '/group agi-lity'])
      expect(dmCommand(bad, undefined, false)).toEqual({ error: sharedText('dmChat.command.groupUsage') });
    expect(dmCommand('/groupie', undefined, false)).toEqual({ type: 'dmChat', text: '/groupie' });
    expect(dmCommand('/gold 500', 'p1', false)).toEqual({ type: 'dmGold', amount: 500, toId: 'p1' });
    for (const bad of ['/gold', '/gold 0', '/gold 1.5', '/gold 1000000000', '/gold -3'])
      expect(dmCommand(bad, undefined, false)).toEqual({ error: sharedText('dmChat.command.goldUsage') });
    expect(dmCommand('/rest is plain text', undefined, false)).toEqual({ type: 'dmChat', text: '/rest is plain text' });
  });

  it('sends on Enter, clears the input on an ok dmResult and shows errors in the inline status line', async () => {
    const { page: p, socket } = page();
    socket.receive(roster([['p1', 'Mara', 1]]));
    await type(p, '/em grins');
    const emote = socket.sent.at(-1)!;
    expect(emote).toMatchObject({ type: 'dmEmote', text: 'grins' });
    expect(typeof emote.reqId).toBe('string');
    socket.receive(chat(1, { fromId: 'dm', from: 'Gamemaster', text: 'Gamemaster grins', emote: true }));
    socket.receive({ type: 'dmResult', reqId: emote.reqId as string, command: 'dmEmote', ok: true });
    expect(input(p).value).toBe('');
    expect(cardOf(1)!.classList.contains('emote')).toBe(true);
    const status = body.querySelector('.chat-status')!;
    expect(status.classList.contains('hidden')).toBe(true);

    await type(p, '/r 2d');
    socket.receive({ type: 'dmResult', reqId: socket.sent.at(-1)!.reqId as string, command: 'dmRoll', ok: false, error: 'Invalid dice.' });
    expect(status.text()).toBe('Invalid dice.');
    expect(status.classList.contains('error')).toBe(true);
    expect(input(p).value).toBe('/r 2d');

    await type(p, '/gold lots');
    expect(status.text()).toBe(sharedText('dmChat.command.goldUsage'));
    expect(socket.sent.at(-1)!.type).toBe('dmRoll');

    for (const [text, expected] of [['/reaction Agility', { type: 'dmReaction', trait: 'Agility' }], ['/gold 25', { type: 'dmGold', amount: 25 }],
      ['/sr 1d20', { type: 'dmRoll', expression: '1d20', secret: true }], ['Hello', { type: 'dmChat', text: 'Hello' }]] as const) {
      await type(p, text);
      expect(socket.sent.at(-1)).toMatchObject(expected);
      socket.receive({ type: 'dmResult', reqId: socket.sent.at(-1)!.reqId as string, command: expected.type, ok: true });
      expect(status.classList.contains('hidden')).toBe(true);
    }
    socket.receive({ type: 'error', message: 'The DM chat page cannot send this message.' });
    expect(status.text()).toBe('The DM chat page cannot send this message.');
  });

  it('mirrors the secret-roll toggle through the bridge and uses it for /r', async () => {
    const host = { secretRollChanged: vi.fn(), unreadChanged: vi.fn() };
    const { page: p, socket } = page(host);
    const changed = vi.fn();
    p.api.onSecretRollChanged(changed);
    const toggle = body.querySelector('button.chat-secret-toggle')!;
    expect(toggle.getAttribute('aria-pressed')).toBe('false');
    await toggle.click();
    expect(toggle.getAttribute('aria-pressed')).toBe('true');
    expect(host.secretRollChanged).toHaveBeenCalledWith(true);
    expect(changed).toHaveBeenCalledWith(true);
    expect(p.api.secretRoll()).toBe(true);
    await type(p, '/r 1d20');
    expect(socket.sent.at(-1)).toMatchObject({ type: 'dmRoll', expression: '1d20', secret: true });
    p.api.setSecretRoll(false);
    expect(toggle.getAttribute('aria-pressed')).toBe('false');
    expect(host.secretRollChanged).toHaveBeenCalledTimes(1);
    await type(p, '/roll 1d20');
    expect(socket.sent.at(-1)).toMatchObject({ secret: false });
  });

  it('lists Everyone and the connected players only, and blocks sending to a player who left', async () => {
    const { page: p, socket } = page();
    socket.receive(roster([['p2', 'Theo', 1], ['p1', 'Mara', 2], ['p3', 'Ivo', 0]]));
    expect(options().map(o => [o.value, o.text()])).toEqual([['', 'Everyone'], ['p1', 'Mara'], ['p2', 'Theo']]);
    body.querySelector('select')!.value = 'p2';
    await type(p, 'Psst');
    expect(socket.sent.at(-1)).toMatchObject({ type: 'dmChat', text: 'Psst', toId: 'p2' });
    socket.receive(roster([['p1', 'Mara', 1], ['p2', 'Theo', 0]]));
    expect(options().map(o => [o.value, o.text(), o.disabled])).toEqual([['', 'Everyone', false], ['p1', 'Mara', false], ['p2', 'Theo (offline)', true]]);
    const sent = socket.sent.length;
    await type(p, 'Still there?');
    expect(socket.sent).toHaveLength(sent);
    expect(body.querySelector('.chat-status')!.text()).toBe('That player is offline. Choose a recipient before sending.');
  });

  it('shows live transfer stock on shared cards without Grab buttons and re-reads it on cardStock', async () => {
    const { socket } = page();
    const offer = (id: number, actorId: string) => chat(id, { sharedCard: { category: 'item', item: { name: 'Rope', type: 'gear', qty: 1 },
      cardId: `card-${id}`, actorId, actorName: actorId || 'Gamemaster', available: 3, offerQuantity: 3 } as never });
    socket.receive({ type: 'dmHistory', messages: [offer(1, 'hero'), offer(2, '')] });
    await settle();
    const fetch = vi.mocked(globalThis.fetch);
    expect(fetch.mock.calls.map(call => call[0])).toEqual(['/api/chat-cards/card-1', '/api/chat-cards/card-2']);
    expect(cardOf(1)!.querySelector('.shared-qty-n')!.text()).toBe('1');
    expect(cardOf(1)!.buttons('Grab')).toEqual([]);
    expect(cardOf(1)!.buttons('Grab all')).toEqual([]);
    fetch.mockClear();
    socket.receive({ type: 'cardStock', actorId: '' });
    await settle();
    expect(fetch.mock.calls.map(call => call[0])).toEqual(['/api/chat-cards/card-2']);
  });

  it('moves a transfer offer into the party inventory with "To party", its only button', async () => {
    const { page: dm, socket } = page();
    const offer = (id: number, actorId: string) => chat(id, { sharedCard: { category: 'item', item: { name: 'Rope', type: 'gear', qty: 1 },
      cardId: `card-${id}`, actorId, actorName: actorId, available: 1, offerQuantity: 1 } as never });
    socket.receive({ type: 'dmHistory', messages: [offer(1, 'hero'), offer(2, 'party-inventory')] });
    await settle();
    expect(cardOf(1)!.querySelector('.shared-stock')!.buttons().map(button => button.text())).toEqual([sharedText('party.toParty')]);
    expect(cardOf(2)!.querySelector('.shared-stock')).toBeNull();
    const fetch = vi.mocked(globalThis.fetch);
    fetch.mockClear();
    await cardOf(1)!.buttons(sharedText('party.toParty'))[0].click();
    await settle();
    expect(fetch.mock.calls[0][0]).toBe('/api/chat-cards/card-1/to-party');
    expect(JSON.parse((fetch.mock.calls[0][1] as RequestInit).body as string)).toEqual({ quantity: 1 });
    expect(fetch.mock.calls[1][0]).toBe('/api/chat-cards/card-1');
    expect((dm.element as unknown as FakeElement).querySelector('.chat-status')!.text()).toBe(sharedText('party.put', { quantity: 1, item: 'Rope' }));
  });

  it('shows party inventory moves as party cards, the DM moves spoken by the Gamemaster', async () => {
    const { socket } = page();
    socket.receive({ type: 'dmHistory', messages: [
      chat(1, { fromId: 'dm', from: 'DM', text: 'fallback', partyEvent: { direction: 'put', category: 'weapon', quantity: 1,
        item: { name: 'Broadsword', slot: 'Primary', damageType: 'phys', trait: 'Agility', range: 'Melee', damage: 'd8', hands: 1, tier: 2 } } }),
      chat(2, { text: 'fallback', partyEvent: { direction: 'take', category: 'gold', quantity: 15 } })] });
    await settle();
    const put = cardOf(1)!;
    expect(put.classList.contains('party-report')).toBe(true);
    expect(put.querySelector('.message-sender')!.text()).toBe(sharedText('chat.gmName'));
    expect(put.querySelector('.party-pair')!.text()).toBe(`${sharedText('chat.gmName')}→${sharedText('party.event.party')}`);
    expect(put.querySelector('.party-item .item-name')!.text()).toContain('Broadsword');
    expect(cardOf(2)!.querySelector('.party-pair')!.text()).toBe(`${sharedText('party.event.party')}→Mara`);
    expect(cards().some(card => card.text().includes('fallback'))).toBe(false);
  });

  it('gates player-only controls off: no roll buttons, drag and drop, chatActions reports or Gamemaster recipient', async () => {
    const { socket } = page();
    socket.receive({ type: 'dmHistory', messages: [
      roll(1, { kind: 'duality', expression: '2d12+1', rolls: [8, 3], total: 12, fromId: 'p1', from: 'Mara', actorId: 'a1' }),
      chat(2, { reactionPrompt: { trait: 'Agility' }, fromId: 'dm', text: 'Agility Reaction' }),
    ] });
    await settle();
    expect(body.querySelectorAll('.roll-actions')).toEqual([]);
    expect(cards().flatMap(card => card.buttons()).map(button => button.ariaLabel)).toEqual(['Delete for everyone', 'Delete for everyone']);
    expect(socket.sent.filter(message => message.type === 'chatActions')).toEqual([]);
    const section = body.querySelector('.chat-section')!;
    expect(['dragover', 'drop'].map(name => section.listeners.get(name)?.length ?? 0)).toEqual([0, 0]);
    socket.receive(roster([['p1', 'Mara', 1]]));
    expect(options().map(o => o.text())).toEqual(['Everyone', 'Mara']);
  });

  it('tracks unread for the host: live messages while hidden, cleared by markRead and setVisible', () => {
    const host = { unreadChanged: vi.fn() };
    const { page: p, socket } = page(host);
    const listener = vi.fn();
    p.api.onUnreadChanged(listener);
    p.api.setVisible(false);
    socket.receive({ type: 'dmHistory', messages: [chat(1)] });
    expect(p.api.isUnread()).toBe(false);
    socket.receive(roll(2));
    expect(host.unreadChanged).toHaveBeenLastCalledWith(true);
    expect(listener).toHaveBeenLastCalledWith(true);
    p.api.markRead();
    expect(host.unreadChanged).toHaveBeenLastCalledWith(false);
    socket.receive(chat(3));
    expect(p.api.isUnread()).toBe(true);
    p.api.setVisible(true);
    expect(p.api.isUnread()).toBe(false);
    socket.receive(chat(4));
    expect(p.api.isUnread()).toBe(false);
    expect(host.unreadChanged).toHaveBeenCalledTimes(4);
  });

  it('reconnects after a lost connection and stops with a clear state when kicked', async () => {
    vi.useFakeTimers();
    const { page: p, socket } = page();
    const state = p.state as unknown as FakeElement;
    socket.receive({ type: 'dmHistory', messages: [chat(1)] });
    socket.drop();
    expect(state.text()).toBe('Connection lost. Reconnecting...');
    expect(state.classList.contains('hidden')).toBe(false);
    expect(input(p).disabled).toBe(true);
    await type(p, 'Hello');
    expect(body.querySelector('.chat-status')!.text()).toBe('Not connected. Your message was not sent.');
    vi.advanceTimersByTime(600);
    expect(sockets).toHaveLength(2);
    sockets[1].open();
    expect(state.classList.contains('hidden')).toBe(true);
    expect(input(p).disabled).toBe(false);
    sockets[1].receive({ type: 'dmHistory', messages: [chat(1), chat(2)] });
    expect(cards()).toHaveLength(2);

    sockets[1].receive({ type: 'kicked', reason: 'Session ended' });
    expect(cards()).toEqual([]);
    expect(state.text()).toBe('Session ended. The chat returns when you host again.');
    expect(input(p).disabled).toBe(true);
    expect(sockets[1].closed).toBe(true);
    sockets[1].drop(1001);
    vi.advanceTimersByTime(60_000);
    expect(sockets).toHaveLength(2);
  });

  it('treats a refused grant as expired and a missing grant as not hosting', () => {
    vi.useFakeTimers();
    const { page: p, socket } = page();
    socket.drop(1008);
    expect((p.state as unknown as FakeElement).text()).toContain('expired');
    vi.advanceTimersByTime(60_000);
    expect(sockets).toHaveLength(1);
    sockets = [];
    body.replaceChildren();
    const { page: idle } = page(undefined, '');
    expect(sockets).toEqual([]);
    expect((idle.state as unknown as FakeElement).text()).toBe('Not hosting. The chat appears when you host an Online Play session.');
  });

  it('keeps following when a closing dialog gives focus back to a card button far up the log', async () => {
    const frames: Array<() => void> = [];
    vi.stubGlobal('requestAnimationFrame', (frame: () => void) => frames.push(frame));
    const panel = new ChatPanel({ renderCard: e => renderLogEntry(e, 'dm'), submit: () => {}, placeholder: '', fixedRecipients: [] });
    const log = panel.logEl as unknown as FakeElement & { scrollHeight: number };
    log.clientHeight = 200;
    log.scrollHeight = 1000;
    panel.replace([{ kind: 'chat', m: chat(1) }]);
    expect(log.scrollTop).toBe(1000);
    // The browser scrolls the focused button into view; its scroll event alone would stop following.
    await log.dispatch('focusin');
    log.scrollTop = 100;
    await log.dispatch('scroll');
    expect(panel.followChat).toBe(false);
    for (const frame of frames.splice(0)) frame();
    expect(panel.followChat).toBe(true);
    expect(log.scrollTop).toBe(1000);
    // A reader who scrolled up stays where they are.
    log.scrollTop = 300;
    await log.dispatch('scroll');
    await log.dispatch('focusin');
    expect(frames).toEqual([]);
    expect(log.scrollTop).toBe(300);
  });

  it('brings back the last sent text on Arrow Up in an empty input, keeping a draft', async () => {
    const sent: string[] = [];
    const panel = new ChatPanel({ renderCard: e => renderLogEntry(e, 'dm'), submit: text => { sent.push(text); }, placeholder: '', fixedRecipients: [] });
    const input = panel.input as unknown as FakeElement & { selectionStart: number };
    await input.dispatch('keydown', { key: 'ArrowUp' });
    expect(input.value).toBe('');
    input.value = '  /r 2d6+1 ';
    await input.dispatch('keydown', { key: 'Enter' });
    expect(sent).toEqual(['/r 2d6+1']);
    input.value = '';
    await input.dispatch('keydown', { key: 'ArrowUp' });
    expect(input.value).toBe('/r 2d6+1');
    expect(input.selectionStart).toBe(8);
    input.value = 'draft';
    await input.dispatch('keydown', { key: 'ArrowUp' });
    expect(input.value).toBe('draft');
  });

  it('follows new messages only at the bottom and offers Jump to latest', () => {
    const panel = new ChatPanel({ renderCard: e => renderLogEntry(e, 'dm'), submit: () => {}, placeholder: '', fixedRecipients: [] });
    const log = panel.logEl as unknown as FakeElement & { scrollHeight: number };
    log.clientHeight = 200;
    log.scrollHeight = 1000;
    panel.replace([{ kind: 'chat', m: chat(1) }]);
    expect(log.scrollTop).toBe(1000);
    log.scrollTop = 300;
    void log.dispatch('scroll');
    expect(panel.followChat).toBe(false);
    const latest = panel.latestButton as unknown as FakeElement;
    expect(latest.classList.contains('hidden')).toBe(false);
    log.scrollHeight = 1200;
    panel.add({ kind: 'chat', m: chat(2) });
    expect(log.scrollTop).toBe(300);
    void latest.click();
    expect(log.scrollTop).toBe(1200);
    expect(latest.classList.contains('hidden')).toBe(true);
    panel.add({ kind: 'chat', m: chat(3) });
    log.scrollHeight = 1400;
    panel.add({ kind: 'chat', m: chat(4) });
    expect(log.scrollTop).toBe(1400);
  });

  it('shows source previews through the DM app beside the chat instead of inside the 320 px page', async () => {
    const shown: Array<Record<string, unknown>> = [];
    const hidden: boolean[] = [];
    const { socket } = page({ showPreview: json => shown.push(JSON.parse(json)), hidePreview: immediate => hidden.push(immediate) });
    socket.receive({ type: 'dmHistory', messages: [chat(1, { rollSource: { name: 'Rally', source: 'Bard', text: 'Rally your **allies**.' } })] });
    const row = cardOf(1)!.querySelector('.has-source-preview')!;
    expect(row.querySelector('.roll-source-preview')).toBeNull();
    expect(body.querySelector('.roll-source-preview')).toBeNull();
    row.getBoundingClientRect = () => ({ top: 300, bottom: 330, left: 20, right: 300, width: 280, height: 30 });
    await row.dispatch('mouseenter');
    expect(shown).toEqual([{ source: 'Bard', name: 'Rally', text: 'Rally your **allies**.', left: 20, top: 300, right: 300, bottom: 330, focus: false }]);
    await row.dispatch('mouseleave');
    expect(hidden).toEqual([false]);
    await row.dispatch('focus');
    expect(shown.at(-1)).toMatchObject({ name: 'Rally', focus: true });
    for (const handler of row.listeners.get('keydown') ?? []) await handler({ key: '', keyCode: 27 } as never);
    await row.dispatch('mousedown');
    expect(hidden).toEqual([false, true, true]);
  });

  it('sends on Enter from the JavaFX WebView, whose key events have an empty key and only a key code', async () => {
    const { page: p, socket } = page();
    input(p).value = 'Hello from the WebView';
    for (const handler of input(p).listeners.get('keydown') ?? []) await handler({ key: '', keyCode: 13 } as never);
    expect(socket.sent.at(-1)).toMatchObject({ type: 'dmChat', text: 'Hello from the WebView' });
    const count = socket.sent.length;
    for (const handler of input(p).listeners.get('keydown') ?? []) await handler({ key: '', keyCode: 65 } as never);
    for (const handler of input(p).listeners.get('keydown') ?? []) await handler({ key: 'a', keyCode: 13 } as never);
    expect(socket.sent.length).toBe(count);
  });

  it('starts from the URL: strips the grant from the hash, exposes window.dmChat and reads stock with the bearer', async () => {
    const replaceState = vi.fn();
    vi.stubGlobal('history', { replaceState });
    const created: FakeSocket[] = [];
    vi.stubGlobal('WebSocket', class extends FakeSocket { constructor(url: string) { super(url); created.push(this); } });
    const dispatched: string[] = [];
    (window as unknown as { dispatchEvent: (event: Event) => boolean }).dispatchEvent = event => {
      // The DM app waits for this event when the page's code arrives after the load event.
      expect((window as unknown as { dmChat?: unknown }).dmChat).toBeDefined();
      dispatched.push(event.type);
      return true;
    };
    const root = new FakeElement('div');
    startDmChat(root as unknown as HTMLElement);
    expect(dispatched).toEqual(['dmchatready']);
    expect(replaceState).toHaveBeenCalledWith(null, '', '/?dm-chat=1');
    // The page connects once the shared texts are loaded (installed by the test setup here).
    await settle();
    expect(created[0].url).toBe('ws://127.0.0.1:7080/ws?dm-chat=grant-token');
    const api = (window as unknown as { dmChat: Record<string, unknown> }).dmChat;
    expect(Object.keys(api).sort()).toEqual(['closeBreakdown', 'focusInput', 'isUnread', 'markRead', 'onSecretRollChanged', 'onUnreadChanged', 'secretRoll', 'setSecretRoll', 'setVisible']);
    created[0].open();
    created[0].receive({ type: 'dmHistory', messages: [chat(1, { sharedCard: { category: 'gold', item: { name: 'Gold', amount: 5 },
      cardId: 'gold-1', actorId: '', actorName: 'Gamemaster', available: 5, offerQuantity: 5 } as never })] });
    await settle();
    const [url, init] = vi.mocked(globalThis.fetch).mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/chat-cards/gold-1');
    expect(init.credentials).toBe('omit');
    expect(new Headers(init.headers).get('Authorization')).toBe('Bearer grant-token');
  });
});
