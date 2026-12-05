import { afterEach, expect, it, vi } from 'vitest';
import { SheetHost } from './sheet-host';
import { startSession } from '../core/session';
import { cachedInventoryRarity, invalidateCompendium } from '../daggerheart/compendium';
import { emptyCharacter, type CharacterSheet } from '../daggerheart/data';
import { sharedText } from '../daggerheart/text-catalog';

/** A sheet host over the given loaded sheets. */
function sheetHost(handles: Map<string, object>, toast: (text: string) => void): SheetHost {
  return Object.assign(Object.create(SheetHost.prototype) as SheetHost, { handles, app: { toast } });
}

afterEach(() => { startSession(); invalidateCompendium(); vi.unstubAllGlobals(); });

it('loads rarity metadata for inventory without saving presentation data', async () => {
  const fetch = vi.fn(async (url: string) => new Response(JSON.stringify(url === '/api/compendium'
    ? { categories: [{ category: 'items' }] }
    : { category: 'items', entries: [{ id: 'relic', name: 'Relic', rarity: 'Rare' }] })));
  vi.stubGlobal('fetch', fetch);
  const character = emptyCharacter('Collector');
  character.inventory = [{ name: 'Relic', type: 'gear', qty: 1 }] as CharacterSheet['inventory'];
  const bus = { notify: vi.fn() };
  const save = vi.fn();
  const toast = vi.fn();
  const sheets = sheetHost(new Map([['actor', { character, bus, save }]]), toast);
  sheets.ensureInventoryRarities(character);
  const serialized = JSON.stringify(character.inventory);
  await vi.waitFor(() => expect(cachedInventoryRarity(character.inventory[0])).toBe('Rare'));
  expect(bus.notify).toHaveBeenCalledWith(false);
  expect(JSON.stringify(character.inventory)).toBe(serialized);
  expect(save).not.toHaveBeenCalled();
  expect(toast).not.toHaveBeenCalled();

  sheets.ensureInventoryRarities(character);
  expect(fetch.mock.calls.filter(([url]) => url.endsWith('/items'))).toHaveLength(1);
});

it('reports a failed inventory rarity refresh instead of hiding the error', async () => {
  vi.stubGlobal('fetch', vi.fn(async () => new Response('', { status: 503 })));
  const character = emptyCharacter('Collector');
  character.inventory = [{ name: 'Relic', type: 'gear', qty: 1 }] as CharacterSheet['inventory'];
  const toast = vi.fn();
  const sheets = sheetHost(new Map([['actor', { character, bus: { notify: vi.fn() } }]]), toast);
  sheets.ensureInventoryRarities(character);
  await vi.waitFor(() => expect(toast).toHaveBeenCalledWith(
    sharedText('sheet.error.rarity', { problem: 'Compendium unavailable (503)' })));
});

it('repaints available rarities even when another category fails', async () => {
  vi.stubGlobal('fetch', vi.fn(async (url: string) => {
    if (url === '/api/compendium') return new Response(JSON.stringify({
      categories: [{ category: 'items', label: 'Items' }, { category: 'consumables', label: 'Consumables' }],
    }));
    if (url.endsWith('/consumables')) return new Response('', { status: 503 });
    return new Response(JSON.stringify({ entries: [{ id: 'relic', name: 'Relic', rarity: 'Rare' }] }));
  }));
  const character = emptyCharacter('Collector');
  character.inventory = [
    { name: 'Relic', type: 'gear', qty: 1 }, { name: 'Potion', type: 'consumable', qty: 1 },
  ] as CharacterSheet['inventory'];
  const bus = { notify: vi.fn() };
  const toast = vi.fn();
  const sheets = sheetHost(new Map([['actor', { character, bus }]]), toast);
  sheets.ensureInventoryRarities(character);
  await vi.waitFor(() => expect(toast).toHaveBeenCalledWith(
    sharedText('sheet.error.rarity', { problem: 'Consumables: Compendium unavailable (503)' })));
  expect(cachedInventoryRarity(character.inventory[0])).toBe('Rare');
  expect(bus.notify).toHaveBeenCalledWith(false);
});
