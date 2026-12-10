// The controls of a step's fields, generated from the descriptors (docs/CATALOG_EDITOR.md, principles 2 and 3): number
// sources (a fixed number, based on…, dice, an expert formula), dice pickers, resource pickers, dropdowns with plain labels,
// switches, texts, lists and groups. Each control reads and writes one JSON Pointer of the entry through the model; it writes only
// when the GM changes it, so drawing a screen never changes the entry. What a control cannot show (an unusual formula, an unknown
// value) is kept verbatim as a "custom" chip, read out in words where possible and editable in expert view.

import { button, el } from '../core/dom';
import { isObject } from '../core/util/json';
import { parseSyntax } from './expression-syntax';
import {
  buildCharacter, buildCharacterList, buildNumber, describeCondition, parseCharacter, parseCharacterList, describeFormula, describeNumber, offeredQuantities, parseNumber,
  type FormulaNames, type FormulaPlace, type Namer, type NumberPattern, type Quantity,
} from './expressions';
import { CHARACTER_WORDS, NUMBER_KINDS } from './expression-words';
import { characterScope } from './characters';
import { DURATION_OPTIONS, PERIOD_OPTIONS, SHAPES, STARTER_TEXTS, TRACK_OPTIONS, TRIGGERS, VALUE_WORDS } from './descriptors';
import { EDITOR_WORDS, words } from './editor-words';
import { placementProblem, type StepPlace } from './contexts';
import { childPointer, splitPointer, type EntryModel, type Json } from './model';
import { mixedKey, rollTarget, usesWords, type SummaryNames } from './summary';
import type { ChoiceOption, FieldDescriptor, FieldTable } from './types';
import { focusKey, row, select } from './ui';
import { capitalize } from '../core/util/format';

/** What every control needs: the model, the view, the names of the automation being edited and where its formulas run. */
export interface FieldContext {
  model: EntryModel;
  expert: boolean;
  /** Turns the expert view on (a custom value's "Open in expert view"). */
  setExpert(on: boolean): void;
  names: SummaryNames;
  /** Where the current behaviour's formulas run (for the "based on…" choices). */
  place: FormulaPlace;
  /** Where its steps run (for choices allowed only in some behaviours). */
  where?: StepPlace;
  /** Draws a nested step list, a condition and a nested automation (the automation screen provides them). */
  steps(listPointer: string): HTMLElement;
  condition(pointer: string, label: string): HTMLElement;
  automation(pointer: string): HTMLElement;
  /** Draws the screen again (after a change the open controls cannot show by themselves). */
  refresh(): void;
}


/** Names things by their labels, never by internal names (the summary's own rules). */
export function namer(names: SummaryNames): Namer {
  return {
    resource: id => names.resources[id] ? `“${names.resources[id]}”` : Object.hasOwn(names.resources, id) ? VALUE_WORDS.sharedPool : VALUE_WORDS.ownResource,
    state: id => names.states[id] ? `“${names.states[id]}”` : VALUE_WORDS.savedValue,
    effect: key => names.effects[key] ? `“${names.effects[key]}”` : VALUE_WORDS.effect,
  };
}

export function formulaNames(names: SummaryNames): FormulaNames {
  return { resources: names.resources, states: names.states, effects: names.effects, results: names.results, choices: names.choices, options: names.options };
}

/** A formula in words, or "a custom formula" (never the formula itself in the normal view). */
export function formulaWords(expr: string, names: SummaryNames): string {
  if (!expr.trim()) return VALUE_WORDS.custom;
  return describeFormula(expr, formulaNames(names), namer(names)) ?? VALUE_WORDS.longFormula;
}

/** Whether a formula text can be read at all (the validator checks the rest). */
export function readableFormula(text: string): boolean {
  try {
    parseSyntax(text);
    return true;
  } catch {
    return false;
  }
}

/** A formula stored the way the old value stored it: `{expr}` or a bare text. */
function storeFormula(old: Json, text: string): Json {
  return typeof old === 'string' ? text : { expr: text };
}

const formulaText = (value: Json): string | undefined =>
  typeof value === 'string' ? value : isObject(value) && typeof value.expr === 'string' ? value.expr : undefined;

/** A kept value the editor cannot show: its words, and its formula in expert view. */
function customChip(ctx: FieldContext, pointer: string, label: string, text: string): HTMLElement {
  const box = el('div', { class: 'ee-custom' });
  box.append(el('span', { class: 'ee-chip' }, words(EDITOR_WORDS.customFormula, { words: text })));
  if (ctx.expert) {
    const value = ctx.model.get(pointer);
    const expr = formulaText(value);
    if (expr !== undefined) box.append(formulaInput(ctx, pointer, label));
    else box.append(el('small', { class: 'ee-help' }, EDITOR_WORDS.customKept));
  } else box.append(button(EDITOR_WORDS.openInExpert, () => ctx.setExpert(true), { class: 'link' }));
  return box;
}

/** An expert formula input: written when it can be read, marked otherwise (nothing unreadable is written). */
export function formulaInput(ctx: FieldContext, pointer: string, label: string, optional = true): HTMLElement {
  const value = ctx.model.get(pointer);
  const input = focusKey(el('input', { type: 'text', class: 'ee-formula', value: formulaText(value) ?? '' }), `${pointer}#formula`);
  input.setAttribute('aria-label', `${label} (${EDITOR_WORDS.expertFormula})`);
  input.spellcheck = false;
  const problem = el('small', { class: 'ee-help ee-invalid-note' });
  input.addEventListener('input', () => {
    const text = input.value.trim();
    if (!text) {
      problem.textContent = '';
      input.classList.remove('invalid');
      if (optional) ctx.model.set(pointer, undefined);
      return;
    }
    const ok = readableFormula(text);
    input.classList.toggle('invalid', !ok);
    problem.textContent = ok ? '' : EDITOR_WORDS.formulaInvalid;
    if (ok) ctx.model.set(pointer, storeFormula(ctx.model.get(pointer), text));
  });
  return el('div', { class: 'ee-formula-box' }, input, problem);
}

// ------------------------------------------------------------------------------------------------------------ numbers

/** A plain number input; empty removes an optional value. */
export function plainNumber(ctx: FieldContext, pointer: string, label: string, whole = false): HTMLInputElement {
  const value = ctx.model.get(pointer);
  const input = focusKey(el('input', { type: 'number', class: 'ee-number', value: typeof value === 'number' ? String(value) : '' }), pointer);
  input.setAttribute('aria-label', label);
  input.step = whole ? '1' : 'any';
  input.addEventListener('input', () => {
    const raw = input.value.trim();
    if (raw === '') { input.classList.remove('invalid'); ctx.model.set(pointer, undefined); return; }
    const number = Number(raw);
    const ok = Number.isFinite(number) && (!whole || Number.isInteger(number));
    input.classList.toggle('invalid', !ok);
    if (ok) ctx.model.set(pointer, number);
  });
  return input;
}

type Simple = { of: Quantity; times: number; plus: number };

/** A "based on…" number the simple controls can show: a quantity, times a number, plus a number. */
function simpleBased(pattern: NumberPattern): Simple | undefined {
  if (pattern.kind !== 'based' || pattern.wrap) return undefined;
  let times = 1;
  let plus = 0;
  let stage = 0;
  for (const step of pattern.steps) {
    if (step.wrap || step.valueWrap || ('before' in step && step.before)) return undefined;
    if (step.op === 'times' && stage === 0) { times = step.value; stage = 1; continue; }
    if ((step.op === 'plus' || step.op === 'minus') && stage < 2) { plus = step.op === 'plus' ? step.value : -step.value; stage = 2; continue; }
    return undefined;
  }
  return { of: pattern.of, times, plus };
}

function basedPattern(simple: Simple): NumberPattern {
  const steps: Extract<NumberPattern, { kind: 'based' }>['steps'] = [];
  if (simple.times !== 1) steps.push({ op: 'times', value: simple.times });
  if (simple.plus > 0) steps.push({ op: 'plus', value: simple.plus });
  if (simple.plus < 0) steps.push({ op: 'minus', value: -simple.plus });
  return { kind: 'based', of: simple.of, steps };
}

/** Identity of a quantity regardless of its wrapping. */
export const quantityKey = (quantity: Quantity) => JSON.stringify({ ...quantity, wrap: undefined });

function quantityLabel(quantity: Quantity, names: SummaryNames): string {
  return capitalize(describeNumber({ kind: 'based', of: quantity, steps: [] }, formulaNames(names), namer(names)) ?? VALUE_WORDS.custom);
}

const offeredCache = new Map<string, Quantity[]>();
/** `offeredQuantities`, remembered per place (it runs the type checker on every candidate). */
export function offeredAt(place: FormulaPlace): Quantity[] {
  const key = JSON.stringify(place);
  let list = offeredCache.get(key);
  if (!list) {
    if (offeredCache.size > 200) offeredCache.clear();
    offeredCache.set(key, list = offeredQuantities(place));
  }
  return list;
}

/** Quantities that need a name typed in (a domain, a training option) are not offered as plain choices. */
const NAMED = new Set(['domainCards', 'training', 'rollRecord']);

/**
 * A number source (principle 3): a fixed number, "based on…" a quantity (with a multiplier and an extra), or an expert formula;
 * a formula no pattern matches is a custom chip. Extra fixed choices of the field (such as "all") are offered too.
 */
export function numberControl(ctx: FieldContext, pointer: string, field: Pick<FieldDescriptor, 'name' | 'options'>): HTMLElement {
  const value = ctx.model.get(pointer);
  const box = el('div', { class: 'ee-number-source' });
  const extra = (field.options ?? []).find(option => option.value === value);
  const formula = value === undefined || extra ? undefined : parseNumber(value);
  const kind = value === undefined ? 'unset' : extra ? `option:${String(extra.value)}`
    : formula!.pattern.kind === 'custom' && formula!.original !== undefined ? 'custom' : formula!.pattern.kind === 'pick' ? 'based' : formula!.pattern.kind;
  const options = [
    ...value === undefined ? [{ value: 'unset', label: EDITOR_WORDS.notSet }] : [],
    { value: 'fixed', label: NUMBER_KINDS.fixed.name },
    { value: 'based', label: NUMBER_KINDS.based.name },
    ...kind === 'choice' ? [{ value: 'choice', label: NUMBER_KINDS.choice.name }] : [],
    ...(field.options ?? []).map(option => ({ value: `option:${String(option.value)}`, label: option.label })),
    { value: 'custom', label: EDITOR_WORDS.expertFormula },
  ];
  const source = focusKey(select(options, kind, `${field.name}: ${EDITOR_WORDS.howMuch}`), `${pointer}#source`);
  box.append(source);
  source.addEventListener('change', () => {
    const next = source.value;
    const current = ctx.model.get(pointer);
    const old = current === undefined ? undefined : parseNumber(current);
    const form = old?.form ?? 'plain';
    if (next === 'fixed') ctx.model.set(pointer, 1, true);
    else if (next === 'based') {
      const first = offeredAt(ctx.place).find(quantity => !NAMED.has(quantity.kind)) ?? { kind: 'level' } as Quantity;
      ctx.model.set(pointer, buildNumber({ pattern: basedPattern({ of: first, times: 1, plus: 0 }), form: form === 'plain' ? 'expr' : form }), true);
    } else if (next.startsWith('option:')) {
      const option = (field.options ?? []).find(item => `option:${String(item.value)}` === next);
      if (option) ctx.model.set(pointer, option.value, true);
    } else if (next === 'custom') {
      const text = current === undefined ? '0' : formulaText(current) ?? (typeof current === 'number' ? String(current) : '0');
      ctx.model.set(pointer, typeof current === 'string' ? text : { expr: text }, true);
      ctx.setExpert(true);
    }
  });
  if (value === undefined || extra) return box;
  const pattern = formula!.pattern;
  if (pattern.kind === 'fixed' && !pattern.wrap) {
    const input = focusKey(el('input', { type: 'number', class: 'ee-number', value: String(pattern.value) }), pointer);
    input.setAttribute('aria-label', field.name);
    input.step = 'any';
    input.addEventListener('input', () => {
      const number = Number(input.value);
      const ok = input.value.trim() !== '' && Number.isFinite(number);
      input.classList.toggle('invalid', !ok);
      if (ok) ctx.model.set(pointer, buildNumber({ pattern: { kind: 'fixed', value: number }, form: formula!.form }));
    });
    box.append(input);
    return box;
  }
  const form = formula!.form === 'plain' ? 'expr' as const : formula!.form;
  if (pattern.kind === 'pick' && pickEditable(pattern)) {
    box.append(pickSelect(ctx, pointer, field, pattern.name, form), pickRows(ctx, pointer, field, pattern, form));
    return box;
  }
  const simple = simpleBased(pattern);
  if (simple) {
    const offered = offeredAt(ctx.place).filter(quantity => !NAMED.has(quantity.kind));
    const list = offered.some(quantity => quantityKey(quantity) === quantityKey(simple.of)) ? offered : [simple.of, ...offered];
    const picks = pickChoices(ctx);
    const quantity = focusKey(select([...list.map(item => ({ value: quantityKey(item), label: quantityLabel(item, ctx.names) })), ...picks],
      quantityKey(simple.of), `${field.name}: ${NUMBER_KINDS.based.name}`), `${pointer}#of`);
    const times = el('input', { type: 'number', class: 'ee-number ee-small', value: String(simple.times) });
    times.setAttribute('aria-label', `${field.name}: ${EDITOR_WORDS.timesLabel}`);
    times.step = 'any';
    const plus = el('input', { type: 'number', class: 'ee-number ee-small', value: String(simple.plus) });
    plus.setAttribute('aria-label', `${field.name}: ${EDITOR_WORDS.plusLabel}`);
    plus.step = 'any';
    focusKey(times, `${pointer}#times`);
    focusKey(plus, `${pointer}#plus`);
    const write = () => {
      const of = list.find(item => quantityKey(item) === quantity.value) ?? simple.of;
      const timesValue = Number(times.value);
      const plusValue = Number(plus.value);
      const ok = times.value.trim() !== '' && Number.isFinite(timesValue) && plus.value.trim() !== '' && Number.isFinite(plusValue);
      times.classList.toggle('invalid', !(times.value.trim() !== '' && Number.isFinite(timesValue)));
      plus.classList.toggle('invalid', !(plus.value.trim() !== '' && Number.isFinite(plusValue)));
      if (!ok) return;
      // The quantity keeps how it was written ("before bonuses", a bracketed name) when it stays the same.
      const kept = quantityKey(of) === quantityKey(simple.of) ? simple.of : of;
      ctx.model.set(pointer, buildNumber({ pattern: basedPattern({ of: kept, times: timesValue, plus: plusValue }), form: formula!.form === 'plain' ? 'expr' : formula!.form }));
    };
    quantity.addEventListener('change', () => {
      // "The option picked…": one number per option of that earlier step, each the number so far.
      if (quantity.value.startsWith('pick:')) {
        const name = quantity.value.slice('pick:'.length);
        const ids = Object.keys(ctx.names.choices[name] ?? {});
        const value = basedPattern(simple);
        ctx.model.set(pointer, buildNumber({ pattern: { kind: 'pick', name, fallback: ids[0], otherwise: value,
          cases: ids.slice(0, -1).map(option => ({ option, value })) }, form }), true);
      } else write();
    });
    times.addEventListener('input', write);
    plus.addEventListener('input', write);
    box.append(quantity, el('span', { class: 'ee-op' }, EDITOR_WORDS.times), times, el('span', { class: 'ee-op' }, EDITOR_WORDS.plus), plus);
    return box;
  }
  const text = describeNumber(pattern, formulaNames(ctx.names), namer(ctx.names)) ?? formulaWords(formulaText(value) ?? '', ctx.names);
  box.append(customChip(ctx, pointer, field.name, text));
  return box;
}

// ------------------------------------------------------------------------------------------------------- the option picked

type PickPattern = Extract<NumberPattern, { kind: 'pick' }>;
const plainValue = (value: NumberPattern) => value.kind === 'fixed' && !value.wrap || value.kind === 'based' && !value.wrap && !value.steps.length;
const pickEditable = (pattern: PickPattern) => !pattern.wrap && [...pattern.cases.map(item => item.value), pattern.otherwise].every(plainValue);

/** "The option picked (Finesse, Agility)" entries for the earlier picks of this behaviour (two or more options each). */
function pickChoices(ctx: FieldContext): Array<{ value: string; label: string }> {
  return Object.entries(ctx.names.choices).filter(([name, options]) => Object.hasOwn(ctx.place.results ?? {}, name) && Object.keys(options).length > 1)
    .map(([name, options]) => ({ value: `pick:${name}`, label: words(EDITOR_WORDS.pickedQuantity, { options: Object.values(options).join(', ') }) }));
}

/** The "based on…" dropdown of a pick: the pick itself, or any quantity (which replaces the pick). */
function pickSelect(ctx: FieldContext, pointer: string, field: Pick<FieldDescriptor, 'name'>, name: string, form: 'text' | 'expr'): HTMLElement {
  const offered = offeredAt(ctx.place).filter(quantity => !NAMED.has(quantity.kind));
  const picks = pickChoices(ctx);
  const own = `pick:${name}`;
  if (!picks.some(item => item.value === own)) picks.unshift({ value: own, label: words(EDITOR_WORDS.pickedQuantity, { options: Object.values(ctx.names.choices[name] ?? {}).join(', ') || name }) });
  const control = focusKey(select([...picks, ...offered.map(item => ({ value: quantityKey(item), label: quantityLabel(item, ctx.names) }))], own,
    `${field.name}: ${NUMBER_KINDS.based.name}`), `${pointer}#of`);
  control.addEventListener('change', () => {
    const quantity = offered.find(item => quantityKey(item) === control.value);
    if (quantity) ctx.model.set(pointer, buildNumber({ pattern: basedPattern({ of: quantity, times: 1, plus: 0 }), form }), true);
  });
  return control;
}

/** One row per option: "If “Finesse” is picked: [your Finesse]", and "Otherwise". */
function pickRows(ctx: FieldContext, pointer: string, field: Pick<FieldDescriptor, 'name'>, pattern: PickPattern, form: 'text' | 'expr'): HTMLElement {
  const box = el('div', { class: 'ee-pick-rows' });
  const offered = offeredAt(ctx.place).filter(quantity => !NAMED.has(quantity.kind));
  let current = pattern;
  const labels = ctx.names.choices[pattern.name] ?? {};
  const write = (next: PickPattern, structural: boolean) => { current = next; ctx.model.set(pointer, buildNumber({ pattern: next, form }), structural); };
  const valueControl = (value: NumberPattern, label: string, key: string, set: (value: NumberPattern) => PickPattern): HTMLElement => {
    const of = value.kind === 'based' ? value.of : undefined;
    const list = of && !offered.some(item => quantityKey(item) === quantityKey(of)) ? [of, ...offered] : offered;
    const kind = focusKey(select([{ value: 'fixed', label: NUMBER_KINDS.fixed.name }, ...list.map(item => ({ value: quantityKey(item), label: quantityLabel(item, ctx.names) }))],
      of ? quantityKey(of) : 'fixed', `${field.name}: ${label}`), `${pointer}#${key}`);
    kind.addEventListener('change', () => {
      const quantity = list.find(item => quantityKey(item) === kind.value);
      write(set(quantity ? { kind: 'based', of: quantity, steps: [] } : { kind: 'fixed', value: 1 }), true);
    });
    const parts: HTMLElement[] = [kind];
    if (value.kind === 'fixed') {
      const input = focusKey(el('input', { type: 'number', class: 'ee-number ee-small', value: String(value.value) }), `${pointer}#${key}-n`);
      input.setAttribute('aria-label', `${field.name}: ${label}`);
      input.step = 'any';
      input.addEventListener('input', () => {
        const n = Number(input.value);
        const ok = input.value.trim() !== '' && Number.isFinite(n);
        input.classList.toggle('invalid', !ok);
        if (ok) write(set({ kind: 'fixed', value: n }), false);
      });
      parts.push(input);
    }
    return row(label, el('div', { class: 'ee-inline' }, ...parts));
  };
  pattern.cases.forEach((item, i) => {
    const label = words(EDITOR_WORDS.pickedCase, { option: `“${labels[item.option] ?? item.option}”` });
    box.append(valueControl(item.value, label, `case${i}`, value => ({ ...current, cases: current.cases.map((entry, j) => j === i ? { ...entry, value } : entry) })));
  });
  box.append(valueControl(pattern.otherwise, EDITOR_WORDS.pickedOtherwise, 'otherwise', value => ({ ...current, otherwise: value })));
  return box;
}

// ------------------------------------------------------------------------------------------------------------ dice

const SIDES = [4, 6, 8, 10, 12, 20, 100];

/** A dice picker: how many, the die size and a bonus; dice worked out by formulas fall back to a number source each. */
export function diceControl(ctx: FieldContext, pointer: string, field: FieldDescriptor): HTMLElement {
  const value = ctx.model.get(pointer);
  const box = el('div', { class: 'ee-dice' });
  if (value === undefined) {
    box.append(el('span', { class: 'ee-muted' }, EDITOR_WORDS.notSet),
      button(EDITOR_WORDS.add, () => ctx.model.set(pointer, { count: 1, sides: 6 }, true), { ariaLabel: `${EDITOR_WORDS.add}: ${field.name}` }));
    return box;
  }
  if (!isObject(value)) return customChip(ctx, pointer, field.name, VALUE_WORDS.diceFormula);
  const fields: FieldTable = field.shape ? SHAPES[field.shape].fields : SHAPES.dice.fields;
  if (typeof value.count === 'number' && typeof value.sides === 'number' && (value.bonus === undefined || typeof value.bonus === 'number')) {
    const count = plainNumber(ctx, childPointer(pointer, 'count'), `${field.name}: ${EDITOR_WORDS.diceCount}`, true);
    count.classList.add('ee-small');
    const sides = focusKey(select([...new Set([...SIDES, value.sides])].map(n => ({ value: String(n), label: `d${n}` })), String(value.sides),
      `${field.name}: ${EDITOR_WORDS.diceSides}`), childPointer(pointer, 'sides'));
    sides.addEventListener('change', () => ctx.model.set(childPointer(pointer, 'sides'), Number(sides.value)));
    const bonus = plainNumber(ctx, childPointer(pointer, 'bonus'), `${field.name}: ${EDITOR_WORDS.diceBonus}`);
    bonus.classList.add('ee-small');
    box.append(count, sides, el('span', { class: 'ee-op' }, EDITOR_WORDS.plus), bonus);
    for (const [key, sub] of Object.entries(fields)) if (!['count', 'sides', 'bonus'].includes(key)) box.append(fieldControl(ctx, childPointer(pointer, key), sub));
  } else {
    for (const [key, sub] of Object.entries(fields)) box.append(fieldControl(ctx, childPointer(pointer, key), sub));
  }
  box.append(button(EDITOR_WORDS.clear, () => ctx.model.set(pointer, undefined, true), { class: 'link', ariaLabel: `${EDITOR_WORDS.clear}: ${field.name}` }));
  return box;
}

// ------------------------------------------------------------------------------------------------------------ choices

/** A resource picker: Hope, Stress, HP, Armor, gold… or a resource of this entry. */
export function resourceControl(ctx: FieldContext, pointer: string, field: FieldDescriptor): HTMLElement {
  const value = ctx.model.get(pointer);
  const current = isObject(value) && typeof value.track === 'string' ? `track:${value.track}`
    : isObject(value) && typeof value.resource === 'string' ? `resource:${value.resource}` : value === undefined ? 'unset' : 'custom';
  if (current === 'custom') return customChip(ctx, pointer, field.name, formulaWords(formulaText(value) ?? '', ctx.names));
  const options = [
    ...current === 'unset' ? [{ value: 'unset', label: EDITOR_WORDS.notSet }] : [],
    ...TRACK_OPTIONS.map(option => ({ value: `track:${String(option.value)}`, label: option.label })),
    ...Object.entries(ctx.names.resources).map(([id, label]) => ({ value: `resource:${id}`, label: label ? `“${label}”` : VALUE_WORDS.sharedPool })),
  ];
  if (current.startsWith('resource:') && !options.some(option => option.value === current))
    options.push({ value: current, label: VALUE_WORDS.ownResource });
  const control = focusKey(select(options, current, field.name), pointer);
  control.addEventListener('change', () => {
    const [kind, id] = [control.value.slice(0, control.value.indexOf(':')), control.value.slice(control.value.indexOf(':') + 1)];
    if (kind === 'track') ctx.model.set(pointer, { track: id });
    else if (kind === 'resource') ctx.model.set(pointer, { resource: id });
  });
  return control;
}

/**
 * A dropdown of plain labels; a value it does not know is kept and offered as "custom". `unset` words the choice of a field that
 * is not set (what the game does then, such as "you make"), instead of "not set".
 */
export function choiceControl(ctx: FieldContext, pointer: string, field: FieldDescriptor, options: readonly ChoiceOption[] = field.options ?? [],
  unset: string = EDITOR_WORDS.notSet): HTMLElement {
  const value = ctx.model.get(pointer);
  if (value !== undefined && typeof value !== 'string' && typeof value !== 'number' && typeof value !== 'boolean')
    return customChip(ctx, pointer, field.name, VALUE_WORDS.custom);
  const key = (item: unknown) => `${typeof item}:${String(item)}`;
  const list = options.map(option => {
    const problem = option.placement && ctx.where ? placementProblem(option.placement, ctx.where) : undefined;
    return { value: key(option.value), label: option.label, ...problem && { disabled: option.value !== value, title: problem } };
  });
  if (value === undefined) list.unshift({ value: 'unset', label: unset });
  else if (!options.some(option => option.value === value)) {
    // A value the dropdown does not offer: in words in the normal view (a particular feature's roll), as written in expert view.
    const words = typeof value === 'string' && value.startsWith('source:') ? rollTarget(value) : VALUE_WORDS.custom;
    list.push({ value: key(value), label: ctx.expert ? `${EDITOR_WORDS.custom}: ${String(value)}` : words.charAt(0).toUpperCase() + words.slice(1) });
  }
  const control = focusKey(select(list, value === undefined ? 'unset' : key(value), field.name), pointer);
  control.addEventListener('change', () => {
    const option = options.find(item => key(item.value) === control.value);
    if (option) ctx.model.set(pointer, option.value, true);
  });
  const known = value === undefined || options.some(option => option.value === value);
  if (!ctx.expert || typeof value === 'number' || typeof value === 'boolean' || known && field !== TRIGGERS.roll.fields.on) return control;
  // Expert view: any value as written (a particular feature's roll, "source:<name>").
  const input = focusKey(el('input', { type: 'text', class: 'ee-formula', value: value ?? '' }), `${pointer}#text`);
  input.setAttribute('aria-label', `${field.name} (${EDITOR_WORDS.expertFormula})`);
  input.addEventListener('change', () => { if (input.value.trim()) ctx.model.set(pointer, input.value.trim(), true); });
  return el('div', { class: 'ee-inline' }, control, input);
}

/** An on/off switch; off removes a `true`-only flag (or keeps an explicit `false` the entry had). */
export function toggleControl(ctx: FieldContext, pointer: string, field: FieldDescriptor): HTMLElement {
  const value = ctx.model.get(pointer);
  if (value !== undefined && typeof value !== 'boolean') return customChip(ctx, pointer, field.name, formulaWords(formulaText(value) ?? '', ctx.names));
  const box = focusKey(el('input', { type: 'checkbox' }), pointer);
  box.checked = value === true;
  box.setAttribute('aria-label', field.name);
  box.addEventListener('change', () => {
    if (box.checked) ctx.model.set(pointer, true);
    else ctx.model.set(pointer, ctx.model.loadedValue(pointer) === false ? false : undefined);
  });
  return box;
}

/** A text (player-visible texts may use `{placeholders}`); empty removes it unless the entry had it empty. */
export function textControl(ctx: FieldContext, pointer: string, label: string, long: boolean): HTMLElement {
  const value = ctx.model.get(pointer);
  if (value !== undefined && typeof value !== 'string') return customChip(ctx, pointer, label, VALUE_WORDS.custom);
  const input = long ? el('textarea', { rows: 2, value: value ?? '' }) : el('input', { type: 'text', value: value ?? '' });
  input.setAttribute('aria-label', label);
  focusKey(input, pointer);
  input.addEventListener('input', () => {
    if (input.value === '' && ctx.model.loadedValue(pointer) !== '') ctx.model.set(pointer, undefined);
    else ctx.model.set(pointer, input.value);
  });
  return input;
}

/** A reference to something this automation declares (uses, a resource, a saved value, a behaviour, an effect), by its label. */
function referenceOptions(ctx: FieldContext, ref: FieldDescriptor['ref']): Array<{ value: string; label: string }> | undefined {
  const names = ctx.names;
  switch (ref) {
    case 'counter': return Object.entries(names.counters).map(([id, counter]) => ({ value: id, label: usesWords(counter.max, counter.per) }));
    case 'resource': return Object.entries(names.resources).map(([id, label]) => ({ value: id, label: label ? `“${label}”` : VALUE_WORDS.sharedPool }));
    // Unlabelled saved values are told apart by their number, not their internal name.
    case 'state': return Object.entries(names.states).map(([id, label], i, all) => ({ value: id,
      label: label ? `“${label}”` : all.length > 1 ? `${VALUE_WORDS.savedValue} ${i + 1}` : VALUE_WORDS.savedValue }));
    case 'rule': return Object.entries(names.rules).map(([id, label]) => ({ value: id, label: label ? `“${label}”` : VALUE_WORDS.rule }));
    case 'effect': return Object.entries(names.effects).map(([key, name]) => ({ value: key, label: `“${name}”` }));
    case 'actionMenu': return Object.entries(names.menus).map(([id, label]) => ({ value: id, label: label ? `“${label}”` : VALUE_WORDS.actionMenu }));
    default: return undefined;
  }
}

function idControl(ctx: FieldContext, pointer: string, field: FieldDescriptor, declaration: boolean): HTMLElement {
  const value = ctx.model.get(pointer);
  const options = declaration ? undefined : referenceOptions(ctx, field.ref);
  if (options && options.length && (value === undefined || typeof value === 'string')) {
    const list = [...options];
    if (value === undefined) list.unshift({ value: '', label: EDITOR_WORDS.notSet });
    else if (!list.some(option => option.value === value)) list.push({ value, label: ctx.expert ? value : VALUE_WORDS.custom });
    const control = focusKey(select(list, value ?? '', field.name), pointer);
    control.addEventListener('change', () => { if (control.value) ctx.model.set(pointer, control.value); });
    return control;
  }
  return textControl(ctx, pointer, field.name, false);
}

// ------------------------------------------------------------------------------------------------------------ lists

function listControl(ctx: FieldContext, pointer: string, field: FieldDescriptor): HTMLElement {
  const mixed = mixedKey(field);
  if (mixed) return mixedListControl(ctx, pointer, field, mixed);
  const value = ctx.model.get(pointer);
  const fields = field.fields ?? (field.shape ? SHAPES[field.shape].fields : undefined);
  if (value !== undefined && !Array.isArray(value)) return customChip(ctx, pointer, field.name, VALUE_WORDS.custom);
  const items = value ?? [];
  const box = el('div', { class: 'ee-list' });
  if (!fields) {
    // Plain values, one per line (names, tags, texts).
    if (items.some(item => typeof item !== 'string')) return customChip(ctx, pointer, field.name, words(VALUE_WORDS.list, { count: items.length }));
    const area = focusKey(el('textarea', { rows: Math.max(2, items.length + 1), value: (items as string[]).join('\n') }), pointer);
    area.setAttribute('aria-label', `${field.name} (${EDITOR_WORDS.textList})`);
    area.addEventListener('input', () => {
      const lines = area.value.split('\n').map(line => line.trim()).filter(Boolean);
      ctx.model.set(pointer, lines.length || ctx.model.loadedValue(pointer) !== undefined ? lines : undefined);
    });
    box.append(area, el('small', { class: 'ee-help' }, EDITOR_WORDS.textList));
    return box;
  }
  items.forEach((item, i) => {
    const itemPointer = childPointer(pointer, i);
    const card = el('fieldset', { class: 'ee-group' }, el('legend', {}, `${field.name} ${i + 1}`));
    if (isObject(item)) card.append(...fieldRows(ctx, itemPointer, fields, item));
    else card.append(customChip(ctx, itemPointer, field.name, VALUE_WORDS.custom));
    card.append(button(EDITOR_WORDS.remove, () => ctx.model.remove(itemPointer), { class: 'link', ariaLabel: `${EDITOR_WORDS.remove}: ${field.name} ${i + 1}` }));
    box.append(card);
  });
  box.append(button(EDITOR_WORDS.addItem, () => ctx.model.insert(pointer, {}), { ariaLabel: `${EDITOR_WORDS.add}: ${field.name}` }));
  return box;
}

/**
 * A mixed list (`mixedKey`): a row each with its text and a switch named after the one field of `fields`, which makes the row an
 * object of that field (a downtime table's `{item}` row) instead of a plain text.
 */
function mixedListControl(ctx: FieldContext, pointer: string, field: FieldDescriptor, key: string): HTMLElement {
  const value = ctx.model.get(pointer);
  if (value !== undefined && !Array.isArray(value)) return customChip(ctx, pointer, field.name, VALUE_WORDS.custom);
  const sub = field.fields![key];
  const box = el('div', { class: 'ee-list' });
  (value ?? []).forEach((item, i) => {
    const itemPointer = childPointer(pointer, i);
    const object = isObject(item);
    const text = object ? item[key] : item;
    if (typeof text !== 'string' || object && Object.keys(item).length !== 1) {
      box.append(customChip(ctx, itemPointer, `${field.name} ${i + 1}`, VALUE_WORDS.custom));
      return;
    }
    const input = focusKey(el('input', { type: 'text', value: text }), `${itemPointer}#text`);
    input.setAttribute('aria-label', `${field.name} ${i + 1}`);
    const toggle = focusKey(el('input', { type: 'checkbox' }), `${itemPointer}#${key}`);
    toggle.checked = object;
    toggle.setAttribute('aria-label', `${field.name} ${i + 1}: ${sub.name}`);
    const write = (structural: boolean) => ctx.model.set(itemPointer, toggle.checked ? { [key]: input.value } : input.value, structural);
    input.addEventListener('input', () => write(false));
    toggle.addEventListener('change', () => write(true));
    box.append(el('div', { class: 'ee-inline' }, input, el('label', { class: 'ee-inline', title: sub.help }, toggle, sub.name),
      button(EDITOR_WORDS.remove, () => ctx.model.remove(itemPointer), { class: 'link', ariaLabel: `${EDITOR_WORDS.remove}: ${field.name} ${i + 1}` })));
  });
  box.append(button(EDITOR_WORDS.addItem, () => ctx.model.insert(pointer, ''), { ariaLabel: `${EDITOR_WORDS.add}: ${field.name}` }));
  return box;
}

/** The options of a "pick one" step: a label each (and its internal name under "More settings"). */
function optionsControl(ctx: FieldContext, pointer: string, field: FieldDescriptor): HTMLElement {
  const value = ctx.model.get(pointer);
  if (value !== undefined && !Array.isArray(value)) return customChip(ctx, pointer, field.name, VALUE_WORDS.custom);
  const items = value ?? [];
  const box = el('div', { class: 'ee-list' });
  const fields = field.fields ?? {};
  items.forEach((item, i) => {
    const itemPointer = childPointer(pointer, i);
    const card = el('fieldset', { class: 'ee-group' }, el('legend', {}, words(EDITOR_WORDS.optionLabel, { n: i + 1 })));
    if (isObject(item)) card.append(...fieldRows(ctx, itemPointer, fields, item));
    else card.append(customChip(ctx, itemPointer, field.name, VALUE_WORDS.custom));
    card.append(button(EDITOR_WORDS.remove, () => ctx.model.remove(itemPointer), { class: 'link', ariaLabel: `${EDITOR_WORDS.remove}: ${words(EDITOR_WORDS.optionLabel, { n: i + 1 })}` }));
    box.append(card);
  });
  box.append(button(EDITOR_WORDS.addOption, () => {
    const taken = new Set(items.filter(isObject).map(item => String(item.id)));
    let n = items.length + 1;
    while (taken.has(`option-${n}`)) n++;
    ctx.model.insert(pointer, { id: `option-${n}`, label: words(STARTER_TEXTS.option, { n }) });
  }));
  return box;
}

/** Named values (a text's placeholders, a template's inputs): a row each. */
function valuesControl(ctx: FieldContext, pointer: string, field: FieldDescriptor): HTMLElement {
  const value = ctx.model.get(pointer);
  if (value !== undefined && !isObject(value)) return customChip(ctx, pointer, field.name, VALUE_WORDS.custom);
  const box = el('div', { class: 'ee-list' });
  for (const [key, item] of Object.entries(value ?? {})) {
    const itemPointer = childPointer(pointer, key);
    const control = valueControl(ctx, itemPointer, { name: key, kind: 'value', help: '' });
    void item;
    box.append(row(`{${key}}`, el('div', { class: 'ee-inline' }, control,
      button(EDITOR_WORDS.remove, () => ctx.model.remove(itemPointer), { class: 'link', ariaLabel: `${EDITOR_WORDS.remove}: ${key}` }))));
  }
  const name = el('input', { type: 'text', class: 'ee-small-text', placeholder: EDITOR_WORDS.valueName });
  name.setAttribute('aria-label', `${field.name}: ${EDITOR_WORDS.valueName}`);
  box.append(el('div', { class: 'ee-inline' }, name, button(EDITOR_WORDS.addValue, () => {
    const key = name.value.trim();
    if (key && !(isObject(value) && Object.hasOwn(value, key))) ctx.model.set(childPointer(pointer, key), 0, true);
  })));
  return box;
}

/** Any value of the type the step needs: a number source, yes/no, a text, or a custom chip for lists and objects. */
function valueControl(ctx: FieldContext, pointer: string, field: FieldDescriptor): HTMLElement {
  const value = ctx.model.get(pointer);
  if (typeof value === 'number' || isObject(value) && typeof value.expr === 'string') return numberControl(ctx, pointer, field);
  if (typeof value === 'boolean') {
    const control = focusKey(select([{ value: 'true', label: EDITOR_WORDS.yes }, { value: 'false', label: EDITOR_WORDS.no }], String(value), field.name), pointer);
    control.addEventListener('change', () => ctx.model.set(pointer, control.value === 'true'));
    return control;
  }
  if (typeof value === 'string' || value === undefined) return textControl(ctx, pointer, field.name, false);
  return customChip(ctx, pointer, field.name, Array.isArray(value) ? words(VALUE_WORDS.list, { count: value.length }) : VALUE_WORDS.group);
}

function typeControl(ctx: FieldContext, pointer: string, field: FieldDescriptor): HTMLElement {
  const value = ctx.model.get(pointer);
  if (typeof value !== 'string' && value !== undefined) return customChip(ctx, pointer, field.name, VALUE_WORDS.custom);
  return choiceControl(ctx, pointer, field, [{ value: 'number', label: 'a number' }, { value: 'boolean', label: 'yes or no' }, { value: 'string', label: 'a text' }]);
}

// ------------------------------------------------------------------------------------------------------------ characters

/** A custom character formula: as written in expert view, a chip otherwise (kept untouched). */
function customCharacter(ctx: FieldContext, pointer: string, field: FieldDescriptor): HTMLElement {
  if (ctx.expert) return formulaInput(ctx, pointer, field.name);
  const expr = formulaText(ctx.model.get(pointer));
  return customChip(ctx, pointer, field.name, expr !== undefined ? formulaWords(expr, ctx.names) : VALUE_WORDS.custom);
}

/** With the expert formula next to it in expert view. */
const withFormula = (ctx: FieldContext, pointer: string, field: FieldDescriptor, control: HTMLElement): HTMLElement =>
  ctx.expert ? el('div', { class: 'ee-inline' }, control, formulaInput(ctx, pointer, field.name)) : control;

/**
 * "Whose" (and "To", "From"): you, the character picked in an earlier step, or each picked character inside a "For
 * each…" over that pick (`parseCharacter`). A formula that is none of these, or names a pick this step cannot read, stays custom.
 */
export function characterControl(ctx: FieldContext, pointer: string, field: FieldDescriptor): HTMLElement {
  const formula = parseCharacter(ctx.model.get(pointer));
  const pattern = formula.pattern;
  const scope = characterScope(ctx.model, splitPointer(pointer)[0]);
  const options = [
    { value: 'you', label: CHARACTER_WORDS.you },
    ...scope.picks.map(pick => ({ value: `picked:${pick.name}`,
      label: scope.picks.length === 1 ? CHARACTER_WORDS.picked : words(CHARACTER_WORDS.pickedIn, { n: pick.step }) })),
    ...scope.loops.map(loop => ({ value: `each:${loop.item}`,
      label: scope.loops.length === 1 ? CHARACTER_WORDS.each : words(CHARACTER_WORDS.eachIn, { n: loop.step }) })),
  ];
  const current = pattern.kind === 'you' ? 'you' : pattern.kind === 'picked' ? `picked:${pattern.name}` : pattern.kind === 'each' ? `each:${pattern.item}` : undefined;
  if (current === undefined || !options.some(option => option.value === current)) return customCharacter(ctx, pointer, field);
  const control = focusKey(select(options, current, field.name), `${pointer}#who`);
  control.addEventListener('change', () => {
    const value = control.value;
    const name = value.slice(value.indexOf(':') + 1);
    const next = value === 'you' ? { kind: 'you' as const } : value.startsWith('picked:') ? { kind: 'picked' as const, name } : { kind: 'each' as const, item: name };
    ctx.model.set(pointer, buildCharacter({ pattern: next, form: formula.form === 'text' ? 'text' : 'expr' }), true);
  });
  return withFormula(ctx, pointer, field, control);
}

/** The "List" of a "For each…": the characters picked in an earlier step; any other list stays custom. */
export function characterListControl(ctx: FieldContext, pointer: string, field: FieldDescriptor): HTMLElement {
  const value = ctx.model.get(pointer);
  const formula = parseCharacterList(value);
  const pattern = formula.pattern;
  const scope = characterScope(ctx.model, splitPointer(pointer)[0]);
  const options = scope.picks.map(pick => ({ value: pick.name, label: words(CHARACTER_WORDS.list, { n: pick.step }) }));
  const known = pattern.kind === 'picked' && options.some(option => option.value === pattern.name);
  if (value !== undefined && !known) return customCharacter(ctx, pointer, field);
  if (!options.length) return ctx.expert ? formulaInput(ctx, pointer, field.name) : el('span', { class: 'ee-muted' }, EDITOR_WORDS.notSet);
  const list = value === undefined ? [{ value: '', label: EDITOR_WORDS.notSet }, ...options] : options;
  const control = focusKey(select(list, value !== undefined && pattern.kind === 'picked' ? pattern.name : '', field.name), `${pointer}#list`);
  control.addEventListener('change', () => {
    if (control.value) ctx.model.set(pointer, buildCharacterList({ pattern: { kind: 'picked', name: control.value }, form: formula.form === 'text' ? 'text' : 'expr' }), true);
  });
  return withFormula(ctx, pointer, field, control);
}

// ------------------------------------------------------------------------------------------------------------ dispatch

/** Whether a field shows only under "More settings" in the normal view (internal names, formulas, rare settings). */
export function isAdvanced(key: string, field: FieldDescriptor): boolean {
  return !!field.advanced || key === 'id' || field.kind === 'resultName' || field.kind === 'formula' && !field.character || field.kind === 'type';
}

/** The control of one field, by its kind. */
export function fieldControl(ctx: FieldContext, pointer: string, field: FieldDescriptor, key = ''): HTMLElement {
  switch (field.kind) {
    case 'number': return numberControl(ctx, pointer, field);
    case 'whole': case 'decimal': {
      const value = ctx.model.get(pointer);
      if (value !== undefined && typeof value !== 'number') return numberControl(ctx, pointer, field);
      return plainNumber(ctx, pointer, field.name, field.kind === 'whole');
    }
    case 'dice': return diceControl(ctx, pointer, field);
    case 'resource': return resourceControl(ctx, pointer, field);
    case 'choice': return choiceControl(ctx, pointer, field);
    case 'period': return choiceControl(ctx, pointer, field, field.options ?? PERIOD_OPTIONS);
    case 'duration': return choiceControl(ctx, pointer, field, field.options ?? DURATION_OPTIONS);
    case 'toggle': return toggleControl(ctx, pointer, field);
    case 'condition': return ctx.condition(pointer, field.name);
    case 'formula': {
      if (field.character === 'one') return characterControl(ctx, pointer, field);
      if (field.character === 'list') return characterListControl(ctx, pointer, field);
      const value = ctx.model.get(pointer);
      if (ctx.expert) return formulaInput(ctx, pointer, field.name);
      if (value === undefined) return el('span', { class: 'ee-muted' }, EDITOR_WORDS.notSet);
      const expr = formulaText(value);
      return customChip(ctx, pointer, field.name, expr !== undefined ? formulaWords(expr, ctx.names) : VALUE_WORDS.custom);
    }
    case 'text': return textControl(ctx, pointer, field.name, true);
    case 'name': case 'resultName': return textControl(ctx, pointer, field.name, false);
    case 'id': return idControl(ctx, pointer, field, key === 'id');
    case 'steps': return ctx.steps(pointer);
    case 'automation': return ctx.automation(pointer);
    case 'options': return optionsControl(ctx, pointer, field);
    case 'values': case 'numbers': return valuesControl(ctx, pointer, field);
    case 'value': return valueControl(ctx, pointer, field);
    case 'type': return typeControl(ctx, pointer, field);
    case 'list': return listControl(ctx, pointer, field);
    case 'effect': case 'group': {
      const fields = field.fields ?? (field.shape ? SHAPES[field.shape].fields : {});
      const value = ctx.model.get(pointer);
      if (value !== undefined && !isObject(value)) return customChip(ctx, pointer, field.name, VALUE_WORDS.custom);
      // An unset group is added on request (its fields may nest the same shape again, such as a linked effect).
      if (value === undefined) return el('div', { class: 'ee-inline' }, el('span', { class: 'ee-muted' }, EDITOR_WORDS.notSet),
        button(EDITOR_WORDS.add, () => ctx.model.set(pointer, {}, true), { ariaLabel: `${EDITOR_WORDS.add}: ${field.name}` }));
      const box = el('fieldset', { class: 'ee-group' }, el('legend', {}, field.name));
      box.append(...fieldRows(ctx, pointer, fields, value ?? {}));
      return box;
    }
  }
}

/**
 * The rows of an object's fields: the usual ones, then "More settings" (internal names, formulas, rare settings; open in expert
 * view), then the keys the descriptors do not know, kept as they are.
 */
export function fieldRows(ctx: FieldContext, pointer: string, fields: FieldTable, value: Record<string, unknown>): HTMLElement[] {
  const main: HTMLElement[] = [];
  const more: HTMLElement[] = [];
  for (const [key, field] of Object.entries(fields)) {
    const fieldPointer = childPointer(pointer, key);
    const control = fieldControl(ctx, fieldPointer, field, key);
    const line = field.kind === 'group' || field.kind === 'effect' || field.kind === 'steps' || field.kind === 'automation'
      ? el('div', { class: 'ee-field ee-field-wide' }, el('span', { class: 'ee-field-name' }, field.name), control)
      : row(field.name, control, field.help);
    if (isAdvanced(key, field) && !ctx.expert) more.push(line);
    else main.push(line);
  }
  const unknown = Object.keys(value).filter(key => key !== 'type' && !Object.hasOwn(fields, key));
  if (unknown.length) {
    more.push(row(EDITOR_WORDS.otherSettings, el('span', { class: 'ee-chip' }, ctx.expert ? unknown.join(', ') : words(VALUE_WORDS.list, { count: unknown.length })),
      EDITOR_WORDS.customKept));
  }
  if (more.length) {
    const details = el('details', { class: 'ee-more' }, el('summary', {}, EDITOR_WORDS.moreSettings), ...more);
    main.push(details);
  }
  return main;
}

/** A condition in words for chips (custom formulas of conditions). */
export function conditionWords(pattern: Parameters<typeof describeCondition>[0], names: SummaryNames): string | undefined {
  return describeCondition(pattern, formulaNames(names), namer(names));
}
