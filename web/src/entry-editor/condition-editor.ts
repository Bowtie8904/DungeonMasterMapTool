// Task CE4: "Only if…" as plain rows (docs/CATALOG_EDITOR.md, mockup Conditions.html): "All of these are true" / "Any of these is
// true", one row per condition (the roll succeeded, you hold an effect, your level is at least 5…) built from the CE2 patterns, and
// a custom formula chip for what no pattern matches, read out in words where possible and editable in expert view. A row the GM did
// not touch keeps its exact pattern, so the condition is rebuilt character for character (CE2's round-trip guarantee).

import { isObject } from '../automation-v2/diagnostics';
import {
  buildCondition, describeCondition, offeredConditions, OPERATORS, parseCondition,
  type ConditionPattern, type Formula, type FormulaPlace, type Operator, type Quantity, type RollOutcome,
} from './expressions';
import { CONDITION_KINDS, EVENT_FIELD_WORDS, OPERATOR_WORDS, OUTCOME_WORDS, TAG_WORDS, TEXT_VALUE_WORDS } from './expression-words';
import { CONDITION_ROW_WORDS, EDITOR_WORDS, words } from './editor-words';
import { formulaInput, offeredAt, formulaNames, formulaWords, namer, readableFormula, type FieldContext } from './field-controls';
import { splitPointer } from './model';
import { button, el, focusKey, select } from './ui';

const capitalize = (text: string) => text.charAt(0).toUpperCase() + text.slice(1);
type Row = ConditionPattern;

const conditionCache = new Map<string, Row[]>();
/** `offeredConditions`, remembered per place (it runs the type checker on every candidate). */
function conditionsAt(place: FormulaPlace): Row[] {
  const key = JSON.stringify(place);
  let list = conditionCache.get(key);
  if (!list) {
    if (conditionCache.size > 200) conditionCache.clear();
    conditionCache.set(key, list = offeredConditions(place));
  }
  return list;
}

/** A condition that must stay set (an "If…" step's or an "Only continue if" step's): removing its last row makes it "always". */
function isRequired(ctx: FieldContext, pointer: string): boolean {
  const [parent, key] = splitPointer(pointer);
  const owner = ctx.model.get(parent);
  return isObject(owner) && (owner.type === 'branch' && key === 'condition' || owner.type === 'require' && key === 'when');
}

function rowWords(ctx: FieldContext, row: Row): string | undefined {
  return describeCondition(row, formulaNames(ctx.names), namer(ctx.names));
}

/** The words of an example row of the "+ Add a condition" list. */
function exampleWords(ctx: FieldContext, row: Row): string {
  if (row.kind === 'has') return CONDITION_ROW_WORDS.has[row.what] ?? CONDITION_KINDS.has.name;
  if (row.kind === 'text') return `${capitalize(EVENT_FIELD_WORDS[row.field]?.name ?? row.field)} ${OPERATOR_WORDS['==']}…`;
  if (row.kind === 'picked') return CONDITION_ROW_WORDS.picked;
  return capitalize(rowWords(ctx, row) ?? CONDITION_KINDS[row.kind].name);
}

function groupOf(row: Row): string {
  if (row.kind === 'outcome' || row.kind === 'tag') return EDITOR_WORDS.conditionAboutRoll;
  if ((row.kind === 'flag' || row.kind === 'text') && 'field' in row) return row.field.startsWith('roll.') ? EDITOR_WORDS.conditionAboutRoll : EDITOR_WORDS.conditionAboutEvent;
  if (row.kind === 'compare' && row.left.kind === 'based' && row.left.of.kind === 'event')
    return row.left.of.field.startsWith('roll.') ? EDITOR_WORDS.conditionAboutRoll : EDITOR_WORDS.conditionAboutEvent;
  return EDITOR_WORDS.conditionAboutYou;
}

/** A plain-quantity comparison row ("your level is at least 5"): the only comparisons drawn as dropdowns. */
function simpleCompare(row: Row): { of: Quantity; operator: Operator; value: number } | undefined {
  if (row.kind !== 'compare' || row.wrap) return undefined;
  const { left, right } = row;
  if (left.kind !== 'based' || left.steps.length || left.wrap || right.kind !== 'fixed' || right.wrap) return undefined;
  return { of: left.of, operator: row.operator, value: right.value };
}

const quantityKey = (quantity: Quantity) => JSON.stringify({ ...quantity, wrap: undefined });
const isNot = (row: Row) => 'not' in row && row.not === true;

/** "is" / "is not" for a row that can be negated. */
function notSelect(ctx: FieldContext, row: Row, label: string, change: (row: Row) => void): HTMLSelectElement {
  const control = select([{ value: 'is', label: EDITOR_WORDS.conditionIs }, { value: 'not', label: EDITOR_WORDS.conditionIsNot }], isNot(row) ? 'not' : 'is', label);
  control.addEventListener('change', () => {
    const next = { ...row } as Row & { not?: true };
    if (control.value === 'not') next.not = true; else delete next.not;
    change(next);
  });
  void ctx;
  return control;
}

/** The controls of one row; `change` writes the edited row. */
/** `change(row, typing)`: typing in a field writes without drawing the screen again, so the field keeps its focus and caret. */
type Change = (row: Row, typing?: boolean) => void;

function rowControls(ctx: FieldContext, row: Row, at: string, change: Change): HTMLElement[] {
  const label = (part: string) => `${EDITOR_WORDS.onlyIf}: ${part}`;
  switch (row.kind) {
    case 'outcome': {
      const outcomes = (Object.keys(OUTCOME_WORDS) as RollOutcome[]).filter(outcome => outcome !== 'totalAtLeast' || row.outcome === 'totalAtLeast');
      const control = focusKey(select(outcomes.map(outcome => ({ value: outcome, label: OUTCOME_WORDS[outcome].name })), row.outcome, label(CONDITION_KINDS.outcome.name)), `${at}#outcome`);
      control.addEventListener('change', () => change({ kind: 'outcome', outcome: control.value as RollOutcome, ...row.wrap && { wrap: row.wrap } }));
      const parts: HTMLElement[] = [el('span', {}, CONDITION_ROW_WORDS.roll), control];
      if (row.outcome === 'totalAtLeast') {
        const total = focusKey(el('input', { type: 'number', class: 'ee-number ee-small', value: String(row.total ?? 0) }), `${at}#total`);
        total.setAttribute('aria-label', label(CONDITION_ROW_WORDS.total));
        total.addEventListener('input', () => {
          const n = Number(total.value);
          const ok = total.value.trim() !== '' && Number.isInteger(n) && n >= 0;
          total.classList.toggle('invalid', !ok);
          if (ok) change({ ...row, total: n }, true);
        });
        parts.push(el('span', {}, CONDITION_ROW_WORDS.total), total);
      }
      return parts;
    }
    case 'flag': {
      const offered = conditionsAt(ctx.place).filter((item): item is Extract<Row, { kind: 'flag' }> => item.kind === 'flag');
      const key = (item: Extract<Row, { kind: 'flag' }>) => 'field' in item ? `field:${item.field}` : `fact:${item.fact}`;
      const list = offered.some(item => key(item) === key(row)) ? offered : [row, ...offered];
      const control = focusKey(select(list.map(item => ({ value: key(item), label: capitalize(rowWords(ctx, { ...item, not: undefined } as Row) ?? key(item)) })),
        key(row), label(CONDITION_KINDS.flag.name)), `${at}#flag`);
      control.addEventListener('change', () => {
        const picked = list.find(item => key(item) === control.value);
        if (picked) change({ ...picked, ...isNot(row) && { not: true } } as Row);
      });
      return [control, notSelect(ctx, row, label(EDITOR_WORDS.conditionIsNot), change)];
    }
    case 'tag': {
      if (row.option) return [chip(ctx, row)];
      const tags = Object.keys(TAG_WORDS);
      const list = tags.includes(row.tag) ? tags : [row.tag, ...tags];
      const control = focusKey(select(list.map(tag => ({ value: tag, label: TAG_WORDS[tag] ?? `“${tag}”` })), row.tag, label(CONDITION_KINDS.tag.name)), `${at}#tag`);
      control.addEventListener('change', () => change({ ...row, tag: control.value }));
      return [el('span', {}, CONDITION_ROW_WORDS.roll), notSelect(ctx, row, label(EDITOR_WORDS.conditionIsNot), change), control];
    }
    case 'has': {
      const kinds = Object.keys(CONDITION_ROW_WORDS.has);
      const what = focusKey(select(kinds.map(kind => ({ value: kind, label: CONDITION_ROW_WORDS.has[kind] })), row.what, label(CONDITION_KINDS.has.name)), `${at}#what`);
      what.addEventListener('change', () => change({ ...row, what: what.value as typeof row.what }));
      const effects = Object.entries(ctx.names.effects);
      let name: HTMLElement;
      if (row.what === 'effect' && effects.length && (row.name === '' || effects.some(([key]) => key === row.name))) {
        const list = [...row.name === '' ? [{ value: '', label: EDITOR_WORDS.notSet }] : [], ...effects.map(([key, effect]) => ({ value: key, label: `“${effect}”` }))];
        const control = select(list, row.name, label(EDITOR_WORDS.conditionName));
        control.addEventListener('change', () => change({ ...row, name: control.value }));
        name = control;
      } else {
        const input = el('input', { type: 'text', value: row.name });
        input.setAttribute('aria-label', label(EDITOR_WORDS.conditionName));
        input.addEventListener('input', () => change({ ...row, name: input.value }, true));
        name = input;
      }
      focusKey(name, `${at}#name`);
      return [notSelect(ctx, row, label(EDITOR_WORDS.conditionIsNot), change), what, name];
    }
    case 'equipped': {
      if (row.id !== undefined) return [chip(ctx, row)];
      const items = Object.keys(CONDITION_ROW_WORDS.equipped);
      const item = focusKey(select(items.map(value => ({ value, label: CONDITION_ROW_WORDS.equipped[value] })), row.item, label(CONDITION_KINDS.equipped.name)), `${at}#item`);
      item.addEventListener('change', () => change({ ...row, item: item.value as typeof row.item }));
      const which = select([{ value: 'thisOne', label: CONDITION_ROW_WORDS.equippedWhich.thisOne }, { value: 'any', label: CONDITION_ROW_WORDS.equippedWhich.any }],
        row.thisOne ? 'thisOne' : 'any', label(CONDITION_KINDS.equipped.name));
      which.addEventListener('change', () => {
        const next = { ...row } as typeof row;
        if (which.value === 'thisOne') next.thisOne = true; else delete next.thisOne;
        change(next);
      });
      return [item, which, notSelect(ctx, row, label(EDITOR_WORDS.conditionIsNot), change), el('span', {}, CONDITION_ROW_WORDS.equippedIs)];
    }
    case 'compare': {
      const simple = simpleCompare(row);
      if (!simple) return [chip(ctx, row)];
      const offered = offeredAt(ctx.place).filter(quantity => !['domainCards', 'training', 'rollRecord'].includes(quantity.kind));
      const list = offered.some(quantity => quantityKey(quantity) === quantityKey(simple.of)) ? offered : [simple.of, ...offered];
      const describe = (of: Quantity) => capitalize(describeCondition({ kind: 'compare', left: { kind: 'based', of, steps: [] }, operator: '==', right: { kind: 'fixed', value: 0 } },
        formulaNames(ctx.names), namer(ctx.names))?.replace(/ is 0$/, '') ?? of.kind);
      const of = focusKey(select(list.map(item => ({ value: quantityKey(item), label: describe(item) })), quantityKey(simple.of), label(CONDITION_KINDS.compare.name)), `${at}#of`);
      const operator = focusKey(select(OPERATORS.map(item => ({ value: item, label: OPERATOR_WORDS[item] })), simple.operator, label(EDITOR_WORDS.conditionIs)), `${at}#operator`);
      const value = focusKey(el('input', { type: 'number', class: 'ee-number ee-small', value: String(simple.value) }), `${at}#value`);
      value.setAttribute('aria-label', label(EDITOR_WORDS.fixed));
      value.step = 'any';
      const write = () => {
        const n = Number(value.value);
        value.classList.toggle('invalid', value.value.trim() === '' || !Number.isFinite(n));
        if (value.value.trim() === '' || !Number.isFinite(n)) return;
        const picked = list.find(item => quantityKey(item) === of.value) ?? simple.of;
        const left = quantityKey(picked) === quantityKey(simple.of) && row.left.kind === 'based' ? row.left : { kind: 'based' as const, of: picked, steps: [] };
        const right = row.right.kind === 'fixed' && row.right.value === n ? row.right : { kind: 'fixed' as const, value: n };
        change({ kind: 'compare', left, operator: operator.value as Operator, right }, true);
      };
      of.addEventListener('change', write);
      operator.addEventListener('change', write);
      value.addEventListener('input', write);
      return [of, operator, value];
    }
    case 'text': {
      const name = capitalize(EVENT_FIELD_WORDS[row.field]?.name ?? row.field);
      const known = TEXT_VALUE_WORDS[row.field];
      const is = select([{ value: '==', label: EDITOR_WORDS.conditionIs }, { value: '!=', label: EDITOR_WORDS.conditionIsNot }], row.operator, label(EDITOR_WORDS.conditionIsNot));
      is.addEventListener('change', () => change({ ...row, operator: is.value as '==' | '!=' }));
      let value: HTMLElement;
      if (known && (row.value === '' || Object.hasOwn(known, row.value))) {
        const list = [...row.value === '' ? [{ value: '', label: EDITOR_WORDS.notSet }] : [], ...Object.entries(known).map(([key, text]) => ({ value: key, label: text }))];
        const control = select(list, row.value, label(name));
        control.addEventListener('change', () => change({ ...row, value: control.value }));
        value = control;
      } else {
        const input = el('input', { type: 'text', value: row.value });
        input.setAttribute('aria-label', label(name));
        input.addEventListener('input', () => change({ ...row, value: input.value }, true));
        value = input;
      }
      return [el('span', {}, name), is, focusKey(value, `${at}#value`)];
    }
    case 'picked': {
      const options = row.state ? undefined : ctx.names.choices[row.name];
      if (!options || !Object.keys(options).length) return [chip(ctx, row)];
      const list = Object.hasOwn(options, row.value) ? Object.entries(options) : [[row.value, row.value] as [string, string], ...Object.entries(options)];
      const control = focusKey(select(list.map(([id, text]) => ({ value: id, label: `“${text}”` })), row.value, label(CONDITION_ROW_WORDS.picked)), `${at}#picked`);
      control.addEventListener('change', () => change({ ...row, value: control.value }));
      return [el('span', {}, CONDITION_ROW_WORDS.picked), notSelect(ctx, row, label(EDITOR_WORDS.conditionIsNot), change), control];
    }
    default: return [chip(ctx, row, change, at)];
  }
}

/** A row no dropdowns can show: its words (or "a custom formula"), and its formula in expert view. */
function chip(ctx: FieldContext, row: Row, change?: Change, at?: string): HTMLElement {
  const box = el('div', { class: 'ee-custom' });
  const text = row.kind === 'custom' ? formulaWords(row.expr, ctx.names)
    : rowWords(ctx, row) ?? (row.kind === 'all' || row.kind === 'any' ? words(EDITOR_WORDS.conditionGroup, { words: '…' }) : CONDITION_KINDS.custom.name);
  box.append(el('span', { class: 'ee-chip' }, row.kind === 'custom' ? words(EDITOR_WORDS.customFormula, { words: text }) : capitalize(text)));
  if (row.kind === 'custom' && change) {
    if (ctx.expert) {
      const input = el('input', { type: 'text', class: 'ee-formula', value: row.expr });
      if (at) focusKey(input, `${at}#formula`);
      input.setAttribute('aria-label', `${EDITOR_WORDS.onlyIf}: ${EDITOR_WORDS.expertFormula}`);
      input.spellcheck = false;
      input.addEventListener('input', () => {
        const ok = readableFormula(input.value.trim());
        input.classList.toggle('invalid', !ok);
        if (ok) change({ kind: 'custom', expr: input.value.trim(), ...row.wrap && { wrap: row.wrap } }, true);
      });
      box.append(input);
    } else box.append(button(EDITOR_WORDS.openInExpert, () => ctx.setExpert(true), { class: 'link' }));
  }
  return box;
}

/** The "Only if…" editor of a condition at `pointer` (absent: no condition). */
export function conditionEditor(ctx: FieldContext, pointer: string, label: string): HTMLElement {
  const value = ctx.model.get(pointer);
  const box = el('div', { class: 'ee-condition' });
  box.setAttribute('role', 'group');
  box.setAttribute('aria-label', label);
  const formula: Formula<ConditionPattern> | undefined = value === undefined ? undefined : parseCondition(value);
  const top = formula?.pattern;
  const grouped = top && (top.kind === 'all' || top.kind === 'any') ? top : undefined;
  const rows: Row[] = top === undefined || top.kind === 'always' && !top.wrap && top.value === true ? [] : grouped ? grouped.items : [top];
  let mode: 'all' | 'any' = grouped?.kind ?? 'all';
  const required = isRequired(ctx, pointer);

  const write = (next: Row[], structural: boolean) => {
    if (!next.length) {
      ctx.model.set(pointer, required ? true : undefined, true);
      return;
    }
    const pattern: ConditionPattern = next.length === 1 && !(grouped && next.length === grouped.items.length) ? next[0]
      : { kind: mode, items: next, ...grouped?.wrap && { wrap: grouped.wrap } };
    const form = formula?.form === 'plain' || formula === undefined || formula.original !== undefined ? 'expr' : formula.form;
    ctx.model.set(pointer, buildCondition({ pattern, form }), structural);
  };

  if (formula?.original !== undefined) {
    box.append(el('span', { class: 'ee-chip' }, CONDITION_KINDS.custom.name));
    return box;
  }
  if (top?.kind === 'always' && (top.value === false || top.wrap)) {
    box.append(chip(ctx, top));
  } else if (!rows.length) {
    box.append(el('p', { class: 'ee-muted' }, EDITOR_WORDS.conditionNone));
  } else {
    if (rows.length > 1) {
      const which = focusKey(select([{ value: 'all', label: EDITOR_WORDS.conditionAll }, { value: 'any', label: EDITOR_WORDS.conditionAny }], mode, `${label}: ${EDITOR_WORDS.conditionAll}`), `${pointer}#mode`);
      which.addEventListener('change', () => { mode = which.value as 'all' | 'any'; write(rows, true); });
      box.append(which);
    }
    const list = el('ul', { class: 'ee-condition-rows' });
    rows.forEach((row, i) => {
      const at = `${pointer}#row${i}`;
      // The rows follow each edit, so a typed value and a later dropdown change both keep the other.
      const change: Change = (next, typing) => { rows[i] = next; write([...rows], !typing); };
      const item = el('li', { class: 'ee-condition-row' }, ...rowControls(ctx, row, at, change),
        button(EDITOR_WORDS.removeCondition, () => write(rows.filter((_, j) => j !== i), true), { class: 'link', ariaLabel: `${EDITOR_WORDS.removeCondition}: ${capitalize(rowWords(ctx, row) ?? CONDITION_KINDS[row.kind].name)}` }));
      list.append(item);
    });
    box.append(list);
  }

  // "+ Add a condition": one example of each row the validator accepts here, grouped.
  const examples = conditionsAt(ctx.place).filter(row => row.kind !== 'always');
  const seen = new Set<string>();
  const groups = new Map<string, Array<{ value: string; label: string }>>();
  examples.forEach((row, i) => {
    const text = exampleWords(ctx, row);
    if (seen.has(text)) return;
    seen.add(text);
    const group = groupOf(row);
    groups.set(group, [...groups.get(group) ?? [], { value: String(i), label: text }]);
  });
  const add = focusKey(el('select', { class: 'ee-add-condition' }), `${pointer}#add`);
  add.setAttribute('aria-label', `${label}: ${EDITOR_WORDS.addCondition}`);
  add.append(el('option', { value: '' }, EDITOR_WORDS.addCondition));
  for (const [group, items] of groups) {
    const node = el('optgroup', {});
    node.label = group;
    for (const item of items) node.append(el('option', { value: item.value }, item.label));
    add.append(node);
  }
  const expertGroup = el('optgroup', {});
  expertGroup.label = EDITOR_WORDS.conditionExpert;
  expertGroup.append(el('option', { value: 'custom' }, EDITOR_WORDS.conditionWrite));
  add.append(expertGroup);
  add.addEventListener('change', () => {
    if (!add.value) return;
    const row: Row = add.value === 'custom' ? { kind: 'custom', expr: 'true' } : examples[Number(add.value)];
    if (add.value === 'custom') ctx.setExpert(true);
    write([...rows, row], true);
  });
  box.append(add);
  if (ctx.expert) {
    const formulaBox = formulaInput(ctx, pointer, `${label}: ${EDITOR_WORDS.conditionFormula}`, !required);
    formulaBox.querySelector('input')?.addEventListener('change', () => ctx.refresh());
    box.append(el('div', { class: 'ee-expert-formula' }, el('small', {}, EDITOR_WORDS.conditionFormula), formulaBox));
  }
  return box;
}
