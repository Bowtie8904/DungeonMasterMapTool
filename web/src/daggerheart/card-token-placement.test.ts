// Card tokens stay on their card. A domain card's or an inventory item's resources show on that card (the card's token field, the
// item's row) and stay out of the sheet header; only class, subclass, heritage, equipment and effect resources reach the header
// (`headerResources`).
import { afterEach, describe, expect, it, vi } from 'vitest';
import { testEntry } from '../test-support/test-catalogs';
import { sheetContext, sheetSources } from './automation/dispatch';
import { sourcePoolKey } from '../automation/runtime';
import type { Automation, Category } from '../automation/schema';
import { headerResources, resourceViews } from './automation/surfaces';
import { FakeElement, installFakeDom, settle } from '../test-support/fake-dom';
import { syncAutomationState } from './automation-state';
import { cardFrom } from './compendium';
import { emptyCharacter, type CharacterSheet } from './data';
import { favoriteKey } from './quick-access';
import { sharedText } from './text-catalog';
import { renderSheetView, SheetBus } from './view';

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

type ResourceStep = { type: string; id: string; label: string; pool: string; max: number };
type Rules = { rules: Array<{ id: string; steps: Array<{ type: string; effect?: Record<string, unknown> } & Partial<ResourceStep>> }> };
const TOKEN_CARD = testEntry('domain-cards', 'test-token-card');
const ZONE_CARD = testEntry('domain-cards', 'test-joined-zone-card');
/** The resource a card declares. */
const resourceOf = (entry: { automation?: Automation }) =>
  (entry.automation as unknown as Rules).rules.flatMap(rule => rule.steps).find(step => step.type === 'resource') as ResourceStep;
const TOKENS = resourceOf(TOKEN_CARD);
const WARD = resourceOf(ZONE_CARD);
/** The ward's shown value, as its `display` declares it: a die that shrinks as the value grows, 0 while the value is 0. */
const wardShown = (value: number) => (WARD.max + 1 - value) * Math.min(value, 1);

/** A source declaring one Charge resource (the same block for every category). */
const charge = (): Automation => ({ rules: [{ id: 'resources', trigger: { type: 'passive' },
  steps: [{ type: 'resource', id: 'charge', label: 'Charge', initial: 1, pool: 'charge', max: 3 }] }] }) as unknown as Automation;

function hero(): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = 4;
  return c;
}

async function rendered(c: CharacterSheet) {
  expect(syncAutomationState(c)).toBeUndefined();
  let quick: FakeElement | null = null;
  const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: () => true, onCommit: async () => true,
    quickAccessVisible: () => true, onQuickAccess: node => { quick = node as unknown as FakeElement | null; } }) as unknown as FakeElement;
  await settle();
  const header = () => root.querySelectorAll('div.ident-right div.vital div.lbl').filter(node => !node.closest('div.v2-header-resources')?.hidden)
    .map(node => node.text());
  return { root, header, quick: () => quick };
}

const inputs = (node: FakeElement | null | undefined) => (node?.querySelectorAll('input') ?? []).map(input => input.getAttribute('aria-label'));

describe('card token placement', () => {
  it('shows a card\'s tokens and its displayed value on the card, not in the header, and keeps a class resource there', async () => {
    installFakeDom();
    const c = hero();
    c.loadout = [cardFrom(TOKEN_CARD, c), cardFrom(ZONE_CARD, c)];
    c.features = [{ source: 'Class', name: 'Class Charge', text: '', automation: charge() }];
    c.quickAccessFavorites = c.loadout.map(d => favoriteKey('domain', d));
    c.resources = { [TOKENS.pool]: 2, [WARD.pool]: 2 };
    const ui = await rendered(c);
    const header = ui.header();
    expect(header).toContain('Charge');
    for (const label of [TOKENS.label, WARD.label]) expect(header).not.toContain(label);

    // The quick-access card: its tokens on the card.
    const quick = ui.quick()!;
    expect(quick).not.toBeNull();
    await settle();
    const quickCard = (name: string) => quick.querySelectorAll('*').find(node => node.classList.contains('quick-entry') && node.text().includes(name))
      ?? quick.querySelectorAll('*').filter(node => node.text().includes(name) && node.querySelector('input')).at(-1);
    expect(inputs(quickCard(TOKEN_CARD.name))).toContain(TOKENS.label);

    // The Domain Cards page: each card holds its own field; a resource with a `display` shows that value, read-only.
    await ui.root.buttons(sharedText('sheet.tab.cards'))[0].click();
    await settle();
    const cards = ui.root.querySelectorAll('div.dcard');
    const of = (name: string) => cards.find(node => node.querySelector('span.nm')?.text() === name)!;
    expect(inputs(of(TOKEN_CARD.name))).toEqual([TOKENS.label]);
    const ward = of(ZONE_CARD.name).querySelectorAll('input').filter(input => input.getAttribute('aria-label') === WARD.label);
    expect(ward).toHaveLength(1);
    expect(ward[0]).toMatchObject({ value: String(wardShown(2)), readOnly: true });
    expect(ui.header()).not.toContain(WARD.label);
  });
});

describe('a joined zone (linked resources stay out of the header)', () => {
  it('keeps the caster\'s value on the holder\'s effect, out of the header', async () => {
    const join = (ZONE_CARD.automation as unknown as Rules).rules.find(rule => rule.id === 'action-raise-claim-join')!
      .steps.find(step => step.type === 'applyEffect')!.effect!;
    const c = hero();
    const { duration, ...definition } = structuredClone(join);
    c.effects.push({ ...definition, id: 'zone-1', until: duration, source: ZONE_CARD.name, sourceActorId: 'pc-1',
      sourceKey: 'claim:pc-1:card-1', params: {} } as never);
    c.resources = { [sourcePoolKey('pc-1', WARD.pool)]: 3 };
    expect(syncAutomationState(c)).toBeUndefined();
    const { sources } = sheetSources(c);
    const rows = await Promise.all(sources.map(async source => ({ source, resources: await resourceViews(sheetContext(c, { sources }), source) })));
    // The effect's own row shows the displayed value; the header does not.
    expect(rows.flatMap(row => row.resources).map(view => [view.label, view.shown])).toEqual([[WARD.label, wardShown(3)]]);
    expect(headerResources(rows)).toEqual([]);
  });
});

describe('v2 header placement by source kind', () => {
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

  it.each(kinds)('a $kind resource is in the header exactly when its kind puts it there', async ({ header, add }) => {
    installFakeDom();
    const c = hero();
    add(c, charge());
    c.resources = { charge: 1 };
    const ui = await rendered(c);
    expect(ui.header().includes('Charge')).toBe(header);
  });

  it('shows a domain card resource on that card', async () => {
    installFakeDom();
    const c = hero();
    kinds.find(item => item.kind === 'domain card')!.add(c, charge());
    c.resources = { charge: 2 };
    const ui = await rendered(c);
    await ui.root.buttons(sharedText('sheet.tab.cards'))[0].click();
    await settle();
    expect(ui.root.querySelector('div.dcard')!.querySelectorAll('input').map(input => input.value)).toEqual(['2']);
  });
});
