// Task CE4: the editor's checks (docs/CATALOG_EDITOR.md, principle 6). The game's own validator runs on the entry after every change
// (the same `validateCatalog` the sheet and the host use, on a catalog holding just this entry); its JSON Pointer diagnostics, and
// the host's when it refuses a save (CE3, entry-relative), are mapped to the behaviour and step they point at and said in plain
// words. The technical message is kept for the expert view. Errors block Save; warnings do not.

import { isObject } from '../core/util/json';
import { CatalogValidationError, type Diagnostic } from '../automation-v2/diagnostics';
import type { Rule } from '../automation-v2/schema';
import { validateCatalog } from '../automation-v2/validate';
import { SHAPES, STEPS } from './descriptors';
import { CHECK_PLACES, CHECK_WORDS, EDITOR_WORDS, PART_WORDS, words } from './editor-words';
import { automationSources, childPointer, duplicateRule, EntryModel, getAt, pointerKeys, sourceOf, splitPointer, type Json } from './model';
import { partProblems } from './parts';
import { requiredTextFields } from './player-texts';
import type { TextNames } from '../automation-v2/required-texts';
import type { FieldDescriptor } from './types';

export interface CheckFix { label: string; pointer: string; value: Json }

export interface Check {
  severity: 'error' | 'warning';
  /** Entry-relative JSON Pointer the problem is at. */
  pointer: string;
  /** Where, in words: "“Cruel Precision” › step 2, Add to the roll". */
  place: string;
  /** What, in words. */
  message: string;
  /** The validator's own message and path (expert view only). */
  technical?: string;
  /** The automation, behaviour and innermost step the problem lies in (for "Go to the step"). */
  source?: string;
  rule?: string;
  step?: string;
  fix?: CheckFix;
  /** A one-click fix that does more than set a value here (paired-links.ts: write the other entry). */
  action?: { label: string; run: () => unknown };
}

const ENTRY_PREFIX = /^\/entries\/0(?=\/|$)/;

/** The validator's diagnostics of one entry, with entry-relative paths (empty when it is valid). */
export function validateEntry(category: string, entry: Json): Diagnostic[] {
  try {
    validateCatalog({ format: 'dmmap-daggerheart', version: 2, category, entries: [entry] });
    return [];
  } catch (error) {
    if (!(error instanceof CatalogValidationError)) {
      return [{ path: '', code: 'other', message: (error as Error).message }];
    }
    return error.diagnostics.map(diagnostic => ({ ...diagnostic, path: diagnostic.path.replace(ENTRY_PREFIX, '') }));
  }
}

const STEP_LISTS = new Set(['steps', 'then', 'else']);

interface Located { rule?: string; step?: string; place: string; field?: string }

/** The behaviour, step and field a pointer lies in, with the place in words. */
function locate(entry: Json, pointer: string): Located {
  const keys = pointerKeys(pointer);
  const parts: string[] = [];
  let at = '';
  let rule: string | undefined;
  let step: string | undefined;
  let fieldOwner: Readonly<Record<string, FieldDescriptor>> | undefined;
  let field: string | undefined;
  for (let i = 0; i < keys.length; i++) {
    const key = keys[i];
    const next = keys[i + 1];
    at = childPointer(at, key);
    if (key === 'rules' && next !== undefined && /^\d+$/.test(next)) {
      at = childPointer(at, next);
      i++;
      rule = at;
      step = undefined;
      const value = getAt(entry, at);
      const label = isObject(value) && typeof value.label === 'string' && value.label.trim() ? value.label
        : words(EDITOR_WORDS.behaviourNumber, { n: Number(next) + 1 });
      parts.push(words(CHECK_PLACES.behaviour, { label }));
      fieldOwner = SHAPES.rule.fields;
      field = undefined;
      continue;
    }
    if (STEP_LISTS.has(key) && rule && next !== undefined && /^\d+$/.test(next)) {
      at = childPointer(at, next);
      i++;
      step = at;
      const value = getAt(entry, at);
      const type = isObject(value) && typeof value.type === 'string' ? value.type : '';
      const descriptor = Object.hasOwn(STEPS, type) ? STEPS[type] : undefined;
      parts.push(words(CHECK_PLACES.step, { n: Number(next) + 1, name: descriptor?.name ?? EDITOR_WORDS.custom }));
      fieldOwner = descriptor?.fields;
      field = undefined;
      continue;
    }
    if (fieldOwner) {
      // The field right below the behaviour or step names the problem ("What players see" names its own field).
      if (key === 'texts' && rule && !step && next !== undefined) field = Object.hasOwn(SHAPES.texts.fields, next) ? SHAPES.texts.fields[next].name : undefined;
      else field = Object.hasOwn(fieldOwner, key) ? fieldOwner[key].name : undefined;
      fieldOwner = undefined;
    }
  }
  const place = parts.length ? parts.reduce((outer, inner) => words(CHECK_PLACES.inside, { outer, inner })) : CHECK_PLACES.entry;
  return { rule, step, place, field };
}

/** A suggested text for a missing required text (the prefill the generators would write), if there is one. */
function textFix(entry: Json, pointer: string, rule: string | undefined, names: (source: string) => TextNames): CheckFix | undefined {
  if (!rule) return undefined;
  const value = getAt(entry, rule);
  if (!isObject(value) || !isObject(value.trigger) || !Array.isArray(value.steps)) return undefined;
  const source = sourceOf(rule) ?? '/automation';
  let fields;
  try {
    fields = requiredTextFields(value as unknown as Rule, names(source));
  } catch {
    return undefined;
  }
  const found = fields.find(item => rule + item.pointer === pointer);
  if (!found || !found.value.trim()) return undefined;
  return { label: words(EDITOR_WORDS.suggestion, { text: found.value }), pointer, value: found.value };
}

/** One diagnostic as a check in words. */
export function describeDiagnostic(entry: Json, diagnostic: Diagnostic, names?: (source: string) => TextNames): Check {
  const pointer = diagnostic.path;
  const located = locate(entry, pointer);
  let message = CHECK_WORDS[diagnostic.code] ?? CHECK_WORDS.other;
  if (diagnostic.code === 'texts') message = EDITOR_WORDS.textEmpty;
  const place = located.field ? words(CHECK_PLACES.field, { place: located.place, field: located.field }) : located.place;
  const check: Check = {
    severity: 'error', pointer, place, message,
    technical: words(EDITOR_WORDS.technical, { message: diagnostic.message, path: pointer || '/' }),
    ...located.rule && { rule: located.rule }, ...located.step && { step: located.step },
  };
  const source = sourceOf(pointer);
  if (source) check.source = source;
  if (diagnostic.code === 'texts' && names) {
    const fix = textFix(entry, pointer, located.rule, names);
    if (fix) check.fix = fix;
  }
  return check;
}

/** Warnings of the editor's own: behaviours that do nothing yet. */
function warnings(entry: Record<string, unknown>): Check[] {
  const found: Check[] = [];
  for (const source of automationSources(entry)) {
    const automation = getAt(entry, source.pointer);
    if (!isObject(automation) || !Array.isArray(automation.rules)) continue;
    automation.rules.forEach((rule, i) => {
      if (!isObject(rule) || Array.isArray(rule.steps) && rule.steps.length) return;
      const pointer = childPointer(childPointer(source.pointer, 'rules'), i);
      found.push({ severity: 'warning', pointer, place: locate(entry, pointer).place, message: CHECK_PLACES.noSteps, source: source.pointer, rule: pointer });
    });
  }
  return found;
}

/** Task CE7: a feature or spell needs the name and the text players see (a new one starts without them). */
function partChecks(category: string, entry: Record<string, unknown>): Check[] {
  return partProblems(category, entry).map(problem => {
    const part = getAt(entry, problem.part);
    const number = words(problem.list === 'spells' ? PART_WORDS.spellNumber : PART_WORDS.featureNumber, { n: problem.index + 1 });
    const name = isObject(part) && typeof part.name === 'string' && part.name.trim() ? words(CHECK_PLACES.behaviour, { label: part.name })
      : problem.list === 'feature' ? EDITOR_WORDS.feature : number;
    return { severity: 'error' as const, pointer: problem.pointer, place: name,
      message: problem.field === 'name' ? PART_WORDS.nameMissing : PART_WORDS.textMissing };
  });
}

/** Every check of an entry: the editor's part checks and the validator's errors (one per place), then the editor's warnings. */
export function entryChecks(category: string, entry: Record<string, unknown>, names?: (source: string) => TextNames): Check[] {
  const seen = new Set<string>();
  const errors: Check[] = partChecks(category, entry);
  const parts = new Set(errors.map(check => check.pointer));
  for (const diagnostic of validateEntry(category, entry)) {
    if (parts.has(diagnostic.path)) continue;
    const check = describeDiagnostic(entry, diagnostic, names);
    const key = `${check.pointer}|${check.message}`;
    if (seen.has(key)) continue;
    seen.add(key);
    errors.push(check);
  }
  return [...errors, ...warnings(entry)];
}

/** The host's save diagnostics (CE3: `{entryId, entryName, path, message}`, paths inside the entry) as checks. */
export function hostChecks(entry: Record<string, unknown>, diagnostics: unknown, names?: (source: string) => TextNames): Check[] {
  if (!Array.isArray(diagnostics)) return [];
  return diagnostics.filter(isObject).map(item => describeDiagnostic(entry, {
    path: typeof item.path === 'string' ? item.path : '', code: typeof item.code === 'string' ? item.code : 'other',
    message: typeof item.message === 'string' ? item.message : '',
  }, names));
}

/** The step pointers from the outermost to the innermost that hold `pointer` (to open them for "Go to the step"). */
export function stepChain(pointer: string): string[] {
  const chain: string[] = [];
  const keys = pointerKeys(pointer);
  let at = '';
  for (let i = 0; i < keys.length; i++) {
    at = childPointer(at, keys[i]);
    if ((STEP_LISTS.has(keys[i]) || keys[i] === 'rules') && i + 1 < keys.length && /^\d+$/.test(keys[i + 1])) {
      at = childPointer(at, keys[++i]);
      if (keys[i - 1] !== 'rules') chain.push(at);
    }
  }
  return chain;
}

/**
 * Why a behaviour cannot be duplicated, or undefined when it can: the copy (with its own internal names, `freshIds`) is checked by
 * the validator. A behaviour that sets up something an entry has only once (a companion, a death move, a creation step, a binding
 * of a shared pool, a form) cannot be copied; an entry that already has problems is not judged by them.
 */
export function duplicateProblem(model: EntryModel, rulePointer: string): string | undefined {
  if (validateEntry(model.category, model.entry).length) return undefined;
  const trial = new EntryModel(model.category, model.id, model.revision, model.entry);
  if (!duplicateRule(trial, rulePointer)) return undefined;
  return validateEntry(trial.category, trial.entry).length ? EDITOR_WORDS.duplicateBlocked : undefined;
}

export { splitPointer };
