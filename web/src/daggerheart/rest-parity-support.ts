// Test support for the rest parity tests (tasks RD1, RD2): a character holding the v1 originals of catalog entries and the same
// character holding their live copies, rested with the same picks and dice and compared by their dialog, report lines and sheet.
import { expect } from 'vitest';
import { liveCatalogText, v1CatalogText } from '../catalog-fixtures';
import { armorFrom, cardFrom, type CompendiumEntry, type CompendiumFile } from './compendium';
import { emptyCharacter, type CharacterSheet } from './data';
import { syncDerived, type RestKind } from './engine';
import { restSlots, restPassives, resolveRest, type RestOptions } from './rest';
import { syncAutomationState } from './automation-state';
import { sheetSources } from '../automation-v2/dispatch';

export const CATEGORIES = ['ancestries', 'armor', 'classes', 'communities', 'consumables', 'domain-cards', 'items', 'weapons'];
export const v1Files = CATEGORIES.map(category => JSON.parse(v1CatalogText(category)) as CompendiumFile);
export const liveFiles = CATEGORIES.map(category => JSON.parse(liveCatalogText(category)) as CompendiumFile);
export const isV2 = (automation: unknown) => typeof automation === 'object' && automation !== null && Object.hasOwn(automation, 'rules');

export type Slot = 'heritage' | 'feature' | 'card' | 'armor' | 'weapon' | 'item' | 'consumable';
export interface Pick { slot: Slot; category: string; id: string; feature?: string }

export function lookup(files: CompendiumFile[], pick: Pick): CompendiumEntry {
  const entry = files.find(file => file.category === pick.category)!.entries.find(item => item.id === pick.id)!;
  expect(entry, pick.id).toBeTruthy();
  if (!pick.feature) return structuredClone(entry);
  const feature = (entry as { features?: CompendiumEntry[] }).features?.find(item => item.name === pick.feature);
  expect(feature, `${pick.id}/${pick.feature}`).toBeTruthy();
  return structuredClone(feature!);
}

export function place(c: CharacterSheet, pick: Pick, entry: CompendiumEntry): void {
  switch (pick.slot) {
    case 'heritage': c.heritage.push({ source: `Ancestry - ${pick.id}`, origin: { kind: 'ancestry', name: pick.id }, name: entry.name, text: '', automation: entry.automation }); break;
    case 'feature': c.features.push({ source: `Class feature - ${pick.id}`, origin: { kind: 'class', name: pick.id }, name: entry.name, text: '', automation: entry.automation }); break;
    case 'card': c.loadout.push(cardFrom(entry, c)); break;
    case 'armor': c.activeArmor = armorFrom(entry); break;
    case 'weapon': c.activeWeapons = [{ ...c.activeWeapons[0], name: entry.name, automation: entry.automation }]; break;
    case 'item': c.inventory.push({ name: entry.name, note: '', type: 'gear', qty: 2, automation: entry.automation }); break;
    case 'consumable': c.inventory.push({ name: entry.name, note: '', type: 'consumable', qty: 2, capped: true, automation: entry.automation }); break;
  }
}

/** The same character twice: holding the v1 originals, and holding the live catalog copies. */
export function sheets(picks: Pick[], setup: (c: CharacterSheet) => void = () => undefined): { v1: CharacterSheet; v2: CharacterSheet } {
  const make = (files: CompendiumFile[]) => {
    const c = emptyCharacter('Rester');
    c.mancer = { done: true };
    c.level = 5;
    c.traits = c.traits.map(trait => ({ ...trait, mod: trait.name === 'Instinct' ? 2 : 1, spellcast: trait.name === 'Instinct' }));
    c.hp.slots = 6; c.stress.slots = 6; c.hope.slots = 6; c.armorTrack.slots = 4;
    for (const pick of picks) place(c, pick, lookup(files, pick));
    setup(c);
    syncAutomationState(c);
    syncDerived(c);
    return c;
  };
  const v1 = make(v1Files);
  const v2 = make(liveFiles);
  return { v1, v2 };
}

/** Rolls a fixed cycle of faces, whatever the dice expression. */
export const dice = (...faces: number[]) => { let i = 0; return () => faces[i++ % faces.length]; };

/**
 * The limited uses a sheet holds, by v1 usage key: v1's `usage` and the v2 counters of its automation state (each mapped onto the
 * source's legacy key, as the state migration maps them), so a v1 use and the v2 counter it became compare as one.
 */
export function uses(c: CharacterSheet): Record<string, number> {
  const out: Record<string, number> = {};
  for (const [key, entry] of Object.entries(c.usage ?? {})) if (entry.used) out[key] = entry.used;
  for (const source of sheetSources(c).sources) {
    const counters = c.automationState?.sources[source.key]?.counters ?? {};
    for (const [counter, entry] of Object.entries(counters)) if (entry.used) {
      const key = counter === 'source' ? source.legacyKey ?? source.key : `${source.legacyKey ?? source.key}:${counter.replace(/^action-/, 'action:')}`;
      out[key] = entry.used;
    }
  }
  return out;
}

/** The v2 local resources (not shared pools) of the sheet's sources, by source name. */
export function localResources(c: CharacterSheet): Record<string, Record<string, number>> {
  const out: Record<string, Record<string, number>> = {};
  for (const source of sheetSources(c).sources) {
    const values = c.automationState?.sources[source.key]?.resources;
    if (values && Object.keys(values).length) out[source.name] = values;
  }
  return out;
}

/** The comparable state a rest leaves. */
export function state(c: CharacterSheet) {
  return { uses: uses(c), localResources: localResources(c), hp: c.hp.on, stress: c.stress.on, armor: c.armorTrack.on, hope: c.hope.on, gold: c.gold,
    resources: Object.fromEntries(Object.entries(c.resources ?? {}).sort()),
    inventory: c.inventory.map(item => [item.name, item.qty]),
    effects: c.effects.map(effect => [effect.name, effect.kind, effect.until]).sort(),
    shortRestsInRow: c.shortRestsInRow, longRestRevision: c.longRestRevision };
}

/** Picks the moves named by label in each sheet's own move IDs. */
export function picksFor(c: CharacterSheet, kind: RestKind, labels: string[], options: RestOptions = {}, allies: boolean[] = []) {
  const slots = restSlots(c, kind, options);
  return labels.map((label, i) => {
    if (!label) return { move: '' };
    const move = slots[i].moves.find(item => item.label === label);
    expect(move, `${label} in ${slots[i].label}`).toBeTruthy();
    return { move: move!.id, ...allies[i] && { ally: true } };
  });
}

/** Switch overrides by label, in each sheet's own switch IDs. */
export function optionsFor(c: CharacterSheet, kind: RestKind, switches: Record<string, boolean>): RestOptions {
  const passives = restPassives(c, kind);
  const out: Record<string, boolean> = {};
  for (const [label, on] of Object.entries(switches)) {
    const found = passives.find(item => item.label === label);
    expect(found, label).toBeTruthy();
    out[found!.id] = on;
  }
  return { passives: out };
}

export function compare(picks: Pick[], kind: RestKind, moves: string[], options: { switches?: Record<string, boolean>; faces?: number[];
  /** Per slot: the move is aimed at an ally. */ allies?: boolean[]; setup?: (c: CharacterSheet) => void; lines?: (line: string) => string } = {}) {
  const { v1, v2 } = sheets(picks, options.setup);
  for (const pick of picks) expect(isV2(lookup(liveFiles, pick).automation), pick.id).toBe(true);
  // The dialog offers the same moves, switches and slots.
  const view = (c: CharacterSheet) => ({ slots: restSlots(c, kind).map(slot => [slot.label, slot.moves.map(move => move.label)]),
    passives: restPassives(c, kind).map(item => [item.label, item.defaultOn]) });
  expect(view(v2)).toEqual(view(v1));
  const faces = options.faces ?? [3, 5, 2];
  const o1 = optionsFor(v1, kind, options.switches ?? {});
  const o2 = optionsFor(v2, kind, options.switches ?? {});
  expect(restSlots(v2, kind, o2).map(slot => slot.label)).toEqual(restSlots(v1, kind, o1).map(slot => slot.label));
  const r1 = resolveRest(v1, kind, picksFor(v1, kind, moves, o1, options.allies), o1, dice(...faces));
  const r2 = resolveRest(v2, kind, picksFor(v2, kind, moves, o2, options.allies), o2, dice(...faces));
  const normalize = options.lines ?? (line => line);
  expect(r2.lines.map(normalize)).toEqual(r1.lines.map(normalize));
  expect(r2.dice).toEqual(r1.dice);
  expect(state(v2)).toEqual(state(v1));
  return { v1, v2, r1, r2 };
}
