import { DicePresetStore } from '../dice-presets/store';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { FakeElement, installFakeDom, openDialog, settle } from '../test-support/fake-dom';
import { sharedText } from '../daggerheart/text-catalog';
import { INVENTORY_DRAG, prepareInventoryDrag } from '../shared-cards';
import type { ChatMessage } from '../protocol';
import { Store } from '../store';
import { PlayerChat, type PlayerChatHost } from './player-chat';
import type { SheetHandle } from './sheet-host';

let body: FakeElement;
let calls: Array<{ url: string; body?: unknown }>;

beforeEach(() => {
  body = installFakeDom().body;
  calls = [];
  vi.stubGlobal('window', { setTimeout: (fn: () => void, ms: number) => setTimeout(fn, ms), clearTimeout: (id: number) => clearTimeout(id),
    addEventListener: () => {}, removeEventListener: () => {}, innerWidth: 1000, innerHeight: 800 });
  vi.stubGlobal('MutationObserver', class { observe(): void {} disconnect(): void {} });
  (FakeElement.prototype as unknown as { dispatchEvent(event: Event): boolean }).dispatchEvent = function (this: FakeElement, event: Event) {
    void this.dispatch(event.type);
    return true;
  };
  vi.stubGlobal('fetch', vi.fn(async (url: string, init: RequestInit = {}) => {
    calls.push({ url, body: init.body ? JSON.parse(init.body as string) : undefined });
    return { ok: true, status: 200, json: async () => (url.endsWith('/to-party') ? { transferred: true, quantity: 2 } : { available: 3 }) };
  }));
});
afterEach(() => vi.unstubAllGlobals());

function dropHost(handle: SheetHandle): PlayerChatHost {
  return {
    playerId: 'p1', store: new Store(),
    conn: { isOpen: true, sessionId: 's', chatActionReports: false, send: () => true },
    sheets: { handles: new Map([['hero', handle]]), ensureSheet: async () => handle },
    actors: { mine: [{ id: 'hero', name: 'Hero' } as never], active: () => undefined, enabled: () => [] },
    presets: new DicePresetStore(),
    toast: vi.fn(), chatVisible: () => true, showChat: () => {}, setUnread: () => {},
  };
}

async function dropOnChat(chat: PlayerChat, payload: Record<string, unknown>): Promise<void> {
  Object.assign(chat.panel.recipient, { selectedOptions: [] });
  const [drop] = (chat.element as unknown as FakeElement).listeners.get('drop')!;
  await drop({ preventDefault() {}, dataTransfer: { types: [INVENTORY_DRAG], getData: () => JSON.stringify(payload) } } as never);
  await settle();
}

it('offers a dropped sheet row for transfer, asking how many (all by default) like the transfer button', async () => {
  const handle = { character: {}, save: { flush: vi.fn(async () => {}) } } as unknown as SheetHandle;
  const chat = new PlayerChat(dropHost(handle));
  body.append(chat.element as unknown as FakeElement);
  const entry = { category: 'item', item: { name: 'Torch', type: 'gear', qty: 4 } };
  await dropOnChat(chat, { actorId: 'hero', entry, token: prepareInventoryDrag(async () => {}), available: 4 });
  const dialog = openDialog(body, 'Offer Torch')!;
  expect(dialog.querySelector('input.stepper-value')!.value).toBe('4');
  await dialog.querySelectorAll('button').find(button => button.ariaLabel.startsWith('Decrease'))!.click();
  await dialog.querySelector('form')!.dispatch('submit');
  await settle();
  expect(calls).toEqual([{ url: '/api/chat-cards', body: { actorId: 'hero', ...entry, offerQuantity: 3 } }]);
});

it('offers a single dropped unit without asking, and posts nothing when the offer is cancelled', async () => {
  const handle = { character: {}, save: { flush: vi.fn(async () => {}) } } as unknown as SheetHandle;
  const chat = new PlayerChat(dropHost(handle));
  body.append(chat.element as unknown as FakeElement);
  const sword = { category: 'weapon', item: { name: 'Sword' } };
  await dropOnChat(chat, { actorId: 'hero', entry: sword, token: prepareInventoryDrag(async () => {}), available: 1 });
  expect(openDialog(body)).toBeUndefined();
  expect(calls).toEqual([{ url: '/api/chat-cards', body: { actorId: 'hero', ...sword, offerQuantity: 1 } }]);
  calls = [];
  await dropOnChat(chat, { actorId: 'hero', entry: { category: 'gold', item: { name: 'Gold' } }, token: prepareInventoryDrag(async () => {}), available: 5 });
  await openDialog(body, 'Offer Gold')!.buttons('Cancel')[0].click();
  await settle();
  expect(calls).toEqual([]);
});

it('moves units of an own offer into the party, saving the source sheet before and reloading it after', async () => {
  const order: string[] = [];
  const handle = { character: {}, bus: { notify: vi.fn(() => order.push('notify')) },
    save: { flush: vi.fn(async () => { order.push('flush'); }), refresh: vi.fn(async () => { order.push('refresh'); }) } } as unknown as SheetHandle;
  const toast = vi.fn();
  const host: PlayerChatHost = {
    playerId: 'p1', store: new Store(),
    conn: { isOpen: true, sessionId: 's', chatActionReports: false, send: () => true },
    sheets: { handles: new Map([['hero', handle]]), ensureSheet: async () => handle },
    actors: { mine: [{ id: 'hero', name: 'Hero' } as never], active: () => undefined, enabled: () => [] },
    presets: new DicePresetStore(),
    toast, chatVisible: () => true, showChat: () => {}, setUnread: () => {},
  };
  const chat = new PlayerChat(host);
  body.append(chat.element as unknown as FakeElement);
  const message: ChatMessage = { id: 1, ts: 1000, fromId: 'p1', from: 'Hero', text: '', sharedCard: { category: 'item',
    item: { name: 'Rope', type: 'gear', qty: 3 }, cardId: 'c1', actorId: 'hero', actorName: 'Hero', available: 3, offerQuantity: 3 } } as never;
  chat.add({ kind: 'chat', m: message });
  await settle();
  calls = [];
  const card = body.querySelectorAll('.transfer-offer')[0];
  expect(card.querySelector('.shared-stock')!.buttons().map(button => button.text())).toEqual([sharedText('party.toParty'), sharedText('offer.cancel')]);
  void card.buttons(sharedText('party.toParty'))[0].click();
  await settle();
  const dialog = openDialog(body, sharedText('party.toPartyTitle', { item: 'Rope' }))!;
  await dialog.querySelectorAll('button').find(button => button.ariaLabel.startsWith('Increase'))!.click();
  await dialog.querySelector('form')!.dispatch('submit');
  await settle();
  expect(calls[0]).toEqual({ url: '/api/chat-cards/c1/to-party', body: { quantity: 2 } });
  expect(order).toEqual(['flush', 'refresh', 'notify']);
  expect(toast).toHaveBeenCalledWith(sharedText('party.put', { quantity: 2, item: 'Rope' }));
});
