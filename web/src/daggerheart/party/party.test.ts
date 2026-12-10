import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { installFakeDom, openDialog, settle, type FakeElement } from '../../test-support/fake-dom';
import { INVENTORY_DRAG, prepareInventoryDrag, renderSharedCard, type SharedCard } from '../../shared-cards';
import { CompendiumPanel } from '../../compendium';
import { emptyCharacter } from '../data';
import { renderSheetView } from '../view';
import { sharedText } from '../text-catalog';
import type { PartyState } from './api';
import { PartyModel } from './model';
import { acceptInventoryDrops, putDropped, takeEntry, type PartySheet, type PartyTransferHost } from './transfers';
import { renderPartyView } from './view';

type Handler = (url: string, init?: RequestInit) => { status?: number; body?: unknown } | undefined;
let body: FakeElement;
let route: Handler;
let calls: Array<{ url: string; method: string; body?: unknown; headers: Record<string, string> }>;

const respond = (status: number, value: unknown) => ({ ok: status >= 200 && status < 300, status, json: async () => value }) as unknown as Response;

beforeEach(() => {
  body = installFakeDom().body;
  calls = [];
  route = () => undefined;
  vi.stubGlobal('window', { setTimeout: (fn: () => void, ms: number) => setTimeout(fn, ms), clearTimeout: (id: number) => clearTimeout(id) });
  vi.stubGlobal('fetch', vi.fn(async (url: string, init: RequestInit = {}) => {
    calls.push({ url, method: init.method ?? 'GET', body: init.body ? JSON.parse(init.body as string) : undefined,
      headers: { ...init.headers as Record<string, string> } });
    const answer = route(url, init);
    return respond(answer?.status ?? 200, answer?.body ?? {});
  }));
});
afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

function party(extra: Partial<PartyState> = {}): PartyState {
  return {
    revision: 3, gold: 12,
    inventory: [
      { name: 'Rope', type: 'gear', qty: 3, custom: true, note: 'Fifty feet.' },
      { name: 'Potion', type: 'consumable', qty: 1, custom: true },
    ],
    carriedWeapons: [{ name: 'Party Sword', slot: 'Primary', trait: 'Strength', range: 'Melee', damage: 'd8', damageType: 'physical', hands: 1, tier: 1 } as never],
    carriedArmor: [{ name: 'Party Mail', score: 4, tier: 2, major: 7, severe: 15 } as never],
    ...extra,
  };
}

function view(dm: boolean, state = party()) {
  const model = new PartyModel(() => {});
  model.state = state;
  const share = vi.fn();
  const take = vi.fn();
  const root = renderPartyView(model, { dm, share, ...(dm ? {} : { take }) }) as unknown as FakeElement;
  body.append(root);
  return { model, root, share, take };
}

const labels = (node: FakeElement) => node.querySelectorAll('button').map(button => button.ariaLabel || button.text());

describe('party view', () => {
  it('shows the Loot rows without Usage, and equipment rows with tools, for players', async () => {
    const { root, take } = view(false);
    const [items, gear] = root.querySelectorAll('table');
    expect(items.className).toBe('t inventory-table loot-table');
    expect(items.querySelectorAll('thead th').map(th => th.text()))
      .toEqual([sharedText('sheet.loot.column.item'), sharedText('sheet.loot.column.quantity'), sharedText('sheet.loot.column.tools')]);
    expect(items.querySelectorAll('.usage-cell')).toEqual([]);
    const [potion, rope] = items.querySelectorAll('.loot-item');
    expect(rope.querySelector('.loot-description-toggle')).not.toBeNull();
    const description = rope.querySelector('.loot-description-row')!;
    expect(description.hidden).toBe(true);
    expect((description.querySelector('td') as unknown as { colSpan: number }).colSpan).toBe(3);
    await rope.querySelector('.loot-description-toggle')!.click();
    expect(description.hidden).toBe(false);
    expect(potion.querySelector('input.stepper-value')!.max).toBe('99');
    expect(labels(rope.querySelector('.inventory-row-tools')!))
      .toEqual(['Post Rope to chat', sharedText('party.take', { item: 'Rope' }), 'Delete Rope']);
    expect(root.querySelectorAll('.favorite-button')).toEqual([]);
    expect(root.buttons(sharedText('sheet.loot.use'))).toEqual([]);
    expect(root.buttons(sharedText('sheet.equip.equip'))).toEqual([]);
    expect(root.querySelectorAll('.loot-actions')).toEqual([]);
    expect(root.querySelectorAll('[draggable]').filter(node => node.draggable)).toEqual([]);

    expect(gear.className).toBe('t inventory-table equipment-table');
    const [sword, mail] = gear.querySelectorAll('tbody tr');
    expect(sword.text()).toContain('Party Sword');
    expect(labels(sword.querySelector('.inventory-controls')!))
      .toEqual(['Post Party Sword to chat', sharedText('party.take', { item: 'Party Sword' }), 'Delete Party Sword']);
    expect(mail.text()).toContain('Party Mail');
    expect(root.text()).toContain(sharedText('party.equipmentNote'));

    await rope.querySelector('.take-item')!.click();
    expect(take).toHaveBeenCalledWith({ category: 'item', item: expect.objectContaining({ name: 'Rope' }) });
    await root.querySelector('.goldbar .gold-transfer')!.click();
    expect(root.querySelector('.goldbar .gold-transfer')!.ariaLabel).toBe(sharedText('party.takeGold'));
    expect(take).toHaveBeenLastCalledWith({ category: 'gold', item: { name: sharedText('sheet.loot.gold') } });
  });

  it('offers entries for transfer in the DM view instead of taking them', () => {
    const { root } = view(true);
    const rope = root.querySelectorAll('table')[0].querySelectorAll('.loot-item')[1];
    expect(labels(rope.querySelector('.inventory-row-tools')!)).toEqual(['Post Rope to chat', 'Offer Rope for transfer', 'Delete Rope']);
    expect(root.querySelectorAll('.take-item')).toEqual([]);
    expect(root.querySelector('.goldbar .gold-transfer')!.ariaLabel).toBe('Offer gold for transfer');
  });

  it('shows the empty states', () => {
    const { root } = view(false, party({ inventory: [], carriedWeapons: [], carriedArmor: [] }));
    expect(root.querySelectorAll('table')).toEqual([]);
    expect(root.text()).toContain(sharedText('party.noItems'));
    expect(root.text()).toContain(sharedText('party.noEquipment'));
  });

  it('deletes an entry after the party confirmation', async () => {
    const { root, model } = view(false);
    const rope = root.querySelectorAll('table')[0].querySelectorAll('.loot-item')[1];
    void rope.querySelector('.delete-item')!.click();
    await settle();
    const dialog = openDialog(body, sharedText('party.deleteTitle'))!;
    expect(dialog.text()).toContain(sharedText('party.deleteText', { item: 'Rope' }));
    await dialog.buttons(sharedText('party.deleteButton'))[0].click();
    await settle();
    expect(model.state!.inventory.map(item => item.name)).toEqual(['Potion']);
  });
});

describe('party model', () => {
  it('saves the whole state with its revision after a pause', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    const model = new PartyModel(() => {});
    model.state = party();
    route = () => ({ body: { ...party(), gold: 20, revision: 4 } });
    model.state.gold = 20;
    model.changed();
    vi.advanceTimersByTime(300);
    model.changed();
    vi.advanceTimersByTime(499);
    expect(calls).toEqual([]);
    vi.advanceTimersByTime(1);
    await vi.waitFor(() => expect(model.state!.revision).toBe(4));
    expect(calls).toMatchObject([{ url: '/api/party-inventory', method: 'PUT', body: { revision: 3, gold: 20 } }]);
    expect(Object.keys(calls[0].body as object).sort()).toEqual(['carriedArmor', 'carriedWeapons', 'gold', 'inventory', 'revision']);
  });

  it('takes the host state of a stale save and says so', async () => {
    const toast = vi.fn();
    const model = new PartyModel(toast);
    model.state = party();
    route = () => ({ status: 409, body: { error: 'stale', party: party({ revision: 9, gold: 50 }) } });
    model.changed();
    await model.flush();
    expect(model.state).toMatchObject({ revision: 9, gold: 50 });
    expect(toast).toHaveBeenCalledWith(sharedText('party.error.stale'));
  });

  it('loads an announced newer revision only while nothing is pending', async () => {
    const model = new PartyModel(() => {});
    model.state = party();
    route = () => ({ body: party({ revision: 5, gold: 1 }) });
    model.revisionChanged(3);
    model.changed();
    model.revisionChanged(5);
    expect(calls).toEqual([]);
    model.dispose();
    const fresh = new PartyModel(() => {});
    fresh.state = party();
    fresh.revisionChanged(5);
    await vi.waitFor(() => expect(fresh.state!.revision).toBe(5));
    expect(calls).toMatchObject([{ url: '/api/party-inventory', method: 'GET' }]);
  });

  it('polls with the revision and keeps the state on 304', async () => {
    const model = new PartyModel(() => {});
    model.state = party();
    route = () => ({ status: 304 });
    await model.poll();
    expect(calls[0].headers['If-None-Match']).toBe('"3"');
    expect(model.state.revision).toBe(3);
  });
});

function transferHost(sheet: PartySheet): PartyTransferHost & { toast: ReturnType<typeof vi.fn> } {
  return { toast: vi.fn(), receivers: () => [{ id: 'a1', name: 'Ava' }], sheet: async () => sheet, loadedSheet: () => sheet };
}
const sheetHandle = () => ({ save: { flush: vi.fn(async () => {}), refresh: vi.fn(async () => {}) }, bus: { notify: vi.fn() } });

describe('party transfers', () => {
  it('takes the chosen quantity into the single active character', async () => {
    const model = new PartyModel(() => {});
    model.state = party();
    const sheet = sheetHandle();
    const host = transferHost(sheet);
    route = url => url.endsWith('/take') ? { body: { party: party({ revision: 4 }), quantity: 2 } } : undefined;
    const taking = takeEntry(model, host, { category: 'item', item: model.state.inventory[0] });
    await settle();
    const dialog = openDialog(body, sharedText('party.takeTitle', { item: 'Rope' }))!;
    expect(dialog.text()).toContain(sharedText('party.quantity', { max: 3 }));
    expect(dialog.querySelector('input.stepper-value')!.value).toBe('1');
    await dialog.querySelectorAll('button').find(button => button.ariaLabel.startsWith('Increase'))!.click();
    await dialog.querySelector('form')!.dispatch('submit');
    await taking;
    expect(sheet.save.flush).toHaveBeenCalled();
    expect(calls.at(-1)).toMatchObject({ url: '/api/party-inventory/take', method: 'POST',
      body: { actorId: 'a1', category: 'item', item: { name: 'Rope', qty: 3 }, quantity: 2 } });
    expect(sheet.save.refresh).toHaveBeenCalled();
    expect(sheet.bus.notify).toHaveBeenCalled();
    expect(model.state!.revision).toBe(4);
    expect(host.toast).toHaveBeenCalledWith(sharedText('party.taken', { quantity: 2, item: 'Rope', character: 'Ava' }));
  });

  it('refuses a take without a character', async () => {
    const model = new PartyModel(() => {});
    model.state = party();
    const host = { ...transferHost(sheetHandle()), receivers: () => [] };
    await expect(takeEntry(model, host, { category: 'item', item: model.state.inventory[1] })).rejects.toThrow(sharedText('party.error.noCharacter'));
  });

  it('puts a dropped sheet row into the party, all units by default', async () => {
    const model = new PartyModel(() => {});
    model.state = party();
    const sheet = sheetHandle();
    const host = transferHost(sheet);
    route = url => url.endsWith('/put') ? { body: { party: party({ revision: 6 }), quantity: 4 } } : undefined;
    const target = body;
    const drops: Array<Promise<void>> = [];
    acceptInventoryDrops(target as unknown as HTMLElement, drop => { const run = putDropped(model, host, drop); drops.push(run); return run; }, host.toast);
    const token = prepareInventoryDrag(async () => {});
    const entry = { category: 'item', item: { name: 'Torch', type: 'gear', qty: 4 } };
    const [drop] = target.listeners.get('drop')!;
    await drop({ preventDefault() {}, dataTransfer: { types: [INVENTORY_DRAG], getData: () => JSON.stringify({ actorId: 'a1', entry, token }) } } as never);
    await settle();
    const dialog = openDialog(body, sharedText('party.toPartyTitle', { item: 'Torch' }))!;
    expect(dialog.querySelector('input.stepper-value')!.value).toBe('4');
    expect(dialog.buttons(sharedText('party.putButton'))).toHaveLength(1);
    await dialog.querySelector('form')!.dispatch('submit');
    await drops[0];
    expect(calls.at(-1)).toMatchObject({ url: '/api/party-inventory/put', method: 'POST',
      body: { actorId: 'a1', category: 'item', item: { name: 'Torch' }, quantity: 4 } });
    expect(sheet.save.refresh).toHaveBeenCalled();
    expect(model.state!.revision).toBe(6);
    expect(host.toast).toHaveBeenCalledWith(sharedText('party.put', { quantity: 4, item: 'Torch' }));
  });
});

describe('To party on transfer cards', () => {
  const card = (actorId: string): SharedCard => ({ category: 'item', item: { name: 'Rope', type: 'gear', qty: 3 }, cardId: 'c1', actorId,
    actorName: 'Hero', available: 3, offerQuantity: 3 });

  it('asks the quantity and hands it to the handler after Grab and Grab all', async () => {
    const toParty = vi.fn(async () => {});
    const root = renderSharedCard(card('hero'), async () => {}, undefined, toParty) as unknown as FakeElement;
    body.append(root);
    expect(root.querySelector('.shared-stock')!.buttons().map(button => button.text())).toEqual(['Grab', 'Grab all', sharedText('party.toParty')]);
    const button = root.buttons(sharedText('party.toParty'))[0];
    expect(button.title).toBe(sharedText('party.toPartyHint'));
    void button.click();
    await settle();
    const dialog = openDialog(body, sharedText('party.toPartyTitle', { item: 'Rope' }))!;
    expect(dialog.buttons(sharedText('party.toParty'))).toHaveLength(1);
    await dialog.querySelector('form')!.dispatch('submit');
    await settle();
    expect(toParty).toHaveBeenCalledWith(expect.objectContaining({ cardId: 'c1' }), 1);
    expect(calls.at(-1)).toMatchObject({ url: '/api/chat-cards/c1', method: 'GET' });
  });

  it('is not offered on a party card or without a handler', () => {
    const party = renderSharedCard(card('party-inventory'), async () => {}, undefined, async () => {}) as unknown as FakeElement;
    expect(party.buttons(sharedText('party.toParty'))).toEqual([]);
    const plain = renderSharedCard(card('hero'), async () => {}) as unknown as FakeElement;
    expect(plain.buttons(sharedText('party.toParty'))).toEqual([]);
  });
});

describe('Cancel offer on transfer cards', () => {
  const card = (extra: Partial<SharedCard> = {}): SharedCard => ({ category: 'item', item: { name: 'Rope', type: 'gear', qty: 3 }, cardId: 'c1',
    actorId: 'hero', actorName: 'Hero', available: 3, offerQuantity: 3, ...extra } as SharedCard);

  it('replaces Grab and Grab all for the offerer and cancels at once', async () => {
    const cancel = vi.fn(async () => {});
    const root = renderSharedCard(card(), async () => {}, undefined, async () => {}, cancel) as unknown as FakeElement;
    body.append(root);
    expect(root.querySelector('.shared-stock')!.buttons().map(button => button.text()))
      .toEqual([sharedText('party.toParty'), sharedText('offer.cancel')]);
    route = () => ({ body: { available: 0, cancelled: true } });
    void root.buttons(sharedText('offer.cancel'))[0].click();
    await settle();
    expect(cancel).toHaveBeenCalledWith(expect.objectContaining({ cardId: 'c1' }));
    expect(root.querySelector('.shared-qty-label')!.text()).toBe(` ${sharedText('offer.cancelled')}`);
    expect(root.querySelector('.shared-stock')!.buttons().every(button => button.disabled)).toBe(true);
  });

  it('renders a cancelled offer with every button disabled', () => {
    const root = renderSharedCard(card({ cancelled: true, available: 0 }), async () => {}) as unknown as FakeElement;
    expect(root.querySelector('.shared-qty-label')!.text()).toBe(` ${sharedText('offer.cancelled')}`);
    expect(root.querySelector('.shared-stock')!.buttons().every(button => button.disabled)).toBe(true);
  });
});

describe('Taken list on transfer cards', () => {
  const card = (extra: Partial<SharedCard> = {}): SharedCard => ({ category: 'item', item: { name: 'Rope', type: 'gear', qty: 5 }, cardId: 'c1',
    actorId: 'hero', actorName: 'Hero', available: 5, offerQuantity: 5, ...extra } as SharedCard);
  const rows = (root: FakeElement) => root.querySelectorAll('.transfer-take').map(row => row.text());

  it('is a message of its own: banner, entry, stock and the taken list, no boxed card inside', () => {
    const root = renderSharedCard(card(), async () => {}) as unknown as FakeElement;
    expect(root.classList.contains('transfer-offer')).toBe(true);
    expect(root.querySelector('.shared-card')).toBeNull();
    expect(root.querySelector('.transfer-banner')!.text()).toBe(sharedText('offer.title'));
    expect(root.querySelector('.transfer-takes')!.classList.contains('hidden')).toBe(true);
  });

  it('lists one row per taker, the party with its name, and repaints from the stock with merged quantities', async () => {
    const root = renderSharedCard(card({ takes: [{ id: 'rook', name: 'Rook', quantity: 1 }] }), async () => {}) as unknown as FakeElement;
    body.append(root);
    expect(rows(root)).toEqual([`Rook${sharedText('offer.takenQuantity', { quantity: 1 })}`]);
    route = () => ({ body: { available: 1, takes: [{ id: 'rook', name: 'Rook', quantity: 3 }, { id: 'party-inventory', name: 'Party', quantity: 1 }] } });
    await root.dispatch('refresh-stock');
    await settle();
    expect(root.querySelector('.transfer-takes')!.classList.contains('hidden')).toBe(false);
    expect(rows(root)).toEqual([`Rook${sharedText('offer.takenQuantity', { quantity: 3 })}`,
      `${sharedText('party.title')}${sharedText('offer.takenQuantity', { quantity: 1 })}`]);
  });
});

describe('party choice in the DM compendium', () => {
  it('offers the party only for armor, weapons, items and consumables, always asking', async () => {
    const index = [{ category: 'items', label: 'Items', count: 1 }, { category: 'domain-cards', label: 'Domain cards', count: 1 }];
    const request = vi.fn(async (url: string) => respond(200, url === '/api/compendium' ? { categories: index }
      : { category: url.split('/').pop(), label: 'x', entries: [{ id: 'e1', name: 'Entry', text: '' }] }));
    const add = vi.fn(() => 'target');
    const panel = new CompendiumPanel({ request, add, toast: () => {}, link: async () => {},
      actors: () => [{ id: 'party-inventory', name: sharedText('party.title'), party: true }] });
    await panel.open();
    const element = panel.element as unknown as FakeElement;
    body.append(element);
    const addButton = () => element.querySelector('.cmp-add-icon');
    expect(addButton()).not.toBeNull();
    void addButton()!.click();
    await settle();
    const dialog = openDialog(body, 'Add Entry to')!;
    expect(dialog.querySelector('.choice-portrait svg')).not.toBeNull();
    await dialog.buttons('Add')[0].click();
    await settle();
    expect(add).toHaveBeenCalledWith('party-inventory', 'items', expect.objectContaining({ id: 'e1' }));
    await element.querySelectorAll('button.cmp-cat').find(button => button.text().startsWith('Domain cards'))!.click();
    await settle();
    expect(addButton()).toBeNull();
  });
});

describe('Loot page party button', () => {
  it('is shown only with the option', async () => {
    const render = (onOpenPartyInventory?: () => void) => {
      const c = emptyCharacter('Ava');
      c.mancer = { done: true };
      const root = renderSheetView({ character: c, onRoll: () => true, onShare: () => {}, ...(onOpenPartyInventory && { onOpenPartyInventory }) }) as unknown as FakeElement;
      return root;
    };
    const open = vi.fn();
    for (const [option, shown] of [[open, true], [undefined, false]] as const) {
      const root = render(option);
      await root.buttons(sharedText('sheet.tab.loot'))[0].click();
      expect(root.querySelector('.inventory-tools .open-party-inventory')).toBeNull();
      const button = root.querySelector('.gold-row button.open-party-inventory');
      expect(!!button).toBe(shown);
      if (button) {
        expect(button.title).toBe(sharedText('party.open'));
        expect(button.textContent).toContain(sharedText('party.title'));
        expect(button.classList.contains('inventory-action')).toBe(true);
        const row = root.querySelector('.gold-row')!.children as FakeElement[];
        expect(row.map(child => child.classList.contains('goldbar'))).toEqual([true, false]);
        await button.click();
        expect(open).toHaveBeenCalled();
      }
    }
  });
});
