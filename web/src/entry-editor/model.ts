// Task CE4: the entry editor's model (docs/CATALOG_EDITOR.md, "Editor model"). The editor works on the entry's JSON directly: every
// control reads and writes one JSON Pointer inside it. A write replaces only the value it addresses (an existing key keeps its place
// in its object, a new key goes last), so everything the GM did not touch stays exactly as it was loaded: same keys, same order,
// same values, formulas included. Nothing here formats or normalises JSON.

import { isObject } from '../automation-v2/diagnostics';
import { catalogTextNames, type TextNames } from '../automation-v2/required-texts';
import type { Rule, Step, Trigger } from '../automation-v2/schema';
import { fillRuleTexts } from '../automation-v2/required-texts';
import { STEPS } from './descriptors';
import { newRule, newStep } from './player-texts';
import { randomId } from '../random-id';

export type Json = unknown;
type Container = Record<string, unknown> | unknown[];

/** The keys of a JSON Pointer (`/a/b~1c/0` -> `a`, `b/c`, `0`). */
export function pointerKeys(pointer: string): string[] {
  if (pointer === '') return [];
  return pointer.slice(1).split('/').map(key => key.replace(/~1/g, '/').replace(/~0/g, '~'));
}

/** `pointer` with `key` appended. */
export function childPointer(pointer: string, key: string | number): string {
  return `${pointer}/${String(key).replace(/~/g, '~0').replace(/\//g, '~1')}`;
}

/** The pointer of the parent and the last key. */
export function splitPointer(pointer: string): [string, string] {
  const index = pointer.lastIndexOf('/');
  return [pointer.slice(0, index), pointerKeys(pointer.slice(index)).at(0) ?? ''];
}

export function getAt(root: Json, pointer: string): Json {
  let current: Json = root;
  for (const key of pointerKeys(pointer)) {
    if (Array.isArray(current)) current = current[Number(key)];
    else if (isObject(current)) current = Object.hasOwn(current, key) ? current[key] : undefined;
    else return undefined;
  }
  return current;
}

/** Sets a value in place; a missing object on the way is created (as the last key of its parent). Returns false when it cannot. */
export function setAt(root: Json, pointer: string, value: Json): boolean {
  const keys = pointerKeys(pointer);
  if (!keys.length) return false;
  let current: Json = root;
  for (const key of keys.slice(0, -1)) {
    let next: Json = Array.isArray(current) ? current[Number(key)] : isObject(current) ? current[key] : undefined;
    if (next === undefined && isObject(current)) next = current[key] = {};
    if (!Array.isArray(next) && !isObject(next)) return false;
    current = next;
  }
  const last = keys.at(-1)!;
  if (Array.isArray(current)) {
    const index = Number(last);
    if (!Number.isInteger(index) || index < 0 || index > current.length) return false;
    current[index] = value;
    return true;
  }
  if (!isObject(current)) return false;
  current[last] = value;
  return true;
}

/** Removes a key of an object or an item of an array. */
export function removeAt(root: Json, pointer: string): boolean {
  const [parentPointer, key] = splitPointer(pointer);
  const parent = getAt(root, parentPointer);
  if (Array.isArray(parent)) {
    const index = Number(key);
    if (!Number.isInteger(index) || index < 0 || index >= parent.length) return false;
    parent.splice(index, 1);
    return true;
  }
  if (!isObject(parent) || !Object.hasOwn(parent, key)) return false;
  delete parent[key];
  return true;
}

const clone = <T>(value: T): T => structuredClone(value);

export interface ModelChange {
  /** The shape changed (an item added, removed or moved, a different kind of control needed): screens re-render. */
  structural: boolean;
}

/**
 * One entry being edited: the entry as loaded (`original`, never changed) and the working copy every control edits. `revision`
 * is the entry file's revision the editing started from (CE3); Save sends it back.
 */
export class EntryModel {
  readonly category: string;
  readonly id: string;
  revision: string;
  private loaded: Record<string, unknown>;
  entry: Record<string, unknown>;
  private listeners: Array<(change: ModelChange) => void> = [];

  constructor(category: string, id: string, revision: string, entry: Record<string, unknown>) {
    this.category = category;
    this.id = id;
    this.revision = revision;
    this.loaded = clone(entry);
    this.entry = clone(entry);
  }

  /** The entry as it was loaded or last saved. */
  get original(): Record<string, unknown> { return this.loaded; }

  onChange(listener: (change: ModelChange) => void): () => void {
    this.listeners.push(listener);
    return () => { this.listeners = this.listeners.filter(item => item !== listener); };
  }

  private changed(structural: boolean): void {
    for (const listener of [...this.listeners]) listener({ structural });
  }

  get(pointer: string): Json { return getAt(this.entry, pointer); }

  /** The value at `pointer` when the entry was loaded (or last saved). */
  loadedValue(pointer: string): Json { return getAt(this.loaded, pointer); }

  /** Writes a value (undefined removes the key). Unchanged values write nothing. */
  set(pointer: string, value: Json, structural = false): void {
    const current = this.get(pointer);
    if (value === undefined) {
      if (current === undefined) return;
      removeAt(this.entry, pointer);
    } else {
      if (current !== undefined && JSON.stringify(current) === JSON.stringify(value)) return;
      if (!setAt(this.entry, pointer, clone(value))) return;
    }
    this.changed(structural);
  }

  /** Inserts an item into the array at `arrayPointer` (created when missing) at `index` (the end when omitted). */
  insert(arrayPointer: string, value: Json, index?: number): number {
    let list = this.get(arrayPointer);
    if (list === undefined) {
      setAt(this.entry, arrayPointer, []);
      list = this.get(arrayPointer);
    }
    if (!Array.isArray(list)) return -1;
    const at = index === undefined ? list.length : Math.max(0, Math.min(index, list.length));
    list.splice(at, 0, clone(value));
    this.changed(true);
    return at;
  }

  remove(pointer: string): void {
    if (removeAt(this.entry, pointer)) this.changed(true);
  }

  /** Moves an array item from one position to another. */
  move(arrayPointer: string, from: number, to: number): void {
    const list = this.get(arrayPointer);
    if (!Array.isArray(list) || from === to || from < 0 || to < 0 || from >= list.length || to >= list.length) return;
    const [item] = list.splice(from, 1);
    list.splice(to, 0, item);
    this.changed(true);
  }

  /** Replaces the whole working entry (expert view). */
  replace(entry: Record<string, unknown>): void {
    this.entry = clone(entry);
    this.changed(true);
  }

  /** Whether the working entry differs from the loaded one (values or key order). */
  dirty(): boolean { return JSON.stringify(this.entry) !== JSON.stringify(this.loaded); }

  /** Drops every change. */
  discard(): void {
    this.entry = clone(this.loaded);
    this.changed(true);
  }

  /** After a successful save: the saved entry becomes the loaded one, at the file's new revision. */
  saved(revision: string): void {
    this.revision = revision;
    this.loaded = clone(this.entry);
    this.changed(false);
  }

  /** The entry to save: the working copy, exactly. */
  toSave(): Record<string, unknown> { return clone(this.entry); }
}

// ------------------------------------------------------------------------------------------------------------ automation

/** One automation of an entry: its own, a feature's or a spell's. */
export interface AutomationSource {
  /** Pointer of the automation object (`/automation`, `/features/2/automation`). */
  pointer: string;
  /** Pointer of the object holding it (the entry, a feature, a spell). */
  owner: string;
  kind: 'entry' | 'feature' | 'spell';
  /** The owner's name (a feature's or spell's), empty for the entry itself. */
  name: string;
}

/** The places of an entry that hold an automation or can hold one: the entry, each feature, each spell. */
export function automationSources(entry: Record<string, unknown>): AutomationSource[] {
  const sources: AutomationSource[] = [];
  const hasParts = Array.isArray(entry.features) && entry.features.length > 0 || Array.isArray(entry.spells) && entry.spells.length > 0;
  if (entry.automation !== undefined || !hasParts) sources.push({ pointer: '/automation', owner: '', kind: 'entry', name: '' });
  for (const kind of ['features', 'spells'] as const) {
    const list = entry[kind];
    if (!Array.isArray(list)) continue;
    list.forEach((item, i) => {
      if (!isObject(item)) return;
      const owner = `/${kind}/${i}`;
      sources.push({ pointer: `${owner}/automation`, owner, kind: kind === 'features' ? 'feature' : 'spell',
        name: typeof item.name === 'string' ? item.name : '' });
    });
  }
  return sources;
}

/** The pointer of the automation a rule, step or field pointer lies in (its outermost one in the entry). */
export function sourceOf(pointer: string): string | undefined {
  const match = /^(\/(?:features|spells)\/\d+)?\/automation(?=\/|$)/.exec(pointer);
  return match?.[0];
}

/** The names a source's texts are prefilled with (the converter's own rule, `catalogTextNames`). */
export function textNamesFor(model: EntryModel, source: AutomationSource | string): TextNames {
  const owner = typeof source === 'string' ? source : source.owner;
  const holder = owner ? model.get(owner) : model.entry;
  return catalogTextNames(model.category, model.entry, isObject(holder) ? holder : model.entry);
}

/** The names prefilled into a behaviour inside an effect, feature or companion option: that object's own name. */
export function nestedTextNames(model: EntryModel, automationPointer: string): TextNames {
  const source = sourceOf(automationPointer);
  if (source === automationPointer) return textNamesFor(model, splitPointer(automationPointer)[0]);
  const holder = model.get(splitPointer(automationPointer)[0]);
  const name = isObject(holder) && typeof holder.name === 'string' ? holder.name : '';
  return { source: name };
}

const DECLARING_IDS: Readonly<Record<string, string>> = { counter: 'id', resource: 'id', state: 'id', bindPool: 'id' };

/** Every id an automation (and the automations nested in it) uses for its declarations and rules. */
function usedIds(value: Json, ids = new Set<string>()): Set<string> {
  if (Array.isArray(value)) value.forEach(item => usedIds(item, ids));
  else if (isObject(value)) {
    if (typeof value.id === 'string') ids.add(value.id);
    for (const child of Object.values(value)) usedIds(child, ids);
  }
  return ids;
}

/** `base`, or `base-2`, `base-3`… when it is taken. */
export function uniqueId(base: string, taken: ReadonlySet<string>): string {
  if (!taken.has(base)) return base;
  for (let n = 2; ; n++) if (!taken.has(`${base}-${n}`)) return `${base}-${n}`;
}

/** Adds a new behaviour of a trigger kind at the end of an automation (created when missing); returns its pointer. */
export function addRule(model: EntryModel, automationPointer: string, type: Trigger['type'], names: TextNames): string {
  if (model.get(automationPointer) === undefined) model.set(automationPointer, { rules: [] });
  const rule = newRule(type, names);
  const index = model.insert(childPointer(automationPointer, 'rules'), rule);
  return childPointer(childPointer(automationPointer, 'rules'), index);
}

/** A copy of a behaviour right after it, with a fresh id. */
export function duplicateRule(model: EntryModel, rulePointer: string): string | undefined {
  const rule = model.get(rulePointer);
  const [listPointer, key] = splitPointer(rulePointer);
  if (!isObject(rule)) return undefined;
  const copy = clone(rule);
  copy.id = randomId();
  const index = model.insert(listPointer, copy, Number(key) + 1);
  return childPointer(listPointer, index);
}

/** The texts of a behaviour (and its steps) that contain `name`, by pointer. */
export function textsNaming(rule: Json, name: string, at = ''): string[] {
  if (!name.trim()) return [];
  const found: string[] = [];
  const visit = (value: Json, pointer: string, key: string): void => {
    if (typeof value === 'string') {
      if (key !== 'id' && key !== 'type' && key !== 'label' && value.includes(name)) found.push(pointer);
    } else if (Array.isArray(value)) value.forEach((item, i) => visit(item, childPointer(pointer, i), String(i)));
    else if (isObject(value)) {
      for (const [child, item] of Object.entries(value)) {
        if (child === 'condition' || child === 'trigger' || child === 'automation' || child === 'expr') continue;
        visit(item, childPointer(pointer, child), child);
      }
    }
  };
  if (isObject(rule)) {
    if (rule.texts !== undefined) visit(rule.texts, `${at}/texts`, 'texts');
    if (rule.description !== undefined) visit(rule.description, `${at}/description`, 'description');
    if (rule.steps !== undefined) visit(rule.steps, `${at}/steps`, 'steps');
  }
  return found;
}

/** Renames a behaviour; with `updateTexts`, every text that contains the old name gets the new one. */
export function renameRule(model: EntryModel, rulePointer: string, name: string, updateTexts: boolean): void {
  const rule = model.get(rulePointer);
  if (!isObject(rule)) return;
  const old = typeof rule.label === 'string' ? rule.label : '';
  if (updateTexts && old) {
    for (const pointer of textsNaming(rule, old, rulePointer)) {
      const text = model.get(pointer);
      if (typeof text === 'string') model.set(pointer, text.split(old).join(name));
    }
  }
  model.set(`${rulePointer}/label`, name);
}

/** The behaviour a step pointer lies in (its innermost rule). */
export function ruleOfStep(stepPointer: string): string | undefined {
  const match = /^(.*\/rules\/\d+)\//.exec(stepPointer);
  return match?.[1];
}

/**
 * Adds a step of `type` to a step list at `index`, with the descriptor's defaults and its required texts prefilled. A new
 * declaration gets an internal name not used yet in the entry, a "Use up a use" step the entry's only uses. Texts the behaviour
 * now requires (a roll title once it rolls) are prefilled too, as explicit values the GM sees.
 */
export function addStep(model: EntryModel, listPointer: string, index: number | undefined, type: string, names: TextNames): string {
  const step = newStep(type, names) as unknown as Record<string, unknown>;
  const key = DECLARING_IDS[type];
  const taken = usedIds(model.entry);
  if (key && typeof step[key] === 'string') step[key] = uniqueId(step[key] as string, taken);
  if (type === 'use') {
    const counters = declaredIds(model.get(sourceOf(listPointer) ?? '/automation'), 'counter');
    if (counters.length === 1) step.counter = counters[0];
  }
  if (type === 'choose' && Array.isArray(step.options)) {
    // Options are named in later formulas; keep the defaults' names (the GM may rename them in "More settings").
    step.as = uniqueId(String(step.as ?? 'choice'), resultNames(model.entry));
  } else if (typeof step.as === 'string') step.as = uniqueId(step.as, resultNames(model.entry));
  const at = model.insert(listPointer, step, index);
  const rulePointer = ruleOfStep(`${listPointer}/${at}/`);
  if (rulePointer) {
    const rule = model.get(rulePointer);
    if (isObject(rule) && isObject(rule.trigger) && Array.isArray(rule.steps)) {
      const filled = clone(rule) as unknown as Rule;
      const set = fillRuleTexts(filled, names);
      for (const field of set) {
        if (field === 'label') model.set(`${rulePointer}/label`, filled.label);
        else model.set(`${rulePointer}/texts/${field}`, filled.texts?.[field]);
      }
    }
  }
  return childPointer(listPointer, at);
}

/** Ids a kind of declaration step uses in an automation. */
export function declaredIds(automation: Json, type: string): string[] {
  const ids: string[] = [];
  const visit = (value: Json): void => {
    if (Array.isArray(value)) value.forEach(visit);
    else if (isObject(value)) {
      if (value.type === type && typeof value.id === 'string') ids.push(value.id);
      for (const [key, child] of Object.entries(value)) if (key !== 'automation') visit(child);
    }
  };
  if (isObject(automation)) visit(automation.rules);
  return ids;
}

function resultNames(value: Json, names = new Set<string>()): Set<string> {
  if (Array.isArray(value)) value.forEach(item => resultNames(item, names));
  else if (isObject(value)) {
    if (typeof value.as === 'string') names.add(value.as);
    for (const child of Object.values(value)) resultNames(child, names);
  }
  return names;
}

/** The step type of a step value (undefined for anything that is not a step). */
export function stepType(step: Json): string | undefined {
  return isObject(step) && typeof step.type === 'string' ? step.type : undefined;
}

/** Whether a step of this type has a descriptor (otherwise it is kept and shown as custom). */
export const knownStep = (type: string | undefined): boolean => type !== undefined && Object.hasOwn(STEPS, type);

export type { Rule, Step };
