// Card tokens stay on their card. v1 showed a domain card's or an inventory item's resources on that card (the card's token
// field, the item's row) and left them out of the sheet header (`cardResourceIds`); only class, subclass, heritage, equipment and
// effect resources reached the header. The v2 header follows the same placement (`headerResources`).
import { afterEach, describe, expect, it, vi } from 'vitest';
import { liveCatalogText } from '../catalog-fixtures';
import { convertV1Catalog } from '../automation-v2/convert-v1';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import { sourcePoolKey } from '../automation-v2/runtime';
import type { Category } from '../automation-v2/schema';
import { headerResources, resourceViews } from '../automation-v2/surfaces';
import { FakeElement, installFakeDom, settle } from '../automation-v2/test-dom';
import { syncAutomationState } from './automation-state';
import { cardFrom, type CompendiumFile } from './compendium';
import { emptyCharacter, type CharacterSheet } from './data';
import type { Automation } from './engine';
import { favoriteKey } from './quick-access';
import { renderSheetView, SheetBus } from './view';

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

const live = (file: string): CompendiumFile => JSON.parse(liveCatalogText(file));
const card = (c: CharacterSheet, id: string) => {
  const found = live('domain-cards').entries.find(item => item.id === id);
  if (!found) throw new Error(`Missing ${id}`);
  return cardFrom(found, c);
};
function liveFeature(file: string, name: string): Automation {
  const visit = (value: unknown): Automation | undefined => {
    if (Array.isArray(value)) for (const item of value) { const found = visit(item); if (found) return found; }
    if (value && typeof value === 'object' && !Array.isArray(value)) {
      const object = value as Record<string, unknown>;
      if (object.name === name && object.automation) return object.automation as Automation;
      for (const item of Object.values(object)) { const found = visit(item); if (found) return found; }
    }
    return undefined;
  };
  const found = visit(JSON.parse(liveCatalogText(file)));
  if (!found) throw new Error(`Missing ${name}`);
  return found;
}

function hero(): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = 4;
  return c;
}

async function rendered(c: CharacterSheet) {
  expect(syncAutomationState(c)).toBeUndefined();
  let quick: FakeElement | null = null;
  const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: () => true, onV2Commit: async () => true,
    quickAccessVisible: () => true, onQuickAccess: node => { quick = node as unknown as FakeElement | null; } }) as unknown as FakeElement;
  await settle();
  const header = () => root.querySelectorAll('div.ident-right div.vital div.lbl').filter(node => !node.closest('div.v2-header-resources')?.hidden)
    .map(node => node.text());
  return { root, header, quick: () => quick };
}

const inputs = (node: FakeElement | null | undefined) => (node?.querySelectorAll('input') ?? []).map(input => input.getAttribute('aria-label'));

describe('card token placement (live v2 catalogs)', () => {
  it('shows Twilight Toll, Spellcharge and Zone of Protection tokens on their cards, not in the header, and keeps Favor there', async () => {
    installFakeDom();
    const c = hero();
    c.traits.find(trait => trait.name === 'Instinct')!.spellcast = true;
    c.loadout = [card(c, 'twilight-toll'), card(c, 'spellcharge'), card(c, 'zone-of-protection')];
    c.features = [{ source: 'Class', name: 'Favor', text: '', automation: liveFeature('classes', 'Favor') }];
    c.quickAccessFavorites = c.loadout.map(d => favoriteKey('domain', d));
    c.resources = { protection: 4 };
    const ui = await rendered(c);
    const header = ui.header();
    expect(header).toContain('Favor');
    for (const label of ['Twilight Toll tokens', 'Spellcharge', 'Protection']) expect(header).not.toContain(label);

    // The quick-access card of each: its tokens on the card.
    const quick = ui.quick()!;
    expect(quick).not.toBeNull();
    await settle();
    const quickCard = (name: string) => quick.querySelectorAll('*').find(node => node.classList.contains('quick-entry') && node.text().includes(name))
      ?? quick.querySelectorAll('*').filter(node => node.text().includes(name) && node.querySelector('input')).at(-1);
    expect(inputs(quickCard('Twilight Toll'))).toContain('Twilight Toll tokens');
    expect(inputs(quickCard('Spellcharge'))).toContain('Spellcharge');

    // The Domain Cards page: each card holds its own field; Zone of Protection shows its die (7 - steps), read-only.
    await ui.root.buttons('Domain Cards')[0].click();
    await settle();
    const cards = ui.root.querySelectorAll('div.dcard');
    const of = (name: string) => cards.find(node => node.querySelector('span.nm')?.text() === name)!;
    expect(inputs(of('Twilight Toll'))).toEqual(['Twilight Toll tokens']);
    expect(inputs(of('Spellcharge'))).toEqual(['Spellcharge']);
    const zone = of('Zone of Protection').querySelectorAll('input').filter(input => input.getAttribute('aria-label') === 'Protection');
    expect(zone).toHaveLength(1);
    expect(zone[0]).toMatchObject({ value: '3', readOnly: true });
    expect(ui.header()).not.toContain('Protection');
  });
});

describe('a joined Zone of Protection (v1 witch-linked resources stayed out of the header)', () => {
  it('keeps the caster\'s Protection value on the holder\'s effect, out of the header', async () => {
    const zone = (liveFeature('domain-cards', 'Zone of Protection') as unknown as { rules: Array<{ id: string; steps: Array<{ type: string; effect?: Record<string, unknown> }> }> })
      .rules.find(rule => rule.id === 'trigger-activate-claim-join')!.steps.find(step => step.type === 'applyEffect')!.effect!;
    const c = hero();
    const { duration, ...definition } = structuredClone(zone);
    c.effects.push({ ...definition, id: 'zone-1', until: duration, source: 'Zone of Protection', sourceActorId: 'pc-1',
      sourceKey: 'claim:pc-1:card-1', params: {} } as never);
    c.resources = { [sourcePoolKey('pc-1', 'protection')]: 5 };
    expect(syncAutomationState(c)).toBeUndefined();
    const { sources } = sheetSources(c);
    const rows = await Promise.all(sources.map(async source => ({ source, resources: await resourceViews(sheetContext(c, { sources }), source) })));
    // The effect's own row shows the value (7 - 5 steps); the header does not.
    expect(rows.flatMap(row => row.resources).map(view => [view.label, view.shown])).toEqual([['Protection', 2]]);
    expect(headerResources(rows)).toEqual([]);
  });
});

describe('v1 and v2 header placement by source kind', () => {
  const V1: Automation = { resources: [{ id: 'charge', label: 'Charge', initial: 1, max: 3 }] };
  const converted = (category: Category): Automation => convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category,
    entries: [{ id: 'src', name: 'Src', automation: structuredClone(V1) }] }).entries[0].automation as unknown as Automation;
  const kinds: Array<{ kind: string; category: Category; header: boolean; add: (c: CharacterSheet, automation: Automation) => void }> = [
    { kind: 'class feature', category: 'classes', header: true, add: (c, automation) => { c.features.push({ source: 'Class', name: 'Src', text: '', automation }); } },
    { kind: 'subclass feature', category: 'classes', header: true, add: (c, automation) => { c.features.push({ source: 'Subclass', name: 'Src', text: '', automation }); } },
    { kind: 'ancestry feature', category: 'ancestries', header: true, add: (c, automation) => { c.heritage.push({ source: 'Ancestry', name: 'Src', text: '', automation }); } },
    { kind: 'community feature', category: 'communities', header: true, add: (c, automation) => { c.heritage.push({ source: 'Community', name: 'Src', text: '', automation }); } },
    { kind: 'domain card', category: 'domain-cards', header: false,
      add: (c, automation) => { c.loadout.push({ name: 'Src', domain: 'Arcana', level: 1, type: 'Ability', recall: 0, text: '', automation }); } },
    { kind: 'item', category: 'items', header: false, add: (c, automation) => { c.inventory.push({ name: 'Src', type: 'gear', qty: 1, automation }); } },
    { kind: 'consumable', category: 'consumables', header: false, add: (c, automation) => { c.inventory.push({ name: 'Src', type: 'consumable', qty: 1, automation }); } },
  ];

  it.each(kinds)('a $kind resource is in the header exactly when v1 put it there', async ({ category, header, add }) => {
    const placements: unknown[] = [];
    for (const version of [1, 2] as const) {
      installFakeDom();
      const c = hero();
      add(c, version === 1 ? structuredClone(V1) : converted(category));
      c.resources = { charge: 1 };
      const ui = await rendered(c);
      placements.push(ui.header().includes('Charge'));
    }
    expect(placements).toEqual([header, header]);
  });

  it('shows a domain card resource on that card in v1 and v2', async () => {
    const fields: unknown[] = [];
    for (const version of [1, 2] as const) {
      installFakeDom();
      const c = hero();
      kinds.find(item => item.kind === 'domain card')!.add(c, version === 1 ? structuredClone(V1) : converted('domain-cards'));
      c.resources = { charge: 2 };
      const ui = await rendered(c);
      await ui.root.buttons('Domain Cards')[0].click();
      await settle();
      fields.push(ui.root.querySelector('div.dcard')!.querySelectorAll('input').map(input => input.value));
    }
    expect(fields).toEqual([['2'], ['2']]);
  });
});
