import { afterEach, expect, it, vi } from 'vitest';
import { CompendiumPanel, type CompendiumHost } from './compendium';
import { sharedText } from './daggerheart/text-catalog';
import { installFakeDom, settle, type FakeElement } from './test-support/fake-dom';

const quantityPicker = vi.hoisted(() => vi.fn<(options: { max: number; start: number }) => Promise<number | null>>());
vi.mock('./shared-cards', async original => ({ ...await original<typeof import('./shared-cards')>(), pickQuantity: quantityPicker }));

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

const INDEX = [{ category: 'armor', label: 'Armor', count: 1 }, { category: 'weapons', label: 'Weapons', count: 1 },
  { category: 'items', label: 'Items', count: 1 }];
const file = (category: string, name: string) => ({ category, label: category, entries: [{ name, text: '' }] });
const respond = (body: unknown) => (body === null ? { ok: false, status: 500 } : { ok: true, status: 200, json: async () => body }) as unknown as Response;

/** A compendium whose category downloads wait until the test releases them. */
function deferredCompendium() {
  const waiting = new Map<string, (body: unknown) => void>();
  const request = vi.fn((url: string) => {
    if (url === '/api/compendium') return Promise.resolve(respond({ categories: INDEX }));
    return new Promise<Response>(resolve => { waiting.set(decodeURIComponent(url.split('/').pop()!), body => resolve(respond(body))); });
  });
  const host: CompendiumHost = { actors: () => [], request, add: () => null, toast: () => {}, link: async () => {} };
  /** Answers the category's download with one entry, or fails it without a name. */
  const release = async (category: string, name?: string) => { waiting.get(category)!(name ? file(category, name) : null); await settle(); };
  return { panel: new CompendiumPanel(host), request, release };
}

const panelElement = (panel: CompendiumPanel) => panel.element as unknown as FakeElement;
const tab = (panel: CompendiumPanel, label: string) => panelElement(panel).querySelectorAll('button.cmp-cat').find(b => b.text().startsWith(label))!;
const activeTab = (panel: CompendiumPanel) => panelElement(panel).querySelector('button.cmp-cat.active')?.text();
const rows = (panel: CompendiumPanel) => panelElement(panel).querySelectorAll('td.nm').map(cell => cell.text());

it('marks a clicked category at once, shows a loading note, and lets the last click win', async () => {
  installFakeDom();
  const { panel, release } = deferredCompendium();
  const opened = panel.open();
  await settle();
  await release('armor', 'Leather');
  await opened;
  expect(rows(panel)).toEqual(['Leather']);

  void tab(panel, 'Weapons').click();
  expect(activeTab(panel)).toMatch(/^Weapons/);
  expect(panelElement(panel).querySelector('.loading-note')?.text()).toBe(sharedText('compendium.loadingCategory', { category: 'Weapons' }));
  void tab(panel, 'Items').click();
  expect(activeTab(panel)).toMatch(/^Items/);
  await settle();

  await release('items', 'Rope');
  expect(rows(panel)).toEqual(['Rope']);
  // The earlier click's failed download arrives last: it neither shows its error nor replaces the table.
  await release('weapons');
  expect(activeTab(panel)).toMatch(/^Items/);
  expect(rows(panel)).toEqual(['Rope']);
  expect(panelElement(panel).querySelector('.error')).toBeNull();
  expect(panelElement(panel).querySelector('.loading-note')).toBeNull();
});

it('keeps the shown table during a background reload, without a loading note', async () => {
  installFakeDom();
  const { panel, release } = deferredCompendium();
  const opened = panel.open();
  await settle();
  await release('armor', 'Leather');
  await opened;

  const reloaded = panel.reload();
  await settle();
  expect(rows(panel)).toEqual(['Leather']);
  expect(panelElement(panel).querySelector('.loading-note')).toBeNull();
  await release('armor', 'Chain mail');
  await reloaded;
  expect(rows(panel)).toEqual(['Chain mail']);
});

it('gives the DM a transfer offer button that asks 1 to 99 units and posts the offer; players get none', async () => {
  installFakeDom();
  const request = vi.fn(async (url: string) => respond(url === '/api/compendium' ? { categories: INDEX } : file('armor', 'Leather')));
  const offer = vi.fn(async () => {});
  const toast = vi.fn();
  const base: CompendiumHost = { actors: () => [], request, add: () => null, toast, link: async () => {} };
  const player = new CompendiumPanel(base);
  await player.open();
  expect(panelElement(player).querySelector('.cmp-offer-icon')).toBeFalsy();

  const dm = new CompendiumPanel({ ...base, offer });
  await dm.open();
  const button = panelElement(dm).querySelector('.cmp-offer-icon')!;
  expect(button.getAttribute('aria-label') ?? button.getAttribute('title')).toBe(sharedText('compendium.offer.button', { item: 'Leather' }));
  quantityPicker.mockResolvedValueOnce(null);
  void button.click();
  await settle();
  expect(offer).not.toHaveBeenCalled();
  quantityPicker.mockResolvedValueOnce(7);
  void button.click();
  await settle();
  expect(quantityPicker).toHaveBeenLastCalledWith(expect.objectContaining({ max: 99, start: 1 }));
  expect(offer).toHaveBeenCalledWith('armor', expect.objectContaining({ name: 'Leather' }), 7);
  expect(toast).toHaveBeenLastCalledWith(sharedText('compendium.offer.done', { quantity: 7, item: 'Leather' }));
});
