import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { getSheet, saveSheet } from '../api';
import { runSheetRule, sheetSources } from '../automation-v2/dispatch';
import { holdBackRuleReason } from '../automation-v2/hold-back';
import { liveCatalogText, v1CatalogText } from '../catalog-fixtures';
import { readAutomationState, syncAutomationState } from './automation-state';
import { armorFrom, cardFrom, type CompendiumEntry, type CompendiumFile } from './compendium';
import { emptyCharacter, normalizeSheet, type CharacterSheet, type DomainCard, type InventoryItem } from './data';
import { derivedStats, syncDerived, traitTotal, type ActiveEffect } from './engine';
import { autosave, loadCharacter, updateCharacterAutomation } from './persist';
import { catalogNames, convertStoredCopies, storedCopyReports } from './stored-copies';
import type { Automation } from '../automation-v2/v1-types';

import type { Rule } from '../automation-v2/schema';
// Task Q1: v1 automation stored on a sheet row that no catalog names (a custom card, feature or piece of equipment) converts on
// load as a whole, keeps its saved state through task B's mapping, and is saved by the load's own save. Every other stored
// copy is left as it is (see stored-copies.ts and the schema reference, "Stored copies (Q1)").

vi.mock('../api', async () => {
  const actual = await vi.importActual<typeof import('../api')>('../api');
  return { ...actual, getSheet: vi.fn(), saveSheet: vi.fn() };
});

afterEach(() => { vi.useRealTimers(); vi.unstubAllGlobals(); vi.restoreAllMocks(); vi.clearAllMocks(); });

const CATEGORIES = ['ancestries', 'armor', 'classes', 'communities', 'consumables', 'domain-cards', 'items', 'transformations', 'weapons'];
const v1Files = CATEGORIES.map(category => JSON.parse(v1CatalogText(category)) as CompendiumFile);
const liveFiles = CATEGORIES.map(category => JSON.parse(liveCatalogText(category)) as CompendiumFile);
const entries = (files: CompendiumFile[], category: string) => files.find(file => file.category === category)!.entries;
const entry = (files: CompendiumFile[], category: string, id: string): CompendiumEntry =>
  structuredClone(entries(files, category).find(item => item.id === id)!);
const isV2 = (automation: unknown) => typeof automation === 'object' && automation !== null && Object.hasOwn(automation, 'rules');
const live = (category: string, id: string) => entries(liveFiles, category).find(item => item.id === id)!;

/** A v1 catalog card as a player's own card: renamed so no catalog names it. */
function customCard(c: CharacterSheet, id: string, name: string): DomainCard {
  const card = cardFrom(entry(v1Files, 'domain-cards', id), c);
  card.name = name;
  delete card.catalog;
  return card;
}

/** A grimoire whose v1 spells all convert (its live copy is v2 throughout), renamed with its spells. */
const grimoire = entries(v1Files, 'domain-cards').find(item => item.spells?.length && item.spells.some(spell => spell.automation)
  && isV2(live('domain-cards', item.id).spells?.find(spell => spell.automation)?.automation))!;
/**
 * A card whose v1 automation does not convert and is not held back. Task Z5 converted the last maintained ones, so it is a card with
 * a mitigation option carrying v1's `protectionZone` field, which no catalog source carries and which does not convert.
 */
const unconvertible = { ...entries(v1Files, 'domain-cards').find(item => item.automation && !item.spells?.length)!,
  automation: { mitigation: [{ id: 'zone', label: 'Zone', protectionZone: true }] } } as typeof grimoire;
/**
 * An item that converts but is held back because a live path cannot run its v2 form: a downtime action with a sent roll, which v1's
 * rest ignores (task RD1: the rest dialog runs the other maintained downtime actions as v2, so no catalog item is held any more).
 */
const heldItem = { automation: { actions: [{ id: 'brew', label: 'Brew', timing: 'downtime' as const, sendRoll: { dice: '1d6', label: 'Brew' } }] } };
if (!holdBackRuleReason(heldItem)) throw new Error('The held-item fixture is no longer held back');

/** A played sheet whose rows hold v1 copies of sources that no catalog names. */
function customSheet(): CharacterSheet {
  const c = emptyCharacter('Homebrew');
  c.mancer = { done: true };
  c.className = 'Wizard';
  c.level = 5;
  c.stress.on = 0; c.stress.slots = 6; c.hope.on = 4;
  const strange = entry(v1Files, 'classes', 'wizard').features!.find(feature => feature.name === 'Strange Patterns')!;
  c.features.push({ source: 'Homebrew feature', name: 'Odd Patterns', text: strange.text ?? '', automation: strange.automation });
  const stoneskin = entry(v1Files, 'ancestries', 'earthkin').features!.find(feature => feature.name === 'Stoneskin')!;
  c.heritage.push({ source: 'Homebrew ancestry', name: 'Granite Hide', text: stoneskin.text ?? '', automation: stoneskin.automation });
  c.loadout.push(customCard(c, 'full-surge', 'Homebrew Surge'));
  const book = customCard(c, grimoire.id, 'Homebrew Grimoire');
  book.spells = book.spells!.map((spell, i) => ({ ...spell, name: `Homebrew Spell ${i + 1}` }));
  c.loadout.push(book);
  c.activeArmor = { ...armorFrom(entry(v1Files, 'armor', 'gambeson-armor')), name: 'Homebrew Padding' };
  delete c.activeArmor.catalog;
  const jam = entry(v1Files, 'consumables', 'boomberry-jam');
  c.inventory.push({ name: 'Homebrew Jam', type: 'consumable', qty: 1, note: jam.text, automation: jam.automation });
  // Played under v1: a spent once-per-long-rest use, two portions eaten, a Strange Patterns number.
  c.usage['card:Homebrew Surge'] = { used: 1, per: 'longRest' };
  c.resources = { ...c.resources, jam_portions: 3, 'strange-pattern': 7 };
  syncAutomationState(c);
  return normalizeSheet(JSON.parse(JSON.stringify(c)), 'Homebrew');
}

function observed(c: CharacterSheet) {
  syncDerived(c);
  return { stats: derivedStats(c), traits: (['Agility', 'Strength', 'Knowledge'] as const).map(trait => traitTotal(c, trait)) };
}

/** The browser's load path (`loadCharacter` with `refreshCharacterAutomation`): refresh, convert stored copies, sync state. */
function load(saved: unknown, files = liveFiles): CharacterSheet {
  const c = normalizeSheet(JSON.parse(JSON.stringify(saved)), 'Homebrew');
  updateCharacterAutomation(c, files);
  convertStoredCopies(c, files);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

describe('custom sheet rows (stored copies no catalog names)', () => {
  const saved = customSheet();
  // What v1's engine derived from the unconverted rows (v1 automation is no longer read on a sheet, task M2).
  const before = { stats: { evasion: 1, armorSlots: 4, loadoutMax: 5, major: 11, proficiency: 1, severe: 17 }, traits: [0, 0, 0] };

  it('are not named by any catalog, so the host reads only their stored copy', () => {
    const names = catalogNames(liveFiles);
    for (const name of ['Odd Patterns', 'Granite Hide', 'Homebrew Surge', 'Homebrew Grimoire', 'Homebrew Padding', 'Homebrew Jam'])
      expect(names.has(name), name).toBe(false);
    expect(names.has('Full Surge')).toBe(true);
  });

  it('convert on load, feature, heritage, card, grimoire with its spells, armor and consumable alike', () => {
    const c = load(saved);
    const rows = [...c.features, ...c.heritage, ...c.loadout, c.activeArmor!, ...c.inventory];
    for (const row of rows) if (row.automation || row.name !== 'Homebrew Grimoire') expect(isV2(row.automation), row.name).toBe(true);
    expect(c.loadout[1].spells!.filter(item => item.automation).length).toBeGreaterThan(0);
    for (const spell of c.loadout[1].spells!.filter(item => item.automation)) expect(isV2(spell.automation), spell.name).toBe(true);
    expect(storedCopyReports(c).map(report => [report.list, report.name, report.status])).toEqual([
      ['features', 'Odd Patterns', 'converted'], ['heritage', 'Granite Hide', 'converted'],
      ['loadout', 'Homebrew Surge', 'converted'], ['loadout', 'Homebrew Grimoire', 'converted'],
      ['activeArmor', 'Homebrew Padding', 'converted'], ['inventory', 'Homebrew Jam', 'converted'],
    ]);
    // The converted copy is exactly what the converter makes of the catalog entry it came from (the rewrite's output), but for
    // the texts that name it (task TX3a): the renamed copy keeps the title the sheet showed for it.
    const surge = live('domain-cards', 'full-surge').automation as unknown as { rules: Rule[] };
    const renamed = structuredClone(surge);
    renamed.rules.find(rule => rule.id === 'action-use')!.texts!.reportTitle = 'Homebrew Surge - Full Surge';
    expect(c.loadout[0].automation).toEqual(renamed);
    expect(c.activeArmor!.automation).toEqual(live('armor', 'gambeson-armor').automation);
    expect(sheetSources(c).problems).toEqual([]);
  });

  it('keep their state through task B: spent uses, pool values and every derived value', async () => {
    const c = load(saved);
    const state = readAutomationState(c)!;
    const record = (name: string) => Object.values(state.sources).find(source => source.source?.name === name)!;
    expect(record('Homebrew Surge').legacy).toBeUndefined();
    expect(Object.values(record('Homebrew Surge').counters ?? {})).toEqual([expect.objectContaining({ used: 1, per: 'longRest' })]);
    // The spent use blocks the v2 action as it blocked the v1 one.
    const surge = await runSheetRule(c, c.loadout[0].instanceId!, 'action-use');
    expect(surge.status).not.toBe('completed');
    // The jam's pool keeps its value: the v2 action eats the next portion from 3.
    const jam = c.inventory.find(item => item.name === 'Homebrew Jam')!;
    const eat = await runSheetRule(c, jam.instanceId!, 'action-eat');
    expect(eat.status === 'completed' && eat.operations).toEqual([expect.objectContaining({ type: 'spend', amount: 1, before: 3, after: 2 })]);
    expect(c.resources?.['strange-pattern']).toBe(7);
    expect(observed(c)).toEqual(before);
  });

  it('round-trip through a save and a reload unchanged, without converting again', () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => undefined);
    const first = load(saved);
    const again = load(JSON.parse(JSON.stringify(first)));
    expect(JSON.parse(JSON.stringify(again))).toEqual(JSON.parse(JSON.stringify(first)));
    // Already v2: nothing left to convert.
    expect(storedCopyReports(again)).toEqual([]);
    expect(warn).not.toHaveBeenCalled();
  });

  it('convert the same way against older (v1) catalogs, which do not name them either', () => {
    const c = load(saved, v1Files);
    expect(isV2(c.loadout[0].automation)).toBe(true);
    expect(observed(c)).toEqual(before);
  });

  it('do not convert without a served catalog, since nothing says which copy the host reads', () => {
    const c = load(saved, []);
    for (const row of [...c.features, ...c.loadout]) expect(isV2(row.automation), row.name).toBe(false);
  });
});

// Shared with the host: Q1StoredCopiesTest hydrates both sheets against the real catalogs and checks that the host keeps the
// converted rows, reads them as stored copies, and computes the same totals. Regenerate with
// Q1_FIXTURE_OUT=1 npx vitest run src/daggerheart/stored-copies.test.ts after a converter change.
const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/q1-stored-copies.json', import.meta.url));
function fixtureContent() {
  const stored = JSON.parse(JSON.stringify(customSheet()));
  const converted = JSON.parse(JSON.stringify(load(stored)));
  // The browser's derived values: v1's engine read them from the stored rows; since task M2 they come from the converted rows.
  const values = observed(load(stored));
  return { description: 'Task Q1, written by web/src/daggerheart/stored-copies.test.ts: a played sheet whose rows hold v1 copies '
    + 'no catalog names (stored), the same sheet after the browser converted them on load (converted), and the browser\'s '
    + 'derived values. Asserted by stored-copies.test.ts and Q1StoredCopiesTest.', stored, converted,
  browser: { evasion: values.stats.evasion, armorScore: values.stats.armorSlots, majorThreshold: values.stats.major,
    severeThreshold: values.stats.severe, proficiency: values.stats.proficiency, traits: values.traits } };
}
if (process.env.Q1_FIXTURE_OUT) writeFileSync(FIXTURE, `${JSON.stringify(fixtureContent(), null, 1)}\n`);

describe('the host fixture', () => {
  it('holds what the browser converts today', () => {
    expect(JSON.parse(readFileSync(FIXTURE, 'utf8'))).toEqual(JSON.parse(JSON.stringify(fixtureContent())));
  });
});

describe('stored copies that cannot convert', () => {
  it('stay v1 as a whole, unchanged, with a diagnostic: one unconvertible spell keeps the whole grimoire on v1', () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => undefined);
    const c = emptyCharacter('Partial');
    const book = customCard(c, grimoire.id, 'Half Grimoire');
    book.spells = book.spells!.map((spell, i) => ({ ...spell, name: `Half Spell ${i + 1}` }));
    const target = book.spells.findIndex(spell => spell.automation);
    book.spells[target] = { ...book.spells[target], automation: structuredClone(unconvertible.automation) };
    c.loadout.push(book);
    const saved = structuredClone(book);
    const [report] = convertStoredCopies(c, liveFiles);
    expect(report).toMatchObject({ list: 'loadout', name: 'Half Grimoire', status: 'legacy' });
    expect(report.reason).toMatch(/cannot convert/);
    expect(report.diagnostics!.length).toBeGreaterThan(0);
    expect(c.loadout[0]).toEqual(saved);
    expect(warn).toHaveBeenCalledTimes(1);
    expect(String(warn.mock.calls[0][0])).toContain('Half Grimoire');
    // The result is cached by content: another load of the same copy neither converts nor warns again.
    convertStoredCopies(c, liveFiles);
    expect(warn).toHaveBeenCalledTimes(1);
    expect(c.loadout[0]).toEqual(saved);
  });

  it('stay v1 when a live path still reads only their v1 form (the rewrite\'s hold-back rules)', () => {
    const c = emptyCharacter('Held');
    vi.spyOn(console, 'warn').mockImplementation(() => undefined);
    const item: InventoryItem = { name: 'Homebrew Kit', type: 'gear', qty: 1, automation: structuredClone(heldItem.automation) };
    c.inventory.push(item);
    const [report] = convertStoredCopies(c, liveFiles);
    expect(report).toMatchObject({ name: 'Homebrew Kit', status: 'held' });
    expect(report.reason).toMatch(/rest dialog/);
    expect(isV2(c.inventory[0].automation)).toBe(false);
  });
});

describe('stored copies the host reads another way', () => {
  it('are left as saved: catalog-named, linked, custom and generated rows, Copycat\'s borrowed card and stored effects', () => {
    const c = emptyCharacter('Left alone');
    // A differing v1 copy of a catalog card: the host reads the catalog copy by name (and hydration replaces the row).
    const named = cardFrom(entry(v1Files, 'domain-cards', 'full-surge'), c);
    delete named.catalog;
    (named.automation as Automation).uses = { max: 2, per: 'longRest' };
    // A linked row follows its catalog entry (CatalogSheets), even when that entry is gone.
    const linked = { ...customCard(c, 'full-surge', 'Linked Surge'), catalog: { category: 'domain-cards', id: 'gone', values: {} } };
    // Copycat's borrowed card is host-owned and rebuilt from the catalog.
    const copycat = { ...customCard(c, 'full-surge', 'Copycat Clone'),
      borrowedCard: { sourceActorId: 'a', sourceActorName: 'A', card: customCard(c, 'full-surge', 'Borrowed Surge') } };
    c.loadout.push(named, linked, copycat);
    const surge = entry(v1Files, 'domain-cards', 'full-surge').automation;
    c.inventory.push({ name: 'Player Trinket', type: 'gear', qty: 1, custom: true, automation: structuredClone(surge) });
    c.activeWeapons.push({ ...structuredClone(c.activeWeapons[0] ?? { name: 'x', slot: 'Primary', damageType: 'phys', trait: 'Strength',
      range: 'Melee', damage: 'd6', hands: 1, tier: 1 }), name: 'Generated Fists', generated: 'unarmed', automation: { modifiers: [{ stat: 'evasion', value: 1 }] } });
    // A stored DM effect and an applied v1 effect: host-protected and effect-instance data (tasks Q2 and Q3).
    const effects: ActiveEffect[] = [
      { id: 'dm-1', name: 'Blessing', kind: 'buff', until: 'scene', dmManaged: true, dmUsesRemaining: 2, modifiers: [{ stat: 'evasion', value: 1 }] } as ActiveEffect,
      { id: 'fx-1', name: 'Full Surge', kind: 'buff', until: 'rest', sourceKey: 'card:Homebrew Surge', modifiers: [{ stat: 'traits', value: 2 }] } as ActiveEffect,
    ];
    c.effects.push(...effects);
    const saved = structuredClone(c);
    expect(convertStoredCopies(c, liveFiles)).toEqual([]);
    expect(c).toEqual(saved);
  });
});

describe('the browser load path', () => {
  const served = (sheet: CharacterSheet) => {
    vi.mocked(getSheet).mockResolvedValue({ version: '"v1"', sheet } as never);
    vi.stubGlobal('fetch', vi.fn(async (url: string) => {
      if (url === '/api/compendium') return new Response(JSON.stringify({ categories: CATEGORIES.map(category => ({ category, label: category, count: 1 })) }));
      const category = decodeURIComponent(url.slice('/api/compendium/'.length));
      return new Response(liveCatalogText(category));
    }));
  };

  it('converts a custom card while loading and saves it with the load\'s first save, before any roll or action', async () => {
    vi.useFakeTimers();
    vi.stubGlobal('window', globalThis);
    vi.stubGlobal('document', { addEventListener: vi.fn(), dispatchEvent: vi.fn() });
    const saved = customSheet();
    served(saved);
    const c = await loadCharacter('homebrew', 'Homebrew');
    expect(isV2(c.loadout[0].automation)).toBe(true);
    expect(Object.values(readAutomationState(c)!.sources).find(source => source.source?.name === 'Homebrew Surge')?.counters)
      .toEqual({ source: expect.objectContaining({ used: 1 }) });
    // The loaded sheet differs from the stored one, so the sheet's first save (the load's `changed()`) persists the v2 copy.
    vi.mocked(saveSheet).mockResolvedValue(undefined);
    const save = autosave('homebrew', c, vi.fn());
    await save.flush();
    expect(saveSheet).toHaveBeenCalledTimes(1);
    const persisted = JSON.parse(vi.mocked(saveSheet).mock.calls[0][2]!) as CharacterSheet;
    expect(isV2(persisted.loadout[0].automation)).toBe(true);
    expect(isV2(persisted.inventory[0].automation)).toBe(true);
  });

  it('does not convert on saves or renders: the saved sheet is never converted again', async () => {
    vi.stubGlobal('window', globalThis);
    vi.stubGlobal('document', { addEventListener: vi.fn(), dispatchEvent: vi.fn() });
    const c = load(customSheet());
    const stored = JSON.stringify(c.loadout);
    vi.mocked(saveSheet).mockResolvedValue(undefined);
    const save = autosave('homebrew-2', c, vi.fn());
    c.notes = 'Edited';
    await save.flush();
    observed(c);
    expect(JSON.stringify(c.loadout)).toBe(stored);
  });
});
