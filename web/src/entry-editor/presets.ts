// Task CE7 (user, 2026-12-04): "+ Add a behaviour" › "Start from a common pattern". Each preset adds one behaviour with its steps
// already in place, built from the steps' own defaults and with the required player texts prefilled (`addRule`/`addStep`, so the
// texts become explicit values the GM sees), in the shape the maintained catalog uses for it. A preset is offered only where the
// behaviour it builds would be valid: it is built on a copy of the entry and checked by the real validator (as Duplicate is).

import type { TextNames } from '../automation-v2/required-texts';
import { validateEntry } from './checks';
import { buildCharacter, buildCharacterList } from './expressions';
import { addRule, addStep, childPointer, EntryModel } from './model';

export const PRESETS = ['statBonus', 'consumable', 'rollBonus', 'payTo', 'makeRoll', 'helpAllies'] as const;
export type PresetId = typeof PRESETS[number];

/**
 * Adds the preset's behaviour at the end of an automation and returns its pointer:
 * - Stat bonus (Earthkin, Galapa): always on, "Bonus to a stat" (+1 Evasion);
 * - Potion or consumable (Attune Potion, Aetherflower Tea): a button, "Give an effect", then "Use up the item" (1);
 * - Roll bonus option (Centaur, Emberkin): an option before any roll, "Add to the roll" (+1), then "Spend" (1 Hope);
 * - Pay to do something (Drakona, Dwarf, Guardian): a button, "Spend" (1 Hope), then "Give an effect" (the most common follow-up);
 * - Make a roll (Katari, Fungril): a button, "Ask for a Duality roll" (Agility);
 * - Help allies (Halfling's Luckbringer): a button, "Ask the player to pick characters" (1 ally), then "For each…" picked
 *   character, "Change" (gain 1 Hope) of that character.
 */
export function addPreset(model: EntryModel, automationPointer: string, preset: PresetId, names: TextNames): string {
  const step = (rule: string, type: string, list = childPointer(rule, 'steps')) => addStep(model, list, undefined, type, names);
  switch (preset) {
    case 'statBonus': {
      const rule = addRule(model, automationPointer, 'passive', names);
      step(rule, 'modify');
      return rule;
    }
    case 'consumable': {
      const rule = addRule(model, automationPointer, 'action', names);
      step(rule, 'applyEffect');
      step(rule, 'consumeItem');
      return rule;
    }
    case 'rollBonus': {
      const rule = addRule(model, automationPointer, 'roll', names);
      step(rule, 'rollModifier');
      step(rule, 'spend');
      return rule;
    }
    case 'payTo': {
      const rule = addRule(model, automationPointer, 'action', names);
      step(rule, 'spend');
      step(rule, 'applyEffect');
      return rule;
    }
    case 'makeRoll': {
      const rule = addRule(model, automationPointer, 'action', names);
      step(rule, 'requestRoll');
      return rule;
    }
    case 'helpAllies': {
      const rule = addRule(model, automationPointer, 'action', names);
      const pick = step(rule, 'selectTargets');
      const loop = step(rule, 'forEach');
      const as = String(model.get(childPointer(pick, 'as')));
      model.set(childPointer(loop, 'collection'), buildCharacterList({ pattern: { kind: 'picked', name: as }, form: 'expr' }));
      const change = step(rule, 'change', childPointer(loop, 'steps'));
      const item = String(model.get(childPointer(loop, 'item')));
      model.set(childPointer(change, 'target'), buildCharacter({ pattern: { kind: 'each', item }, form: 'expr' }));
      return rule;
    }
  }
}

const fits = new Map<string, boolean>();
let fitsEntry = '';
let fitsBefore = new Set<string>();

/**
 * Whether the preset's behaviour would be valid in this automation: built on a copy of the entry, the validator finds no
 * problem the entry did not have already.
 */
export function presetFits(model: EntryModel, automationPointer: string, preset: PresetId, names: TextNames): boolean {
  const entry = JSON.stringify(model.entry);
  if (entry !== fitsEntry) {
    fits.clear();
    fitsEntry = entry;
    fitsBefore = new Set(validateEntry(model.category, model.entry).map(item => `${item.path}|${item.message}`));
  }
  const key = `${model.category}|${automationPointer}|${preset}`;
  const known = fits.get(key);
  if (known !== undefined) return known;
  const before = fitsBefore;
  const trial = new EntryModel(model.category, model.id, model.revision, model.entry);
  addPreset(trial, automationPointer, preset, names);
  const ok = validateEntry(trial.category, trial.entry).every(item => before.has(`${item.path}|${item.message}`));
  fits.set(key, ok);
  return ok;
}
