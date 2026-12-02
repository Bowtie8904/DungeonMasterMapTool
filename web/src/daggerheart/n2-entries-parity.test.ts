// N2: entry-level v1/v2 parity of the maintained catalog entries whose last open field task N2 converted: shared pools
// and pool bindings (Venomancer's poison tokens), the scar and permanent-HP core tracks (Sun Tree Sap, Witherroot Ichor,
// Snakeskin Spirit), the gold core track (Gambler's Fallacy, Midas Scythe) and the roll-option selector identity
// (Signature Move), using the real catalog data on the real sheet.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { loadCatalogSources } from '../automation-v2/catalog';
import { convertV1Catalog } from '../automation-v2/convert-v1';
import type { Category } from '../automation-v2/schema';
import type { V2CommitRequest } from '../automation-v2/surfaces';
import { FakeElement, installFakeDom, openDialog, settle } from '../automation-v2/test-dom';
import { syncAutomationState } from './automation-state';
import { prepareBorrowedCard } from './copycat';
import { sheetSources } from '../automation-v2/dispatch';
import { emptyCharacter, type DomainCard, type Weapon } from './data';
import { availableRollTriggers, type Automation } from './engine';
import { rollMatches } from '../automation-v2/runtime';
import { renderSheetView, SheetBus, type RollRequest } from './view';

type Sheet = ReturnType<typeof emptyCharacter>;
type Version = 1 | 2;
interface Entry { id: string; name: string; automation?: Automation; features?: Array<{ name: string; text?: string; automation?: Automation }>;
  [key: string]: unknown }

function catalog(file: string): { entries: Entry[] } {
  return JSON.parse(readFileSync(fileURLToPath(new URL(`../../../dmmap-daggerheart/${file}`, import.meta.url)), 'utf8')) as { entries: Entry[] };
}
const entryOf = (file: string, id: string): Entry => {
  const entry = catalog(file).entries.find(item => item.id === id);
  if (!entry) throw new Error(`Missing ${id} in ${file}`);
  return entry;
};

function converted(automation: Automation, category: Category): Automation {
  return convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category,
    entries: [{ id: 'host', name: 'Host', automation }] }).entries[0].automation as unknown as Automation;
}
const pick = (automation: Automation | undefined, category: Category, version: Version) =>
  automation && (version === 1 ? structuredClone(automation) : converted(structuredClone(automation), category));

function baseSheet(): Sheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.level = 3;
  c.hope.on = 3; c.stress.on = 2; c.hope.slots = 6; c.hope.total = 6; c.stress.slots = 6;
  c.hp.slots = 6; c.hp.on = 1;
  c.proficiency.on = 2;
  c.traits.find(trait => trait.name === 'Strength')!.mod = 2;
  return c;
}

function render(c: Sheet) {
  const rolls: RollRequest[] = [];
  const logs: Array<[string, unknown]> = [];
  const commit = vi.fn(async (_request: V2CommitRequest) => true);
  const bus = new SheetBus();
  const root = renderSheetView({ character: c, bus, onRoll: request => { rolls.push(request); return true; },
    onLog: (text, source) => logs.push([text, source]), onV2Commit: commit, supportsRollMultipliers: () => true }) as unknown as FakeElement;
  return { root, rolls, logs, commit, bus };
}

const summary = (request: RollRequest | undefined) => request && { label: request.label, source: request.source, expression: request.expression,
  contributions: request.contributions?.map(part => [part.label, part.expression, part.notes]) };

type Ref = { track?: string; pool?: string; resource?: { track?: string; pool?: string } };
/** The value each named track or pool ends at: v1 mutates the sheet, v2 hands its operations to the host commit. */
function ends(c: Sheet, commit: ReturnType<typeof render>['commit'], version: Version, read: Record<string, (c: Sheet) => number>) {
  const out: Record<string, number> = {};
  if (version === 1) {
    for (const [name, get] of Object.entries(read)) out[name] = get(c);
    return out;
  }
  for (const [name, get] of Object.entries(read)) out[name] = get(c);
  for (const op of commit.mock.calls.flatMap(call => call[0].runs).flatMap(run => run.result.operations)) {
    const ref = op.resource as Ref | undefined;
    const target = ref?.resource?.track ?? ref?.resource?.pool ?? ref?.track ?? ref?.pool;
    if (target && target in read && typeof op.after === 'number') {
      // Permanently marking HP also marks that many HP; the operation carries only the track's own values (schema reference).
      if (target === 'permanentHp' && 'hp' in read && typeof op.before === 'number')
        out.hp = Math.min(c.hp.slots, out.hp + op.after - op.before);
      out[target] = op.after;
    }
    if (op.type === 'consumeItem' && 'qty' in read && typeof op.after === 'number') out.qty = op.after;
  }
  return out;
}

/** v1 rolls with Math.random and v2 with the platform CSPRNG: map one extreme onto both (face 1, or the top face of a d4/d6). */
function fixDice(high: boolean): () => void {
  const random = vi.spyOn(Math, 'random').mockReturnValue(high ? 0.999999 : 0);
  const crypto = vi.spyOn(globalThis.crypto, 'getRandomValues').mockImplementation(<T extends ArrayBufferView>(array: T) => {
    // 2147483651 is accepted by cryptoDie's rejection sampling and gives the top face of a d4 or d6.
    (array as unknown as Uint32Array).fill(high ? 2147483651 : 0);
    return array;
  });
  // Only these spies: vi.restoreAllMocks would also clear the recorded commit calls.
  return () => { random.mockRestore(); crypto.mockRestore(); };
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('N2 maintained entries convert completely', () => {
  it.each([
    ['classes.json', 'classes', 'assassin-poisoners-guild-mastery'],
    ['consumables.json', 'consumables', 'sun-tree-sap'],
    ['consumables.json', 'consumables', 'witherroot-ichor'],
    ['consumables.json', 'consumables', 'snakeskin-spirit'],
    ['consumables.json', 'consumables', 'gamblers-fallacy'],
    ['domain-cards.json', 'domain-cards', 'signature-move'],
    ['weapons.json', 'weapons', 'midas-scythe'],
  ])('%s %s %s', (file, category, id) => {
    const { legacy } = loadCatalogSources({ format: 'dmmap-daggerheart', version: 1, category, entries: [entryOf(file, id)] });
    expect(legacy).toEqual([]);
  });
});

/** Plays a consumable's single action button and records what the player observes. */
async function playConsumable(id: string, version: Version, setup: (c: Sheet) => void, amount?: string, high = false) {
  const { body } = installFakeDom();
  const entry = entryOf('consumables.json', id);
  const c = baseSheet();
  setup(c);
  c.inventory = [{ name: entry.name, type: 'consumable', qty: 2, automation: pick(entry.automation, 'consumables', version) }];
  expect(syncAutomationState(c)).toBeUndefined();
  const ui = render(c);
  await settle();
  await ui.root.buttons('Loot')[0].click();
  await settle();
  const label = (entry.automation!.actions![0] as { texts?: { button?: string }; label: string }).texts?.button ?? entry.automation!.actions![0].label;
  const button = ui.root.buttons().find(candidate => candidate.text().startsWith(label))!;
  const state = [button.text(), button.disabled, button.title];
  const restoreDice = fixDice(high);
  void button.click();
  await settle();
  let dialog: unknown;
  const open = openDialog(body);
  if (open) {
    const input = open.querySelector('input')!;
    dialog = { text: open.text(), input: [input.type, input.ariaLabel, input.min, input.max, input.value] };
    input.value = amount ?? '1';
    await open.querySelectorAll('button').find(candidate => candidate.className.includes('primary'))!.click();
    await settle();
  }
  restoreDice();
  return { state, dialog, rolls: ui.rolls.map(summary), logs: ui.logs.map(([text]) => text),
    ends: ends(c, ui.commit, version, { hp: s => s.hp.on, stress: s => s.stress.on, hope: s => s.hope.on, scars: s => s.scars ?? 0,
      permanentHp: s => s.permanentHp ?? 0, gold: s => s.gold, qty: s => s.inventory[0].qty }) };
}

describe('N2 scar and permanent-HP core tracks on consumables', () => {
  it.each([false, true])('plays Sun Tree Sap identically (top face %s)', async high => {
    const v1 = await playConsumable('sun-tree-sap', 1, c => { c.hp.on = 3; c.stress.on = 4; }, undefined, high);
    const v2 = await playConsumable('sun-tree-sap', 2, c => { c.hp.on = 3; c.stress.on = 4; }, undefined, high);
    expect(v2).toEqual(v1);
    expect(v1.ends).toMatchObject(high ? { hp: 1, scars: 0, qty: 1 } : { scars: 1, qty: 1 });
  });

  it('plays Witherroot Ichor identically: one permanent HP, also marked on the HP track', async () => {
    const v1 = await playConsumable('witherroot-ichor', 1, () => undefined);
    const v2 = await playConsumable('witherroot-ichor', 2, () => undefined);
    expect(v2).toEqual(v1);
    expect(v1.ends).toMatchObject({ permanentHp: 1, hp: 3, qty: 1 });
  });

  it('plays Snakeskin Spirit identically: heals one scar', async () => {
    const v1 = await playConsumable('snakeskin-spirit', 1, c => { c.scars = 2; c.hope.slots = 4; });
    const v2 = await playConsumable('snakeskin-spirit', 2, c => { c.scars = 2; c.hope.slots = 4; });
    expect(v2).toEqual(v1);
    expect(v1.ends).toMatchObject({ scars: 1, qty: 1 });
  });
});

describe('N2 gold core track', () => {
  it('plays Gambler\'s Fallacy identically: handfuls of gold fund the roll', async () => {
    const v1 = await playConsumable('gamblers-fallacy', 1, c => { c.gold = 47; }, '3');
    const v2 = await playConsumable('gamblers-fallacy', 2, c => { c.gold = 47; }, '3');
    expect(v2).toEqual(v1);
    expect(v1.rolls).toHaveLength(1);
    expect(v1.rolls[0]!.expression).toBe('3d20');
    expect(v1.ends).toMatchObject({ gold: 17, qty: 1 });
  });

  const SCYTHE = (): Weapon => {
    const entry = entryOf('weapons.json', 'midas-scythe');
    // The catalog weapon row as the sheet holds it (a two-handed Tier 4 magic scythe, 1d10+9 Knowledge, Melee).
    return { name: entry.name, slot: 'Primary', trait: 'Knowledge', range: 'Melee', damage: '1d10+9', damageType: 'magic', hands: 2, tier: 4 } as Weapon;
  };

  async function playScythe(version: Version, gold: number) {
    const { body } = installFakeDom();
    const entry = entryOf('weapons.json', 'midas-scythe');
    const c = baseSheet();
    c.gold = gold;
    const weapon = SCYTHE();
    c.activeWeapons = [{ ...weapon, automation: pick(entry.automation, 'weapons', version) }];
    expect(syncAutomationState(c)).toBeUndefined();
    const ui = render(c);
    await settle();
    expect(ui.bus.damage?.(weapon.name)).toBe(true);
    await settle();
    const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
    const row = dialog.querySelectorAll('div.dh-roll-option-row').find(node => node.text().includes('Greedy'))!;
    const rowText = row.text();
    const box = row.querySelector('input[type="checkbox"]')!;
    const boxState = [box.disabled, box.title];
    if (!box.disabled) await box.toggle(true);
    await settle();
    const send = dialog.buttons('Roll to chat')[0];
    const blocked = [send.disabled, send.disabled ? dialog.querySelector('div.error')?.text() : undefined];
    const restoreDice = fixDice(false);
    if (!send.disabled) { await send.click(); await settle(); }
    restoreDice();
    return { rowText, box: boxState, blocked, request: summary(ui.rolls[0]),
      ends: ends(c, ui.commit, version, { gold: s => s.gold }) };
  }

  it('plays Midas Scythe\'s Greedy option identically: 10 gold for +1 Proficiency', async () => {
    const v1 = await playScythe(1, 25);
    const v2 = await playScythe(2, 25);
    expect(v2).toEqual(v1);
    expect(v1.ends).toEqual({ gold: 15 });
  });

  it('blocks Greedy identically without 10 gold', async () => {
    const v1 = await playScythe(1, 9);
    const v2 = await playScythe(2, 9);
    expect(v2).toEqual(v1);
    expect(v1.ends).toEqual({ gold: 9 });
  });
});

describe('N2 pool binding: Venomancer spends the poison tokens Toxic Concoctions declares', () => {
  async function playVenomancer(version: Version, poison: number) {
    const { body } = installFakeDom();
    const mastery = entryOf('classes.json', 'assassin-poisoners-guild-mastery');
    const foundation = entryOf('classes.json', 'assassin-poisoners-guild-foundation');
    const feature = (entry: Entry, name: string) => {
      const found = entry.features!.find(item => item.name === name)!;
      return { source: 'Subclass', name, text: '', automation: pick(found.automation, 'classes', version) };
    };
    const c = baseSheet();
    c.features = [feature(foundation, 'Toxic Concoctions'), feature(mastery, 'Venomancer')];
    c.resources = { poison };
    c.activeWeapons.push({ name: 'Dagger', slot: 'Primary', damageType: 'phys', trait: 'Finesse', range: 'Melee', damage: '1d8', hands: 1, tier: 1 });
    expect(syncAutomationState(c)).toBeUndefined();
    const ui = render(c);
    await settle();
    expect(ui.bus.damage?.('Dagger')).toBe(true);
    await settle();
    const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
    const row = dialog.querySelectorAll('div.dh-roll-option-row').find(node => node.text().includes('Fear Leaf'))!;
    const rowText = row.text();
    const box = row.querySelector('input[type="checkbox"]')!;
    const boxState = [box.disabled, box.title];
    if (!box.disabled) await box.toggle(true);
    await settle();
    const send = dialog.buttons('Roll to chat')[0];
    const blocked = [send.disabled, send.disabled ? dialog.querySelector('div.error')?.text() : undefined];
    const restoreDice = fixDice(false);
    if (!send.disabled) { await send.click(); await settle(); }
    restoreDice();
    return { rowText, box: boxState, blocked, request: summary(ui.rolls[0]),
      ends: ends(c, ui.commit, version, { poison: s => s.resources?.poison ?? 0 }) };
  }

  it.each([2, 0])('plays Fear Leaf identically with %i poison tokens', async poison => {
    const v1 = await playVenomancer(1, poison);
    const v2 = await playVenomancer(2, poison);
    expect(v2).toEqual(v1);
    if (poison) expect(v1.ends).toEqual({ poison: poison - 1 });
  });
});

describe('N2 roll-option selector identity: Signature Move', () => {
  /** The card as the sheet holds it: owned, or borrowed through Copycat (v1 prepareBorrowedCard rewrites its tags). */
  function signatureCard(version: Version): DomainCard {
    const entry = entryOf('domain-cards.json', 'signature-move');
    return { name: entry.name, level: 1, domain: 'Valor', type: 'Ability', recall: 0, text: '',
      automation: pick(entry.automation, 'domain-cards', version) } as unknown as DomainCard;
  }

  function sheetWith(version: Version, borrowed: boolean): Sheet {
    const c = baseSheet();
    const card = signatureCard(version);
    c.loadout = borrowed
      ? [{ name: 'Copycat', level: 9, domain: 'Grace', type: 'Spell', recall: 0, text: '',
        borrowedCard: { card: prepareBorrowedCard(card), sourceActorId: 'ally' } } as unknown as DomainCard]
      : [card];
    expect(syncAutomationState(c)).toBeUndefined();
    return c;
  }

  async function playSignature(version: Version, apply: boolean, borrowed = false) {
    const { body } = installFakeDom();
    const c = sheetWith(version, borrowed);
    const ui = render(c);
    await settle();
    await ui.root.querySelector('div.trait')!.click();
    await settle();
    const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
    const row = dialog.querySelectorAll('div.dh-roll-option-row').find(node => node.text().includes('Signature Move'))!;
    const rowText = row.text();
    if (apply) await row.querySelector('input[type="checkbox"]')!.toggle(true);
    await settle();
    const restoreDice = fixDice(false);
    await dialog.buttons('Roll to chat')[0].click();
    await settle();
    restoreDice();
    return { rowText, request: summary(ui.rolls[0]), c };
  }

  /** Whether the success trigger is offered on the posted roll: v1's availableRollTriggers and v2's rollMatches, both on the real tags. */
  function offered(c: Sheet, version: Version, source: string): boolean {
    const tags = source.split(',');
    if (version === 1)
      return availableRollTriggers(c, { source, hope: 6, fear: 3, total: 12, kind: 'duality' }).some(trigger => trigger.trigger.id === 'success');
    const v2 = sheetSources(c).sources.find(item => item.automation.rules.some(rule => rule.id === 'trigger-success'))!;
    const rule = v2.automation.rules.find(item => item.id === 'trigger-success')!;
    return rollMatches(rule.trigger, { kind: 'action', tags }, { actor: 'self' }, 'self', v2.key);
  }

  it.each([[true, false], [false, false], [true, true], [false, true]])(
    'sends the same roll, tags the applied option and offers the success trigger on it (applied: %s, borrowed: %s)', async (apply, borrowed) => {
      const v1 = await playSignature(1, apply, borrowed);
      const v2 = await playSignature(2, apply, borrowed);
      expect([v2.rowText, v2.request]).toEqual([v1.rowText, v1.request]);
      const tag = `option:card:${borrowed ? 'Copycat/' : ''}Signature Move:signature`;
      expect(v1.request!.source!.split(',').includes(tag)).toBe(apply);
      if (apply) expect(v1.request!.expression).toContain('1d20');
      expect([offered(v1.c, 1, v1.request!.source!), offered(v2.c, 2, v2.request!.source!)]).toEqual([apply, apply]);
    });
});