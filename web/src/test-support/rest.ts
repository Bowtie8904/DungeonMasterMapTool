// Test support for the rest tests: a character holding copies of test catalog entries (src/test/resources/test-catalogs), rested
// with given picks and dice, and the comparable state a rest leaves.
import { expect } from 'vitest';
import { testCatalog } from './test-catalogs';
import { armorFrom, cardFrom, type CompendiumEntry, type CompendiumFile } from '../daggerheart/compendium';
import { emptyCharacter, type CharacterSheet } from '../daggerheart/data';
import { syncDerived, type RestKind } from '../daggerheart/engine';
import { restSlots, restPassives, type RestContext, type RestOptions, type RestPick } from '../daggerheart/rest';
import type { ActorSnapshot } from '../automation/evaluate';
import { syncAutomationState } from '../daggerheart/automation-state';
import { linkedActorSnapshot, sheetSources } from '../daggerheart/automation/dispatch';
import { sharedJoin, sharedText } from '../daggerheart/text-catalog';
import { trackNoun } from '../automation/text-source';

export const CATEGORIES = ['ancestries', 'armor', 'classes', 'communities', 'consumables', 'domain-cards', 'items', 'weapons'];
export const catalogFiles = CATEGORIES.map(category => testCatalog(category));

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

/** A character holding the test catalog copies of the picks. */
export function sheet(picks: Pick[], setup: (c: CharacterSheet) => void = () => undefined): CharacterSheet {
  const c = emptyCharacter('Rester');
  c.mancer = { done: true };
  c.level = 5;
  c.traits = c.traits.map(trait => ({ ...trait, mod: trait.name === 'Instinct' ? 2 : 1, spellcast: trait.name === 'Instinct' }));
  c.hp.slots = 6; c.stress.slots = 6; c.hope.slots = 6; c.armorTrack.slots = 4;
  for (const pick of picks) place(c, pick, lookup(catalogFiles, pick));
  setup(c);
  syncAutomationState(c);
  syncDerived(c);
  return c;
}

/** The name of the picked entry (or feature). */
export const nameOf = (pick: Pick): string => lookup(catalogFiles, pick).name;

/** The label of rule `ruleId` of the picked entry (or feature), as its rest line names it. */
export function ruleLabel(pick: Pick, ruleId: string): string {
  const rule = (lookup(catalogFiles, pick).automation as unknown as { rules: Array<{ id: string; label?: string }> }).rules.find(item => item.id === ruleId);
  expect(rule?.label, `${pick.id}/${ruleId}`).toBeTruthy();
  return rule!.label!;
}

/** A rest rule's report line: its title (source and label), then its lines (none: the rule was used). */
export const ruleLine = (source: string, label: string, ...lines: string[]): string => sharedText('rest.ruleLine',
  { title: sharedText('rest.ruleTitle', { source, label }), lines: lines.join(sharedJoin('rest.lineJoin')) || sharedText('report.used') });

/** The report part of a change of a core track. */
export const trackChange = (operation: 'clear' | 'gain' | 'mark', amount: number, track: string): string =>
  sharedText(`report.${operation}`, { amount, resource: trackNoun(track, amount) });

/** Rolls a fixed cycle of faces, whatever the dice expression. */
export const dice = (...faces: number[]) => { let i = 0; return () => faces[i++ % faces.length]; };

/**
 * The limited uses a sheet holds, by usage key: the sheet's `usage` and the counters of its automation state (each mapped onto
 * the source's usage key, `<source key>:<counter>`), so both read as one list.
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

/** The local resources (not shared pools) of the sheet's sources, by source name. */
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

/** Picks the moves named by ID or label (empty: no move), checking each is offered in its slot. */
/** The actor ID of the other character a test aims a core move at (`allies` of {@link picksFor}, `true`). */
export const REST_ALLY = 'rest-ally';

/** The rest context with the host-linked copy of {@link REST_ALLY} (named "Ally"), beside `actors`. */
export function restAllyContext(actors: Record<string, ActorSnapshot> = {}): RestContext {
  return { actors: { ...actors, [REST_ALLY]: linkedActorSnapshot({ id: REST_ALLY, name: 'Ally', level: 1, hp: { on: 3, slots: 6 },
    stress: { on: 1, slots: 6 }, hope: { on: 2, slots: 6 }, armorTrack: { on: 2, slots: 4 }, permanentHp: 0, lockedHp: 0, effects: [] }) } };
}

/** The picks of `labels` by slot; `allies[i]` aims the move at another character (`true`: {@link REST_ALLY}). */
export function picksFor(c: CharacterSheet, kind: RestKind, labels: string[], options: RestOptions = {}, allies: Array<string | boolean> = []): RestPick[] {
  const slots = restSlots(c, kind, options);
  return labels.map((label, i) => {
    if (!label) return { move: '' };
    const move = slots[i].moves.find(item => item.id === label || item.label === label);
    expect(move, `${label} in ${slots[i].label}`).toBeTruthy();
    const ally = allies[i] === true ? REST_ALLY : allies[i] || undefined;
    return { move: move!.id, ...ally && { ally } };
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
