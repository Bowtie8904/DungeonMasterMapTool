import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { FakeElement, installFakeDom, openDialog, settle } from '../test-support/fake-dom';
import { sharedText } from '../daggerheart/text-catalog';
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
    toast, chatVisible: () => true, showChat: () => {}, setUnread: () => {},
  };
  const chat = new PlayerChat(host);
  body.append(chat.element as unknown as FakeElement);
  const message: ChatMessage = { id: 1, ts: 1000, fromId: 'p1', from: 'Hero', text: '', sharedCard: { category: 'item',
    item: { name: 'Rope', type: 'gear', qty: 3 }, cardId: 'c1', actorId: 'hero', actorName: 'Hero', available: 3, offerQuantity: 3 } } as never;
  chat.add({ kind: 'chat', m: message });
  await settle();
  calls = [];
  const card = body.querySelectorAll('.shared-card')[0];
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
