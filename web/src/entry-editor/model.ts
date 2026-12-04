// Task CE4: the entry editor's model (docs/CATALOG_EDITOR.md, "Editor model"). The editor works on the entry's JSON directly: every
// control reads and writes one JSON Pointer inside it. A write replaces only the value it addresses (an existing key keeps its place
// in its object, a new key goes last), so everything the GM did not touch stays exactly as it was loaded: same keys, same order,
// same values, formulas included. Nothing here formats or normalises JSON.

import { isObject } from '../automation-v2/diagnostics';
import { catalogTextNames, type TextNames } from '../automation-v2/required-texts';
import type { Rule, Step, Trigger } from '../automation-v2/schema';
import { fillRuleTexts } from '../automation-v2/required-texts';
import { SHAPES, STEPS } from './descriptors';
import type { FieldDescriptor, FieldTable } from './types';
import { newRule, newStep } from './player-texts';
import { randomId } from '../random-id';

export type Json = unknown;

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

  /**
   * After a successful save: the entry that was sent becomes the loaded one, at the file's new revision. Edits made while the save
   * was on its way stay unsaved.
   */
  saved(sent: Record<string, unknown>, revision: string): void {
    this.revision = revision;
    this.loaded = clone(sent);
    this.changed(false);
  }

  /** The entry to save: the working copy, exactly. */
  toSave(): Record<string, unknown> { return clone(this.entry); }
}

/** The steps whose settings are open: which ones are open travels with the step itself, so moving or removing steps keeps it right. */
export interface OpenSet { has(pointer: string): boolean; add(pointer: string): unknown; delete(pointer: string): unknown }

export class OpenSteps implements OpenSet {
  private open = new WeakSet<object>();
  constructor(private readonly model: () => EntryModel | undefined) {}
  private item(pointer: string): object | undefined {
    const value = this.model()?.get(pointer);
    return isObject(value) ? value : undefined;
  }
  has(pointer: string): boolean { const item = this.item(pointer); return !!item && this.open.has(item); }
  add(pointer: string): void { const item = this.item(pointer); if (item) this.open.add(item); }
  delete(pointer: string): void { const item = this.item(pointer); if (item) this.open.delete(item); }
  clear(): void { this.open = new WeakSet(); }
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

/** `base`, or `base2`, `base3`… when it is taken: a name formulas can read (`results.base2`). */
export function uniqueBinding(base: string, taken: ReadonlySet<string>): string {
  if (!taken.has(base)) return base;
  for (let n = 2; ; n++) if (!taken.has(`${base}${n}`)) return `${base}${n}`;
}

/** Adds a new behaviour of a trigger kind at the end of an automation (created when missing); returns its pointer. */
export function addRule(model: EntryModel, automationPointer: string, type: Trigger['type'], names: TextNames): string {
  if (model.get(automationPointer) === undefined) model.set(automationPointer, { rules: [] });
  const rule = newRule(type, names);
  const index = model.insert(childPointer(automationPointer, 'rules'), rule);
  return childPointer(childPointer(automationPointer, 'rules'), index);
}

/** Steps that declare something under an internal name other parts refer to. */
const DECLARATIONS = new Set(['counter', 'resource', 'state', 'bindPool']);
/** The field references that name a declaration of the same kind, by the descriptors' `ref`. */
const DECLARED_REFS: Readonly<Record<string, string>> = { counter: 'counter', resource: 'resource', bindPool: 'resource', state: 'state' };

/** Visits every step of a list (nested lists and table rows), not those of a nested automation (an effect's: a source of its own). */
function eachStep(value: Json, visit: (step: Record<string, unknown>) => void): void {
  if (Array.isArray(value)) value.forEach(item => eachStep(item, visit));
  else if (isObject(value)) {
    if (typeof value.type === 'string') visit(value);
    for (const [key, child] of Object.entries(value)) if (key !== 'automation') eachStep(child, visit);
  }
}

const escapeRegExp = (text: string) => text.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

/** A formula text with a resource's or saved value's name replaced (`resources.x`, `resources["x"]`, `state.x`). */
function renameInFormula(text: string, root: 'resources' | 'state', from: string, to: string): string {
  const dotted = new RegExp(`\\b${root}\\.${escapeRegExp(from)}(?![A-Za-z0-9_])`, 'g');
  const bracket = new RegExp(`\\b${root}\\[\\s*${escapeRegExp(JSON.stringify(from))}\\s*\\]`, 'g');
  const dottedTo = /^[A-Za-z_][A-Za-z0-9_]*$/.test(to) ? `${root}.${to}` : `${root}[${JSON.stringify(to)}]`;
  return text.replace(dotted, dottedTo).replace(bracket, `${root}[${JSON.stringify(to)}]`);
}

/**
 * Gives a copied behaviour its own internal names: the behaviour itself and every use, resource, saved value and pool binding it
 * declares get fresh names not used in the entry, and the references inside the copy follow them (a "Use up a use" step, a
 * resource picker, a formula reading the resource or saved value). References to things the copy does not declare keep pointing
 * at the original's. An automation nested in the copy (an effect's "While it lasts") is a source of its own: its names cannot
 * clash with the entry's (the validator accepts the same names in two effects), so it is copied as it is.
 */
export function freshIds(copy: Record<string, unknown>, taken: Set<string>): void {
  const renamed: Record<string, Map<string, string>> = { counter: new Map(), resource: new Map(), state: new Map(), rule: new Map() };
  const rename = (kind: string, old: string): string => {
    const next = uniqueId(old, taken);
    taken.add(next);
    renamed[kind].set(old, next);
    return next;
  };
  const oldRule = typeof copy.id === 'string' ? copy.id : undefined;
  copy.id = randomId();
  if (oldRule) renamed.rule.set(oldRule, copy.id as string);
  eachStep(copy.steps, step => {
    if (DECLARATIONS.has(step.type as string) && typeof step.id === 'string') step.id = rename(DECLARED_REFS[step.type as string], step.id);
  });
  // References inside the copy follow the new names.
  const follow = (value: Json, fields?: Readonly<Record<string, { kind: string; ref?: string; fields?: unknown }>>): void => {
    if (Array.isArray(value)) { value.forEach(item => follow(item, fields)); return; }
    if (!isObject(value)) return;
    const table = typeof value.type === 'string' && Object.hasOwn(STEPS, value.type) ? STEPS[value.type].fields : fields;
    for (const [key, child] of Object.entries(value)) {
      if (key === 'automation') continue;
      const field = table && Object.hasOwn(table, key) ? table[key] : undefined;
      const map = field?.ref ? renamed[field.ref] : undefined;
      if (typeof child === 'string' && map && key !== 'id' && map.has(child)) value[key] = map.get(child);
      else if (Array.isArray(child) && map) value[key] = child.map(item => typeof item === 'string' && map.has(item) ? map.get(item) : item);
      else if (key === 'resource' && typeof child === 'string' && renamed.resource.has(child) && isObject(value) && Object.keys(value).length === 1)
        value[key] = renamed.resource.get(child);
      else if (key === 'expr' && typeof child === 'string') {
        let text = child;
        for (const [from, to] of renamed.resource) text = renameInFormula(text, 'resources', from, to);
        for (const [from, to] of renamed.state) text = renameInFormula(text, 'state', from, to);
        value[key] = text;
      } else follow(child, field?.fields as typeof fields);
    }
  };
  follow(copy.steps);
  for (const key of ['followUp']) if (typeof copy[key] === 'string' && renamed.rule.has(copy[key] as string)) copy[key] = renamed.rule.get(copy[key] as string);
  if (isObject(copy.condition)) follow(copy.condition);
  if (isObject(copy.invite) && Array.isArray(copy.invite.rules))
    copy.invite.rules = copy.invite.rules.map(id => typeof id === 'string' && renamed.rule.has(id) ? renamed.rule.get(id) : id);
}

/** A copy of a behaviour right after it, with its own internal names (`freshIds`). */
export function duplicateRule(model: EntryModel, rulePointer: string): string | undefined {
  const rule = model.get(rulePointer);
  const [listPointer, key] = splitPointer(rulePointer);
  if (!isObject(rule)) return undefined;
  const copy = clone(rule);
  freshIds(copy, usedIds(model.entry));
  const index = model.insert(listPointer, copy, Number(key) + 1);
  return childPointer(listPointer, index);
}

/**
 * The player-visible texts of a behaviour (and of its steps) that contain `name`, by pointer: its "What players see" texts, its
 * description, the steps' text fields (by the descriptors), a question and the label of a resource or an option. Never formulas,
 * internal names or result names, and never a name something is found by: an effect's name and key (formulas and steps find
 * effects by them, such as `hasEffect("…")`), anything inside an effect but its texts, and an option's label that is also its id.
 */
export function textsNaming(rule: Json, name: string, at = ''): string[] {
  if (!name.trim() || !isObject(rule)) return [];
  const found: string[] = [];
  const check = (value: Json, pointer: string) => { if (typeof value === 'string' && value.includes(name)) found.push(pointer); };
  const fieldsOf = (field: FieldDescriptor): FieldTable | undefined => field.fields ?? (field.shape ? SHAPES[field.shape].fields : undefined);
  const LABELS = new Set(['prompt', 'label']);
  const visitFields = (value: Json, pointer: string, fields: FieldTable, inEffect = false): void => {
    if (!isObject(value)) return;
    for (const [key, field] of Object.entries(fields)) {
      if (!Object.hasOwn(value, key)) continue;
      const child = value[key];
      const at = childPointer(pointer, key);
      const effect = inEffect || field.kind === 'effect' || field.shape === 'effect';
      // A label that is also the option's id would no longer match what later steps check for.
      const identity = key === 'label' && value.id === child;
      if (field.kind === 'text') check(child, at);
      else if (field.kind === 'name') { if (!inEffect && LABELS.has(key) && !field.ref && !field.advanced && !identity) check(child, at); }
      else if (field.kind === 'list' && field.item === 'text' && Array.isArray(child)) child.forEach((item, i) => check(item, childPointer(at, i)));
      else if (field.kind === 'steps') visitSteps(child, at);
      else if (field.kind === 'automation') continue;
      else if (fieldsOf(field)) {
        if (Array.isArray(child)) child.forEach((item, i) => visitFields(item, childPointer(at, i), fieldsOf(field)!, effect));
        else visitFields(child, at, fieldsOf(field)!, effect);
      }
    }
  };
  const visitSteps = (value: Json, pointer: string): void => {
    if (!Array.isArray(value)) return;
    value.forEach((step, i) => {
      if (isObject(step) && typeof step.type === 'string' && Object.hasOwn(STEPS, step.type))
        visitFields(step, childPointer(pointer, i), STEPS[step.type].fields);
    });
  };
  visitFields(rule.texts, `${at}/texts`, SHAPES.texts.fields);
  check(rule.description, `${at}/description`);
  visitSteps(rule.steps, `${at}/steps`);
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
  // Task CE7: a result name is read by later steps of the same behaviour, so it is unique there (another behaviour's steps
  // cannot read it), and stays a valid name for formulas (`targets2`, not `targets-2`).
  const owner = ruleOfStep(`${listPointer}/`);
  const results = resultNames(owner ? model.get(owner) : model.entry);
  if (type === 'choose' && Array.isArray(step.options)) {
    // Options are named in later formulas; keep the defaults' names (the GM may rename them in "More settings").
    step.as = uniqueBinding(String(step.as ?? 'choice'), results);
  } else if (typeof step.as === 'string') step.as = uniqueBinding(step.as, results);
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
