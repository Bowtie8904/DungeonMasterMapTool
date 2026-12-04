// Task CE2: formulas as menus (docs/CATALOG_EDITOR.md, "Formulas as menus"). Conditions ("Only if…") and number sources are
// formulas; this module turns the common shapes the maintained catalogs use into patterns the editor shows as plain controls
// ("Your tier is at least 2", "the roll is with Hope", "your Agility × 2"), builds a pattern back into its formula, words it for
// the summary, and says which patterns a rule may offer (only what the validator's scope for that rule accepts).
//
// Round-trip guarantee: `parseCondition`/`parseNumber` return a pattern only when building it gives back exactly the formula it
// came from (the same text, parentheses and spacing included); anything else is a `custom` formula kept verbatim. The words live
// in expression-words.ts.

import { expressionType, isAssignable, ROLL_CONTEXT, ROLL_RESULT, type ExpressionNode } from '../automation-v2/expression';
import { TRACKS, TRAITS, TRIGGER_EVENTS, type BooleanValue, type NumberValue, type ValueType } from '../automation-v2/schema';
import { eventScope } from '../automation-v2/validate';
import { parseSyntax, precedenceOf, printFormula, type Printable, type Syntax } from './expression-syntax';
import { BASED_STEPS, EQUIPMENT_WORDS, EVENT_FIELD_WORDS, FLAG_WORDS, FORMULA_WORDS, OPERATOR_WORDS, OUTCOME_PHRASES, QUANTITY_WORDS, SLOT_WORDS,
  TAG_WORDS, TEXT_VALUE_WORDS } from './expression-words';
import type { RuleContext } from './types';

// ---------------------------------------------------------------------------------------------------------------- patterns

/** Pairs of parentheses the author wrote around a part (kept so the formula builds back exactly). */
interface Wrapped { wrap?: number }

export type Trait = typeof TRAITS[number];
export type StatName = 'proficiency' | 'spellcast' | 'evasion' | 'armorScore' | 'majorThreshold' | 'severeThreshold';
export type TrackPart = 'marked' | 'max' | 'available' | 'current';

/** A number of the character, the GM, this entry, an earlier step or the event that a number can be based on. */
export type Quantity = Wrapped & (
  | { kind: 'level' } | { kind: 'tier' } | { kind: 'fear' }
  | { kind: 'trait'; trait: Trait; base?: true }
  | { kind: 'stat'; stat: StatName; base?: true }
  | { kind: 'track'; track: string; part: TrackPart }
  /** A track's slots minus its marked ones (`actor.tracks.<t>.max - actor.tracks.<t>.marked`). */
  | { kind: 'free'; track: 'hp' | 'stress' | 'armor' }
  /** A resource of this entry; `bracket` when written `resources["id"]`. */
  | { kind: 'resource'; id: string; bracket?: true }
  | { kind: 'state'; id: string; bracket?: true }
  /** An earlier step's result (`results.<name>`), or its roll's total. */
  | { kind: 'result'; name: string; total?: true }
  | { kind: 'param'; name: string }
  /** A number field of the event or roll (`event.<field>`). */
  | { kind: 'event'; field: string }
  /** Cards of a domain in the loadout (`loadoutCount`), or in loadout and vault (`cardCount`). */
  | { kind: 'domainCards'; domain: string; vault?: true }
  | { kind: 'weaponDie'; slot: 'primary' | 'secondary' }
  | { kind: 'training'; option: string }
  | { kind: 'listCount'; name: string } | { kind: 'listSum'; name: string }
  | { kind: 'rollRecord'; name: string }
);

/** One step applied to a "based on…" number, innermost first. `before`: the number is written first ("2 * x", "1 + x", "7 - x"). */
export type BasedStep = Wrapped & { valueWrap?: number } & (
  | { op: 'times' | 'plus' | 'minus'; value: number; before?: true }
  | { op: 'divide'; value: number; round: 'down' | 'up' }
  | { op: 'roundDown' | 'roundUp' }
  | { op: 'atLeast' | 'atMost'; value: number; before?: true }
);

export type NumberKind = 'fixed' | 'based' | 'choice' | 'pick' | 'custom';
export type NumberPattern = Wrapped & (
  | { kind: 'fixed'; value: number }
  | { kind: 'based'; of: Quantity; steps: BasedStep[] }
  /** `when ? then : otherwise`, such as a number by level. */
  | { kind: 'choice'; when: ConditionPattern; then: NumberPattern; otherwise: NumberPattern }
  /**
   * The value of the option the player picked in an earlier "Ask the player to pick" step (`results.<name>`): one number per
   * option, the last option's as `otherwise`. Written as the converter writes it:
   * `coalesce(first(results.x), "A") == "A" ? <a> : (coalesce(first(results.x), "A") == "B" ? <b> : (<c>))`.
   */
  | { kind: 'pick'; name: string; fallback: string; cases: Array<{ option: string; value: NumberPattern }>; otherwise: NumberPattern }
  | { kind: 'custom'; expr: string }
);

export type Operator = '>=' | '>' | '<=' | '<' | '==' | '!=';
export const OPERATORS: readonly Operator[] = ['>=', '>', '<=', '<', '==', '!='];

/** Roll results with their exact formulas (`totalAtLeast` takes the total). */
export type RollOutcome = 'success' | 'failure' | 'withHope' | 'withFear' | 'hopeOrCritical' | 'critical' | 'notCritical' | 'diceDiffer'
  | 'successNotCritical' | 'totalAtLeast';
export const ROLL_OUTCOMES: Readonly<Record<Exclude<RollOutcome, 'totalAtLeast'>, string>> = {
  success: '!event.roll.successKnown || event.roll.critical || event.roll.success',
  failure: '!event.roll.critical && (!event.roll.successKnown || !event.roll.success)',
  withHope: '!event.roll.critical && event.roll.outcome == "hope"',
  withFear: '!event.roll.critical && event.roll.outcome == "fear"',
  hopeOrCritical: 'event.roll.critical || event.roll.outcome == "hope"',
  critical: 'event.roll.hasDuality && event.roll.critical',
  notCritical: 'event.roll.hasDuality && !event.roll.critical',
  diceDiffer: 'event.roll.hasDuality && event.roll.hope != event.roll.fear',
  successNotCritical: '!event.roll.critical && (!event.roll.successKnown || event.roll.success)',
};
const TOTAL_AT_LEAST = /^event\.roll\.critical \|\| event\.roll\.total >= (0|[1-9]\d*)$/;
const totalAtLeast = (n: number) => `event.roll.critical || event.roll.total >= ${n}`;

export type HasWhat = 'effect' | 'effectTag' | 'feature' | 'sheetFeature' | 'pool' | 'card' | 'loadout';
const HAS_CALLS: Readonly<Record<HasWhat, string>> = {
  effect: 'hasEffect', effectTag: 'hasEffectTag', feature: 'hasFeature', sheetFeature: 'hasSheetFeature', pool: 'hasPool',
  card: 'hasCard', loadout: 'inLoadout',
};

export type ConditionKind = 'always' | 'all' | 'any' | 'compare' | 'outcome' | 'flag' | 'text' | 'tag' | 'has' | 'equipped' | 'picked' | 'custom';
/** `not`: the row is negated ("does not…"). */
export type ConditionPattern = Wrapped & (
  | { kind: 'always'; value: boolean }
  | { kind: 'all' | 'any'; items: ConditionPattern[] }
  | { kind: 'compare'; left: NumberPattern; operator: Operator; right: NumberPattern }
  | { kind: 'outcome'; outcome: RollOutcome; total?: number }
  /** A yes/no field of the event or roll (`event.<field>`), or a fixed fact. */
  | { kind: 'flag'; field: string; not?: true }
  | { kind: 'flag'; fact: 'companionAvailable' | 'hasSpellcast'; not?: true }
  /** A word field of the event or roll compared with a word; `lower`: compared ignoring case (`lower(event.<field>)`). */
  | { kind: 'text'; field: string; operator: '==' | '!='; value: string; lower?: true }
  /** A roll tag, or one of this entry's roll options (`optionTag`). */
  | { kind: 'tag'; tag: string; option?: true; not?: true }
  | { kind: 'has'; what: HasWhat; name: string; not?: true }
  /** `equipped(item)` (any), `equipped(item, source.id)` (this one) or `equipped(item, "<id>")`. */
  | { kind: 'equipped'; item: 'armor' | 'weapons' | 'items'; thisOne?: true; id?: string; not?: true }
  /**
   * The player picked `value` in an earlier choice (`contains(results.<name>, "<value>")`), or a saved list of this entry holds
   * it (`state`: `contains(state.<name>, "<value>")`).
   */
  | { kind: 'picked'; name: string; value: string; state?: true; not?: true }
  | { kind: 'custom'; expr: string }
);

/** How the formula was stored: a bare formula text, `{expr}`, or a plain number or yes/no. */
export type FormulaForm = 'text' | 'expr' | 'plain';
export interface Formula<P> {
  pattern: P;
  form: FormulaForm;
  /** The stored value of a custom formula that is not a formula at all (kept as it was). */
  original?: unknown;
}

// ------------------------------------------------------------------------------------------------------------ parsing

const TRACK_PARTS = new Set<string>(['marked', 'max', 'available', 'current']);
const STATS = new Set<string>(['proficiency', 'spellcast', 'evasion', 'armorScore', 'majorThreshold', 'severeThreshold']);
const BASE_STATS = new Set<string>(['proficiency', 'spellcast']);
const IDENTIFIER = /^[A-Za-z_][A-Za-z0-9_]*$/;

/** The fields every event scope (and a roll) offers, by `event.` path, with their type: the validator's own scopes. */
export const EVENT_FIELDS: ReadonlyMap<string, 'number' | 'boolean' | 'string'> = (() => {
  const fields = new Map<string, 'number' | 'boolean' | 'string'>();
  const walk = (type: ValueType, path: string[]) => {
    if (type === 'roll') return walk(ROLL_RESULT, path);
    if (type === 'number' || type === 'boolean' || type === 'string') fields.set(path.join('.'), type);
    else if (typeof type === 'object' && 'object' in type) for (const [key, child] of Object.entries(type.object)) walk(child, [...path, key]);
  };
  for (const event of TRIGGER_EVENTS) { const scope = eventScope(event); if (scope) walk(scope, []); }
  walk({ object: { roll: 'roll' } }, []);
  return fields;
})();

const literalOf = (syntax: Syntax): string | number | boolean | undefined => syntax.node.kind === 'literal' ? syntax.node.value : undefined;
const stringOf = (syntax: Syntax | undefined): string | undefined => {
  const value = syntax && syntax.wrap === 0 ? literalOf(syntax) : undefined;
  return typeof value === 'string' ? value : undefined;
};
const wrapOf = (syntax: Syntax) => syntax.wrap ? { wrap: syntax.wrap } : {};
const pathOf = (syntax: Syntax): string[] | undefined => syntax.node.kind === 'reference' ? syntax.node.path : undefined;
const callOf = (syntax: Syntax, name: string, arity: number): Syntax[] | undefined =>
  syntax.node.kind === 'call' && syntax.node.name === name && syntax.node.args.length === arity ? syntax.kids : undefined;

/** A plain number written as a literal (`3`, or `-3` as a minus sign on a literal). */
function numberLiteral(syntax: Syntax): number | undefined {
  if (syntax.node.kind === 'literal' && typeof syntax.node.value === 'number') return syntax.node.value;
  if (syntax.node.kind === 'unary' && syntax.node.operator === '-' && syntax.kids[0].wrap === 0) {
    const inner = literalOf(syntax.kids[0]);
    if (typeof inner === 'number' && inner !== 0) return -inner;
  }
  return undefined;
}

function quantityOf(syntax: Syntax): Quantity | undefined {
  const at = wrapOf(syntax);
  const path = pathOf(syntax);
  if (path) {
    const [root, ...rest] = path;
    const bracket = syntax.raw.includes('[') ? { bracket: true as const } : {};
    if (root === 'actor') {
      if (rest.length === 1 && (rest[0] === 'level' || rest[0] === 'tier')) return { kind: rest[0], ...at };
      const [group, key, trait] = rest;
      if ((group === 'stats' || group === 'base') && key === 'traits' && rest.length === 3 && (TRAITS as readonly string[]).includes(trait))
        return { kind: 'trait', trait: trait as Trait, ...group === 'base' && { base: true }, ...at };
      if (group === 'stats' && rest.length === 2 && STATS.has(key)) return { kind: 'stat', stat: key as StatName, ...at };
      if (group === 'base' && rest.length === 2 && BASE_STATS.has(key)) return { kind: 'stat', stat: key as StatName, base: true, ...at };
      if (group === 'tracks' && rest.length === 3 && (TRACKS as readonly string[]).includes(key) && TRACK_PARTS.has(trait))
        return { kind: 'track', track: key, part: trait as TrackPart, ...at };
      return undefined;
    }
    if (root === 'gm' && rest.length === 1 && rest[0] === 'fear') return { kind: 'fear', ...at };
    if ((root === 'resources' || root === 'state') && rest.length === 1 && !syntax.raw.includes(' '))
      return { kind: root === 'resources' ? 'resource' : 'state', id: rest[0], ...bracket, ...at };
    if (root === 'results' && !syntax.raw.includes('[') && (rest.length === 1 || rest.length === 2 && rest[1] === 'total'))
      return { kind: 'result', name: rest[0], ...rest.length === 2 && { total: true }, ...at };
    if (root === 'params' && rest.length === 1 && !syntax.raw.includes('[')) return { kind: 'param', name: rest[0], ...at };
    if (root === 'event' && EVENT_FIELDS.get(rest.join('.')) === 'number' && !syntax.raw.includes('['))
      return { kind: 'event', field: rest.join('.'), ...at };
    return undefined;
  }
  if (syntax.node.kind === 'binary' && syntax.node.operator === '-') {
    const [left, right] = syntax.kids.map(pathOf);
    const track = left?.[2];
    if (left && right && left.length === 4 && right.length === 4 && left[0] === 'actor' && left[1] === 'tracks' && left[3] === 'max'
        && right.join('.') === `actor.tracks.${track}.marked` && (track === 'hp' || track === 'stress' || track === 'armor'))
      return { kind: 'free', track, ...at };
    return undefined;
  }
  if (syntax.node.kind !== 'call') return undefined;
  const one = (name: string) => stringOf(callOf(syntax, name, 1)?.[0]);
  const domain = one('loadoutCount') ?? one('cardCount');
  if (domain !== undefined) return { kind: 'domainCards', domain, ...syntax.node.name === 'cardCount' && { vault: true }, ...at };
  const slot = one('weaponDie');
  if (slot === 'primary' || slot === 'secondary') return { kind: 'weaponDie', slot, ...at };
  const option = one('companionTraining');
  if (option !== undefined) return { kind: 'training', option, ...at };
  for (const name of ['count', 'sum'] as const) {
    const list = callOf(syntax, name, 1)?.[0];
    const listPath = list && list.wrap === 0 && !list.raw.includes('[') ? pathOf(list) : undefined;
    if (listPath?.length === 2 && listPath[0] === 'results') return { kind: name === 'count' ? 'listCount' : 'listSum', name: listPath[1], ...at };
  }
  const record = callOf(syntax, 'rollRecord', 2);
  if (record && record[0].raw === 'event.roll' && record[0].wrap === 0) {
    const name = stringOf(record[1]);
    if (name !== undefined) return { kind: 'rollRecord', name, ...at };
  }
  return undefined;
}

function basedOf(syntax: Syntax): { of: Quantity; steps: BasedStep[] } | undefined {
  const quantity = quantityOf(syntax);
  if (quantity) return { of: quantity, steps: [] };
  const at = wrapOf(syntax);
  const node = syntax.node;
  const inner = (kid: Syntax, step: BasedStep) => {
    const based = basedOf(kid);
    return based ? { of: based.of, steps: [...based.steps, step] } : undefined;
  };
  const valueWrap = (kid: Syntax) => kid.wrap ? { valueWrap: kid.wrap } : {};
  if (node.kind === 'binary' && ['*', '+', '-'].includes(node.operator)) {
    const op = node.operator === '*' ? 'times' : node.operator === '+' ? 'plus' : 'minus';
    const [left, right] = syntax.kids;
    const rightValue = numberLiteral(right);
    if (rightValue !== undefined) return inner(left, { op, value: rightValue, ...valueWrap(right), ...at });
    const leftValue = numberLiteral(left);
    if (leftValue !== undefined) return inner(right, { op, value: leftValue, before: true, ...valueWrap(left), ...at });
    return undefined;
  }
  if (node.kind === 'call' && (node.name === 'max' || node.name === 'min') && node.args.length === 2) {
    const op = node.name === 'max' ? 'atLeast' : 'atMost';
    const [first, second] = syntax.kids;
    const firstValue = numberLiteral(first);
    if (firstValue !== undefined) return inner(second, { op, value: firstValue, before: true, ...valueWrap(first), ...at });
    const secondValue = numberLiteral(second);
    if (secondValue !== undefined) return inner(first, { op, value: secondValue, ...valueWrap(second), ...at });
    return undefined;
  }
  if (node.kind === 'call' && (node.name === 'floor' || node.name === 'ceil') && node.args.length === 1) {
    const round = node.name === 'floor' ? 'down' : 'up';
    const [arg] = syntax.kids;
    if (arg.wrap === 0 && arg.node.kind === 'binary' && arg.node.operator === '/') {
      const value = numberLiteral(arg.kids[1]);
      if (value !== undefined) return inner(arg.kids[0], { op: 'divide', value, round, ...valueWrap(arg.kids[1]), ...at });
    }
    return inner(arg, { op: round === 'down' ? 'roundDown' : 'roundUp', ...at });
  }
  return undefined;
}

function numberOf(syntax: Syntax): NumberPattern {
  const at = wrapOf(syntax);
  const value = numberLiteral(syntax);
  if (value !== undefined) return { kind: 'fixed', value, ...at };
  if (syntax.node.kind === 'conditional') {
    // Both numbers must have patterns: a choice between two words ("token" or "tokens") is not a number source.
    const when = conditionOf(syntax.kids[0]);
    const then = numberOf(syntax.kids[1]);
    const otherwise = numberOf(syntax.kids[2]);
    if (when.kind !== 'custom' && then.kind !== 'custom' && otherwise.kind !== 'custom') return { kind: 'choice', when, then, otherwise, ...at };
  }
  const based = basedOf(syntax);
  // The parentheses around a "based on…" number belong to its quantity or last step.
  if (based) return { kind: 'based', ...based };
  return { kind: 'custom', expr: syntax.raw, ...at };
}

/** A part of a condition that `!` may negate. */
function negatable(syntax: Syntax): ConditionPattern | undefined {
  const at = wrapOf(syntax);
  const node = syntax.node;
  const path = pathOf(syntax);
  if (path) {
    if (path[0] === 'event' && !syntax.raw.includes('[') && EVENT_FIELDS.get(path.slice(1).join('.')) === 'boolean')
      return { kind: 'flag', field: path.slice(1).join('.'), ...at };
    if (path.join('.') === 'actor.hasSpellcast') return { kind: 'flag', fact: 'hasSpellcast', ...at };
    return undefined;
  }
  if (node.kind !== 'call') return undefined;
  if (node.name === 'companionAvailable' && node.args.length === 0) return { kind: 'flag', fact: 'companionAvailable', ...at };
  for (const [what, name] of Object.entries(HAS_CALLS) as [HasWhat, string][]) {
    const value = stringOf(callOf(syntax, name, 1)?.[0]);
    if (value !== undefined) return { kind: 'has', what, name: value, ...at };
  }
  if (node.name === 'equipped') {
    const item = stringOf(syntax.kids[0]);
    if (item !== 'armor' && item !== 'weapons' && item !== 'items') return undefined;
    if (node.args.length === 1) return { kind: 'equipped', item, ...at };
    const second = syntax.kids[1];
    if (node.args.length === 2 && second.raw === 'source.id' && second.wrap === 0) return { kind: 'equipped', item, thisOne: true, ...at };
    const id = stringOf(second);
    if (node.args.length === 2 && id !== undefined) return { kind: 'equipped', item, id, ...at };
    return undefined;
  }
  const contains = callOf(syntax, 'contains', 2);
  if (contains && contains[0].wrap === 0) {
    const [list, item] = contains;
    if (list.raw === 'event.roll.tags') {
      const tag = stringOf(item);
      if (tag !== undefined) return { kind: 'tag', tag, ...at };
      const option = item.wrap === 0 ? stringOf(callOf(item, 'optionTag', 1)?.[0]) : undefined;
      if (option !== undefined) return { kind: 'tag', tag: option, option: true, ...at };
      return undefined;
    }
    const listPath = pathOf(list);
    const value = stringOf(item);
    if (listPath?.length === 2 && (listPath[0] === 'results' || listPath[0] === 'state') && !list.raw.includes('[') && value !== undefined)
      return { kind: 'picked', name: listPath[1], value, ...listPath[0] === 'state' && { state: true }, ...at };
  }
  return undefined;
}

/** A word field: `event.<field>` of type string, or `lower(event.<field>)`. */
function textFieldOf(syntax: Syntax): { field: string; lower?: true } | undefined {
  if (syntax.wrap) return undefined;
  const lowered = callOf(syntax, 'lower', 1)?.[0];
  const target = lowered ?? syntax;
  const path = target.wrap === 0 && !target.raw.includes('[') ? pathOf(target) : undefined;
  if (path?.[0] !== 'event' || EVENT_FIELDS.get(path.slice(1).join('.')) !== 'string') return undefined;
  return { field: path.slice(1).join('.'), ...lowered && { lower: true } };
}

function conditionOf(syntax: Syntax): ConditionPattern {
  const at = wrapOf(syntax);
  const node = syntax.node;
  if (node.kind === 'literal' && typeof node.value === 'boolean') return { kind: 'always', value: node.value, ...at };
  for (const [outcome, text] of Object.entries(ROLL_OUTCOMES))
    if (syntax.raw === text) return { kind: 'outcome', outcome: outcome as RollOutcome, ...at };
  const total = TOTAL_AT_LEAST.exec(syntax.raw);
  if (total) return { kind: 'outcome', outcome: 'totalAtLeast', total: Number(total[1]), ...at };
  if (node.kind === 'binary' && (node.operator === '&&' || node.operator === '||')) {
    const items: Syntax[] = [];
    const flatten = (part: Syntax) => {
      if (part.wrap === 0 && part.node.kind === 'binary' && part.node.operator === node.operator) part.kids.forEach(flatten);
      else items.push(part);
    };
    syntax.kids.forEach(flatten);
    const patterns = items.map(conditionOf);
    if (patterns.every(item => item.kind === 'custom')) return { kind: 'custom', expr: syntax.raw, ...at };
    return { kind: node.operator === '&&' ? 'all' : 'any', items: patterns, ...at };
  }
  if (node.kind === 'unary' && node.operator === '!' && syntax.kids[0].wrap === 0) {
    const inner = negatable(syntax.kids[0]);
    if (inner) return { ...inner, not: true, ...at } as ConditionPattern;
  }
  const plain = negatable(syntax);
  if (plain) return plain;
  if (node.kind === 'binary' && (OPERATORS as readonly string[]).includes(node.operator)) {
    const operator = node.operator as Operator;
    const [left, right] = syntax.kids;
    const field = textFieldOf(left);
    const word = stringOf(right);
    if (field && word !== undefined && (operator === '==' || operator === '!='))
      return { kind: 'text', ...field, operator, value: word, ...at };
    const leftNumber = numberOf(left);
    const rightNumber = numberOf(right);
    if (leftNumber.kind !== 'custom' && rightNumber.kind !== 'custom' && (leftNumber.kind !== 'fixed' || rightNumber.kind !== 'fixed'))
      return { kind: 'compare', left: leftNumber, operator, right: rightNumber, ...at };
  }
  return { kind: 'custom', expr: syntax.raw, ...at };
}

function syntaxOf(text: string): Syntax | undefined {
  try {
    return parseSyntax(text);
  } catch {
    return undefined;
  }
}

function formOf(value: unknown): { text?: string; form: FormulaForm } {
  if (typeof value === 'string') return { text: value, form: 'text' };
  if (value !== null && typeof value === 'object' && !Array.isArray(value) && Object.keys(value).length === 1
      && typeof (value as { expr?: unknown }).expr === 'string') return { text: (value as { expr: string }).expr, form: 'expr' };
  return { form: 'plain' };
}

/**
 * The pattern of a condition (`BooleanValue`, or a bare formula text): a plain yes/no, or the formula's pattern. A formula that
 * does not build back exactly stays `custom`.
 */
export function parseCondition(value: BooleanValue | string | unknown): Formula<ConditionPattern> {
  const { text, form } = formOf(value);
  if (text === undefined) {
    if (typeof value === 'boolean') return { pattern: { kind: 'always', value }, form };
    return { pattern: { kind: 'custom', expr: '' }, form, original: value };
  }
  const syntax = syntaxOf(text);
  const pattern = syntax ? conditionOf(syntax) : undefined;
  if (pattern && pattern.kind !== 'custom' && printFormula(conditionPrintable(pattern)) === text) return { pattern, form };
  return { pattern: { kind: 'custom', expr: text }, form };
}

/** The pattern of a number source (`NumberValue`, or a bare formula text); see `parseCondition`. */
export function parseNumber(value: NumberValue | string | unknown): Formula<NumberPattern> {
  const { text, form } = formOf(value);
  if (text === undefined) {
    if (typeof value === 'number' && Number.isFinite(value)) return { pattern: { kind: 'fixed', value }, form };
    return { pattern: { kind: 'custom', expr: '' }, form, original: value };
  }
  const pick = pickOf(text);
  if (pick) return { pattern: pick, form };
  const syntax = syntaxOf(text);
  const pattern = syntax ? numberOf(syntax) : undefined;
  if (pattern && pattern.kind !== 'custom' && printFormula(numberPrintable(pattern)) === text) return { pattern, form };
  return { pattern: { kind: 'custom', expr: text }, form };
}

// ------------------------------------------------------------------------------------------------- the option picked

const PICK_HEAD = /^coalesce\(first\(results\.([A-Za-z_][A-Za-z0-9_]*)\), ("(?:[^"\\]|\\.)*")\) == ("(?:[^"\\]|\\.)*") \? /;
const PICK_ELSE = ' : (';

/** The first index of `part` in `text` outside parentheses and strings, or -1. */
function topLevelIndex(text: string, part: string): number {
  let depth = 0;
  for (let i = 0; i < text.length; i++) {
    const char = text[i];
    if (char === '"') { for (i++; i < text.length && text[i] !== '"'; i++) if (text[i] === '\\') i++; continue; }
    if (depth === 0 && text.startsWith(part, i)) return i;
    if (char === '(') depth++;
    else if (char === ')') depth--;
  }
  return -1;
}

/** A fixed number or a "based on…" number written exactly as `text`: the values a pick may choose between. */
function pickValue(text: string): NumberPattern | undefined {
  const parsed = parseNumber(text).pattern;
  return (parsed.kind === 'fixed' || parsed.kind === 'based') && numberText(parsed) === text ? parsed : undefined;
}

/** The text of a pick pattern, as the converter writes it. */
export function pickText(pattern: Extract<NumberPattern, { kind: 'pick' }>): string {
  const head = (option: string) => `coalesce(first(results.${pattern.name}), ${JSON.stringify(pattern.fallback)}) == ${JSON.stringify(option)}`;
  let tail = numberText(pattern.otherwise);
  for (let i = pattern.cases.length - 1; i >= 0; i--) tail = `${head(pattern.cases[i].option)} ? ${numberText(pattern.cases[i].value)}${PICK_ELSE}${tail})`;
  return tail;
}

/** The pick pattern of a formula, when it is exactly one (two or more options, each a fixed or "based on…" number). */
function pickOf(text: string): Extract<NumberPattern, { kind: 'pick' }> | undefined {
  const cases: Array<{ option: string; value: NumberPattern }> = [];
  let name: string | undefined;
  let fallback: string | undefined;
  let rest = text;
  for (let match = PICK_HEAD.exec(rest); match; match = PICK_HEAD.exec(rest)) {
    if (name !== undefined && (match[1] !== name || match[2] !== fallback)) return undefined;
    name = match[1];
    fallback = match[2];
    const after = rest.slice(match[0].length);
    const at = topLevelIndex(after, PICK_ELSE);
    if (at < 0) return undefined;
    const value = pickValue(after.slice(0, at));
    const tail = after.slice(at + PICK_ELSE.length);
    if (!value || !tail.endsWith(')')) return undefined;
    let option: unknown;
    try { option = JSON.parse(match[3]); } catch { return undefined; }
    if (typeof option !== 'string') return undefined;
    cases.push({ option, value });
    rest = tail.slice(0, -1);
  }
  if (!cases.length || name === undefined || fallback === undefined) return undefined;
  const otherwise = pickValue(rest);
  if (!otherwise) return undefined;
  let fallbackText: unknown;
  try { fallbackText = JSON.parse(fallback); } catch { return undefined; }
  if (typeof fallbackText !== 'string') return undefined;
  const pattern = { kind: 'pick' as const, name, fallback: fallbackText, cases, otherwise };
  return pickText(pattern) === text ? pattern : undefined;
}

// ----------------------------------------------------------------------------------------------------------- building

const atom = (text: string, wrap?: number): Printable => ({ kind: 'atom', text, ...wrap && { wrap } });
const str = (text: string): Printable => atom(JSON.stringify(text));
const num = (value: number, wrap?: number): Printable =>
  value < 0 ? { kind: 'unary', operator: '-', operand: atom(String(-value)), ...wrap && { wrap } } : atom(String(value), wrap);
const call = (name: string, args: Printable[], wrap?: number): Printable => ({ kind: 'call', name, args, ...wrap && { wrap } });
const withWrap = (item: Printable, wrap?: number): Printable => wrap ? { ...item, wrap } : item;
const key = (root: string, id: string, bracket?: boolean) => bracket || !IDENTIFIER.test(id) ? `${root}[${JSON.stringify(id)}]` : `${root}.${id}`;

function quantityText(quantity: Quantity): Printable {
  switch (quantity.kind) {
    case 'level': case 'tier': return atom(`actor.${quantity.kind}`);
    case 'fear': return atom('gm.fear');
    case 'trait': return atom(`actor.${quantity.base ? 'base' : 'stats'}.traits.${quantity.trait}`);
    case 'stat': return atom(`actor.${quantity.base ? 'base' : 'stats'}.${quantity.stat}`);
    case 'track': return atom(`actor.tracks.${quantity.track}.${quantity.part}`);
    case 'free': return { kind: 'binary', operator: '-', left: atom(`actor.tracks.${quantity.track}.max`), right: atom(`actor.tracks.${quantity.track}.marked`) };
    case 'resource': return atom(key('resources', quantity.id, quantity.bracket));
    case 'state': return atom(key('state', quantity.id, quantity.bracket));
    case 'result': return atom(`${key('results', quantity.name)}${quantity.total ? '.total' : ''}`);
    case 'param': return atom(key('params', quantity.name));
    case 'event': return atom(`event.${quantity.field}`);
    case 'domainCards': return call(quantity.vault ? 'cardCount' : 'loadoutCount', [str(quantity.domain)]);
    case 'weaponDie': return call('weaponDie', [str(quantity.slot)]);
    case 'training': return call('companionTraining', [str(quantity.option)]);
    case 'listCount': case 'listSum': return call(quantity.kind === 'listCount' ? 'count' : 'sum', [atom(key('results', quantity.name))]);
    case 'rollRecord': return call('rollRecord', [atom('event.roll'), str(quantity.name)]);
  }
}

function basedPrintable(of: Quantity, steps: readonly BasedStep[]): Printable {
  let current = withWrap(quantityText(of), of.wrap);
  for (const step of steps) {
    const value = 'value' in step ? num(step.value, step.valueWrap) : undefined;
    switch (step.op) {
      case 'times': case 'plus': case 'minus': {
        const operator = step.op === 'times' ? '*' : step.op === 'plus' ? '+' : '-';
        current = step.before ? { kind: 'binary', operator, left: value!, right: current } : { kind: 'binary', operator, left: current, right: value! };
        break;
      }
      case 'divide':
        current = call(step.round === 'down' ? 'floor' : 'ceil', [{ kind: 'binary', operator: '/', left: current, right: value! }]);
        break;
      case 'roundDown': case 'roundUp': current = call(step.op === 'roundDown' ? 'floor' : 'ceil', [current]); break;
      case 'atLeast': case 'atMost':
        current = call(step.op === 'atLeast' ? 'max' : 'min', step.before ? [value!, current] : [current, value!]);
        break;
    }
    current = withWrap(current, step.wrap);
  }
  return current;
}

/** A custom part of a pattern, printed as written (with the precedence of its outermost operator). */
function customPrintable(expr: string, wrap?: number): Printable {
  const syntax = syntaxOf(expr);
  return { kind: 'atom', text: expr, precedence: syntax ? precedenceOf(syntax.node) : 0, ...wrap && { wrap } };
}

function numberPrintable(pattern: NumberPattern): Printable {
  switch (pattern.kind) {
    case 'fixed': return num(pattern.value, pattern.wrap);
    // The quantity's and steps' own parentheses; the number's outer ones are those of its last step (or its quantity).
    case 'based': return withWrap(basedPrintable(pattern.of, pattern.steps), pattern.wrap);
    case 'choice': return { kind: 'conditional', condition: conditionPrintable(pattern.when), yes: numberPrintable(pattern.then),
      no: numberPrintable(pattern.otherwise), ...pattern.wrap && { wrap: pattern.wrap } };
    case 'pick': return customPrintable(pickText(pattern), pattern.wrap);
    case 'custom': return customPrintable(pattern.expr, pattern.wrap);
  }
}

function conditionPrintable(pattern: ConditionPattern): Printable {
  const wrap = pattern.wrap;
  const negate = (inner: Printable, not?: boolean): Printable => not ? { kind: 'unary', operator: '!', operand: inner, ...wrap && { wrap } } : withWrap(inner, wrap);
  switch (pattern.kind) {
    case 'always': return atom(String(pattern.value), wrap);
    case 'all': case 'any': {
      const operator = pattern.kind === 'all' ? '&&' : '||';
      const [first, ...rest] = pattern.items.map(conditionPrintable);
      if (!first) return atom(pattern.kind === 'all' ? 'true' : 'false', wrap);
      // An item joined by the same operator (a group of the same kind, a roll result or custom formula made of "and"s inside "all
      // of these") keeps its own parentheses, so reading the formula again gives the same rows.
      const own = pattern.kind === 'all' ? 2 : 1;
      const items = [first, ...rest].map((item, i) => {
        const part = pattern.items[i];
        const same = part.kind === pattern.kind || (part.kind === 'outcome' || part.kind === 'custom') && item.kind === 'atom' && item.precedence === own;
        return same && !part.wrap ? { ...item, wrap: 1 } : item;
      });
      return withWrap(items.slice(1).reduce((left, right) => ({ kind: 'binary', operator, left, right }), items[0]), wrap);
    }
    case 'compare': return { kind: 'binary', operator: pattern.operator, left: numberPrintable(pattern.left), right: numberPrintable(pattern.right),
      ...wrap && { wrap } };
    case 'outcome': return customPrintable(pattern.outcome === 'totalAtLeast' ? totalAtLeast(pattern.total ?? 0) : ROLL_OUTCOMES[pattern.outcome], wrap);
    case 'flag': return negate('field' in pattern ? atom(`event.${pattern.field}`)
      : pattern.fact === 'hasSpellcast' ? atom('actor.hasSpellcast') : call('companionAvailable', []), pattern.not);
    case 'text': {
      const field = atom(`event.${pattern.field}`);
      return { kind: 'binary', operator: pattern.operator, left: pattern.lower ? call('lower', [field]) : field, right: str(pattern.value), ...wrap && { wrap } };
    }
    case 'tag': return negate(call('contains', [atom('event.roll.tags'), pattern.option ? call('optionTag', [str(pattern.tag)]) : str(pattern.tag)]), pattern.not);
    case 'has': return negate(call(HAS_CALLS[pattern.what], [str(pattern.name)]), pattern.not);
    case 'equipped': return negate(call('equipped', [str(pattern.item),
      ...pattern.thisOne ? [atom('source.id')] : pattern.id !== undefined ? [str(pattern.id)] : []]), pattern.not);
    case 'picked': return negate(call('contains', [atom(key(pattern.state ? 'state' : 'results', pattern.name)), str(pattern.value)]), pattern.not);
    case 'custom': return customPrintable(pattern.expr, wrap);
  }
}

/** The formula text of a condition pattern. */
export function conditionText(pattern: ConditionPattern): string {
  return printFormula(conditionPrintable(pattern));
}

/** The formula text of a number pattern. */
export function numberText(pattern: NumberPattern): string {
  return printFormula(numberPrintable(pattern));
}

/** A condition pattern stored the way it was (`{expr}`, a bare text or a plain yes/no). */
export function buildCondition(formula: Formula<ConditionPattern>): unknown {
  const { pattern, form } = formula;
  if (pattern.kind === 'custom' && formula.original !== undefined) return formula.original;
  if (form === 'plain' && pattern.kind === 'always' && !pattern.wrap) return pattern.value;
  const text = conditionText(pattern);
  return form === 'text' ? text : { expr: text };
}

/** A number pattern stored the way it was (`{expr}`, a bare text or a plain number). */
export function buildNumber(formula: Formula<NumberPattern>): unknown {
  const { pattern, form } = formula;
  if (pattern.kind === 'custom' && formula.original !== undefined) return formula.original;
  if (form === 'plain' && pattern.kind === 'fixed' && !pattern.wrap) return pattern.value;
  const text = numberText(pattern);
  return form === 'text' ? text : { expr: text };
}

// ------------------------------------------------------------------------------------------------------------ characters

/**
 * Task CE7: whose track or effect a step changes ("Whose", "To", "From"): you (no value), the character picked in an earlier
 * "Ask the player to pick characters" step (`coalesce(first(results.<name>), actor)`: the validator wants one character, and the
 * pick's first one is optional), or the current one inside a "For each…" over such a pick (`locals.<item>`). Anything else is a
 * custom formula, kept verbatim. Same round-trip guarantee as `parseNumber`.
 */
export type CharacterPattern = { kind: 'you' } | { kind: 'picked'; name: string } | { kind: 'each'; item: string } | { kind: 'custom'; expr: string };
/** The list a "For each…" goes through: the characters picked in an earlier step (`results.<name>`), or a custom formula. */
export type CharacterListPattern = { kind: 'picked'; name: string } | { kind: 'custom'; expr: string };

const BINDING = '([A-Za-z_][A-Za-z0-9_]*)';
const PICKED_CHARACTER = new RegExp(`^coalesce\\(first\\(results\\.${BINDING}\\), actor\\)$`);
const EACH_CHARACTER = new RegExp(`^locals\\.${BINDING}$`);
const PICKED_LIST = new RegExp(`^results\\.${BINDING}$`);

export function characterText(pattern: Exclude<CharacterPattern, { kind: 'you' }>): string {
  switch (pattern.kind) {
    case 'picked': return `coalesce(first(results.${pattern.name}), actor)`;
    case 'each': return `locals.${pattern.item}`;
    case 'custom': return pattern.expr;
  }
}

export function characterListText(pattern: CharacterListPattern): string {
  return pattern.kind === 'picked' ? `results.${pattern.name}` : pattern.expr;
}

/** The pattern of a character field; an unset field is "you". */
export function parseCharacter(value: unknown): Formula<CharacterPattern> {
  if (value === undefined) return { pattern: { kind: 'you' }, form: 'expr' };
  const { text, form } = formOf(value);
  if (text === undefined) return { pattern: { kind: 'custom', expr: '' }, form, original: value };
  const picked = PICKED_CHARACTER.exec(text);
  const each = EACH_CHARACTER.exec(text);
  const pattern: CharacterPattern = picked ? { kind: 'picked', name: picked[1] } : each ? { kind: 'each', item: each[1] } : { kind: 'custom', expr: text };
  return { pattern, form };
}

/** A character pattern stored the way it was (`{expr}` or a bare text); "you" removes the field (undefined). */
export function buildCharacter(formula: Formula<CharacterPattern>): unknown {
  const { pattern, form } = formula;
  if (pattern.kind === 'custom' && formula.original !== undefined) return formula.original;
  if (pattern.kind === 'you') return undefined;
  const text = characterText(pattern);
  return form === 'text' ? text : { expr: text };
}

export function parseCharacterList(value: unknown): Formula<CharacterListPattern> {
  const { text, form } = formOf(value);
  if (text === undefined) return { pattern: { kind: 'custom', expr: '' }, form, original: value };
  const picked = PICKED_LIST.exec(text);
  return { pattern: picked ? { kind: 'picked', name: picked[1] } : { kind: 'custom', expr: text }, form };
}

export function buildCharacterList(formula: Formula<CharacterListPattern>): unknown {
  const { pattern, form } = formula;
  if (pattern.kind === 'custom' && formula.original !== undefined) return formula.original;
  const text = characterListText(pattern);
  return form === 'text' ? text : { expr: text };
}

// ---------------------------------------------------------------------------------------------------------- plain words

/**
 * What the words need to name things by their labels, never by internal names: resources, saved values, effects (as the summary's
 * `SummaryNames`), plus the step that produced each earlier result, the options of each "pick" step and this entry's roll options.
 */
export interface FormulaNames {
  /** A label, or undefined for a shared pool binding without one. */
  resources?: Record<string, string | undefined>;
  states?: Record<string, string | undefined>;
  effects?: Record<string, string>;
  /** The plain name of the step that remembers each result (`as`). */
  results?: Record<string, string>;
  /** The option labels of each "pick" step by its result name and option id. */
  choices?: Record<string, Record<string, string>>;
  /** Roll option labels by option id (`presentation.optionId`). */
  options?: Record<string, string>;
}

/** An internal id is never id-shaped on its own when it reads like a name ("Deathrun"); "wild-surge" or "heal_2" does. */
export const ID_SHAPED = /^[a-z0-9]+([-_.:][a-z0-9]+)*$/;
const fill = (template: string, values: Record<string, string | number>) =>
  template.replace(/\{(\w+)\}/g, (match, name: string) => values[name] !== undefined ? String(values[name]) : match);
const quote = (text: string) => fill(FORMULA_WORDS.quoted, { text });

/** Words for things named by id, from the summary (labels, or a description such as "a resource of this entry"). */
export interface Namer {
  resource(id: string): string;
  state(id: string): string;
  effect(key: string): string;
}

function quantityWords(quantity: Quantity, names: FormulaNames, namer: Namer): string {
  const result = (name: string) => names.results?.[name] ? fill(FORMULA_WORDS.result, { step: names.results[name] }) : FORMULA_WORDS.anEarlierResult;
  switch (quantity.kind) {
    case 'level': case 'tier': case 'fear': return QUANTITY_WORDS[quantity.kind];
    case 'trait': return QUANTITY_WORDS[`${quantity.base ? 'baseTrait' : 'trait'}:${quantity.trait}`];
    case 'stat': return QUANTITY_WORDS[`${quantity.base ? 'base' : 'stat'}:${quantity.stat}`] ?? QUANTITY_WORDS[`stat:${quantity.stat}`];
    case 'track': return QUANTITY_WORDS[`track:${quantity.track}.${quantity.part}`] ?? quote(`${quantity.track} ${quantity.part}`);
    case 'free': return QUANTITY_WORDS[`free:${quantity.track}`];
    case 'resource': return namer.resource(quantity.id);
    case 'state': return namer.state(quantity.id);
    case 'result': return quantity.total ? fill(FORMULA_WORDS.resultTotal, { result: result(quantity.name) }) : result(quantity.name);
    case 'param': return ID_SHAPED.test(quantity.name) || quantity.name.length > 24 ? FORMULA_WORDS.param : fill(FORMULA_WORDS.paramNamed, { name: quantity.name });
    case 'event': return EVENT_FIELD_WORDS[quantity.field]?.name ?? quote(quantity.field);
    case 'domainCards': return fill(quantity.vault ? FORMULA_WORDS.domainCardsVault : FORMULA_WORDS.domainCards, { domain: quantity.domain });
    case 'weaponDie': return fill(FORMULA_WORDS.weaponDie, { slot: SLOT_WORDS[quantity.slot] });
    case 'training': return fill(FORMULA_WORDS.training, { option: quantity.option });
    case 'listCount': return fill(FORMULA_WORDS.listCount, { result: result(quantity.name) });
    case 'listSum': return fill(FORMULA_WORDS.listSum, { result: result(quantity.name) });
    case 'rollRecord': return fill(FORMULA_WORDS.rollRecord, { name: quantity.name });
  }
}

/** A number pattern in words, or undefined for a custom formula. */
export function describeNumber(pattern: NumberPattern, names: FormulaNames, namer: Namer): string | undefined {
  switch (pattern.kind) {
    case 'fixed': return String(pattern.value);
    case 'based': return pattern.steps.reduce((words, step) => {
      const phrase = BASED_STEPS[step.op];
      const text = fill('before' in step && step.before && phrase.before ? phrase.before : phrase.words, { x: words, n: 'value' in step ? step.value : '' });
      return step.op === 'divide' ? fill(BASED_STEPS[step.round === 'down' ? 'roundDown' : 'roundUp'].words, { x: text }) : text;
    }, quantityWords(pattern.of, names, namer));
    case 'choice': {
      const when = describeCondition(pattern.when, names, namer);
      const then = describeNumber(pattern.then, names, namer);
      const otherwise = describeNumber(pattern.otherwise, names, namer);
      return when && then && otherwise ? fill(FORMULA_WORDS.choice, { then, when, otherwise }) : undefined;
    }
    case 'pick': {
      const option = (id: string) => quote(names.choices?.[pattern.name]?.[id] ?? id);
      const parts = pattern.cases.map(item => {
        const value = describeNumber(item.value, names, namer);
        return value === undefined ? undefined : fill(FORMULA_WORDS.pickCase, { value, option: option(item.option) });
      });
      const otherwise = describeNumber(pattern.otherwise, names, namer);
      if (otherwise === undefined || parts.some(part => part === undefined)) return undefined;
      return fill(FORMULA_WORDS.pick, { cases: parts.join(FORMULA_WORDS.listJoin), otherwise });
    }
    case 'custom': return undefined;
  }
}

/** A condition pattern in words, or undefined when a part of it is a custom formula the caller must word itself. */
export function describeCondition(pattern: ConditionPattern, names: FormulaNames, namer: Namer, nested = false): string | undefined {
  const pick = <T extends string>(not: boolean | undefined, yes: T, no: T) => not ? no : yes;
  switch (pattern.kind) {
    case 'always': return undefined;
    case 'all': case 'any': {
      const items = pattern.items.map(item => describeCondition(item, names, namer, true));
      if (items.some(item => item === undefined)) return undefined;
      const joiner = pattern.kind === 'all' ? FORMULA_WORDS.and : FORMULA_WORDS.or;
      const text = items.join(joiner);
      return nested ? fill(pattern.kind === 'all' ? FORMULA_WORDS.bothGroup : FORMULA_WORDS.eitherGroup, { items: text }) : text;
    }
    case 'compare': {
      const left = describeNumber(pattern.left, names, namer);
      const right = describeNumber(pattern.right, names, namer);
      return left && right ? fill(FORMULA_WORDS.compare, { left, operator: OPERATOR_WORDS[pattern.operator], right }) : undefined;
    }
    case 'outcome': return fill(OUTCOME_PHRASES[pattern.outcome], { n: pattern.total ?? 0 });
    case 'flag': {
      const words = 'field' in pattern ? EVENT_FIELD_WORDS[pattern.field] : FLAG_WORDS[pattern.fact];
      const text = pattern.not ? words?.no : words?.yes;
      return text;
    }
    case 'text': {
      let field = EVENT_FIELD_WORDS[pattern.field]?.name ?? quote(pattern.field);
      if (pattern.lower) field = fill(FORMULA_WORDS.lowerText, { field });
      const value = TEXT_VALUE_WORDS[pattern.field]?.[pattern.value] ?? quote(pattern.value);
      return fill(pattern.operator === '==' ? FORMULA_WORDS.textIs : FORMULA_WORDS.textIsNot, { field, value });
    }
    case 'tag': {
      if (pattern.option) {
        const label = names.options?.[pattern.tag];
        return label ? fill(pick(pattern.not, FORMULA_WORDS.option, FORMULA_WORDS.optionNot), { option: label })
          : pick(pattern.not, FORMULA_WORDS.anyOption, FORMULA_WORDS.anyOptionNot);
      }
      const tag = TAG_WORDS[pattern.tag] ?? fill(FORMULA_WORDS.tagged, { tag: pattern.tag });
      return fill(pick(pattern.not, FORMULA_WORDS.tagIs, FORMULA_WORDS.tagIsNot), { tag });
    }
    case 'has': {
      if (pattern.what === 'effect') return fill(pick(pattern.not, FORMULA_WORDS.hasEffect, FORMULA_WORDS.hasEffectNot), { effect: namer.effect(pattern.name) });
      const template = {
        effectTag: [FORMULA_WORDS.hasEffectTag, FORMULA_WORDS.hasEffectTagNot], feature: [FORMULA_WORDS.hasFeature, FORMULA_WORDS.hasFeatureNot],
        sheetFeature: [FORMULA_WORDS.hasSheetFeature, FORMULA_WORDS.hasSheetFeatureNot], pool: [FORMULA_WORDS.hasPool, FORMULA_WORDS.hasPoolNot],
        card: [FORMULA_WORDS.hasCard, FORMULA_WORDS.hasCardNot], loadout: [FORMULA_WORDS.inLoadout, FORMULA_WORDS.inLoadoutNot],
      }[pattern.what];
      return fill(template[pattern.not ? 1 : 0], { name: pattern.name });
    }
    case 'equipped': {
      const item = EQUIPMENT_WORDS[pattern.item];
      if (pattern.thisOne) return fill(pick(pattern.not, FORMULA_WORDS.equippedThis, FORMULA_WORDS.equippedThisNot), { item: item.one });
      if (pattern.id !== undefined) return fill(pick(pattern.not, FORMULA_WORDS.equippedNamed, FORMULA_WORDS.equippedNamedNot), { item: item.one, name: pattern.id });
      return fill(pick(pattern.not, FORMULA_WORDS.equippedAny, FORMULA_WORDS.equippedAnyNot), { item: item.any });
    }
    case 'picked': {
      const label = pattern.state ? undefined : names.choices?.[pattern.name]?.[pattern.value];
      const option = label ? quote(label) : ID_SHAPED.test(pattern.value) && /[-_.:]/.test(pattern.value) ? FORMULA_WORDS.aParticularOption : quote(pattern.value);
      if (pattern.state)
        return fill(pick(pattern.not, FORMULA_WORDS.stateHolds, FORMULA_WORDS.stateHoldsNot), { state: namer.state(pattern.name), option });
      return fill(pick(pattern.not, FORMULA_WORDS.picked, FORMULA_WORDS.pickedNot), { option });
    }
    case 'custom': return undefined;
  }
}

/**
 * A formula in words for the summary: its condition or number pattern in words, or undefined when it has no pattern (or a part
 * of it is custom), leaving the caller's fallback.
 */
export function describeFormula(expr: string, names: FormulaNames, namer: Namer): string | undefined {
  const condition = parseCondition(expr).pattern;
  if (condition.kind !== 'custom') {
    const words = describeCondition(condition, names, namer);
    if (words !== undefined) return words;
  }
  const number = parseNumber(expr).pattern;
  return number.kind !== 'custom' ? describeNumber(number, names, namer) : undefined;
}

// ------------------------------------------------------------------------------------------------- context-aware choices

/**
 * Where a formula is edited: the rule's kind (`ruleContext`) and the names this entry and the steps before it declare. The
 * formula scope is built from the validator's own pieces (`eventScope`, the roll shapes), so the choices offered are exactly the
 * ones the validator accepts in that rule.
 */
export interface FormulaPlace {
  context: RuleContext;
  /** Resource ids of this entry (number). */
  resources?: readonly string[];
  /** Saved values by id with their type. */
  states?: Readonly<Record<string, ValueType>>;
  /** Earlier results by name with their type. */
  results?: Readonly<Record<string, ValueType>>;
  /** Parameters of a template or effect, by name with their type. */
  params?: Readonly<Record<string, ValueType>>;
}

/** The formula scope of a place: the same top-level names and event fields the validator gives a rule of that kind. */
export function formulaScope(place: FormulaPlace): Record<string, ValueType> {
  const scope: Record<string, ValueType> = {
    actor: 'actor', source: { object: { id: 'string', name: 'string', category: 'string' } }, gm: { object: { fear: 'number' } },
    resources: { object: Object.fromEntries((place.resources ?? []).map(id => [id, 'number' as const])) },
    state: { object: { ...place.states } }, entities: { object: {} }, modes: { object: {} },
    character: { object: { class: 'string', subclass: 'string', ancestries: { array: 'string', maxItems: 2 }, community: 'string', ancestry: 'string',
      ancestryFeature: { optional: 'string' } } },
    params: { object: { ...place.params } }, results: { object: { ...place.results } }, locals: { object: {} },
  };
  const context = place.context;
  if (context === 'rollBefore') scope.event = { object: { roll: ROLL_CONTEXT } };
  else if (context === 'rollAfter') scope.event = { object: { roll: 'roll' } };
  else if (context === 'claim') scope.event = { object: { claim: { object: { source: 'actor' } } } };
  else if (context.startsWith('event:')) {
    const event = eventScope(context.slice('event:'.length));
    if (event) scope.event = event;
  }
  return scope;
}

/** Whether a formula is valid at a place and of the expected type (the validator's type check). */
export function acceptsFormula(text: string, place: FormulaPlace, expected: 'boolean' | 'number'): boolean {
  try {
    const type = expressionType(parseSyntax(text).node as ExpressionNode, formulaScope(place));
    return isAssignable(type, expected);
  } catch {
    return false;
  }
}

/** Every quantity a "based on…" number or comparison could read, before filtering by place (`offeredQuantities`). */
export function candidateQuantities(place: FormulaPlace): Quantity[] {
  const list: Quantity[] = [{ kind: 'level' }, { kind: 'tier' }];
  for (const trait of TRAITS) list.push({ kind: 'trait', trait });
  for (const stat of STATS) list.push({ kind: 'stat', stat: stat as StatName });
  for (const trait of TRAITS) list.push({ kind: 'trait', trait, base: true });
  for (const stat of BASE_STATS) list.push({ kind: 'stat', stat: stat as StatName, base: true });
  for (const track of TRACKS)
    for (const part of track === 'hope' ? ['current', 'max'] as const : track === 'gold' ? ['current'] as const : ['marked', 'max', 'available'] as const)
      list.push({ kind: 'track', track, part });
  list.push({ kind: 'fear' });
  for (const id of place.resources ?? []) list.push({ kind: 'resource', id });
  for (const id of Object.keys(place.states ?? {})) list.push({ kind: 'state', id });
  for (const name of Object.keys(place.results ?? {})) list.push({ kind: 'result', name }, { kind: 'result', name, total: true },
    { kind: 'listCount', name }, { kind: 'listSum', name });
  for (const name of Object.keys(place.params ?? {})) list.push({ kind: 'param', name });
  for (const [field, type] of EVENT_FIELDS) if (type === 'number') list.push({ kind: 'event', field });
  list.push({ kind: 'domainCards', domain: '' }, { kind: 'domainCards', domain: '', vault: true },
    { kind: 'weaponDie', slot: 'primary' }, { kind: 'weaponDie', slot: 'secondary' }, { kind: 'training', option: '' },
    { kind: 'rollRecord', name: 'record' });
  return list;
}

/** The quantities a number at this place may be based on: those whose formula the validator accepts there as a number. */
export function offeredQuantities(place: FormulaPlace): Quantity[] {
  return candidateQuantities(place).filter(quantity => acceptsFormula(printFormula(quantityText(quantity)), place, 'number'));
}

/**
 * The condition rows an "Only if…" at this place may offer, one example of each (the editor fills in names and numbers): the
 * comparisons of every offered quantity, the roll results, the event's yes/no facts and words, roll tags and options, effects,
 * features, cards, equipment and earlier picks. Each is offered only where the validator accepts its formula.
 */
export function offeredConditions(place: FormulaPlace): ConditionPattern[] {
  return candidateConditions(place).filter(pattern => acceptsFormula(conditionText(pattern), place, 'boolean'));
}

/** One example of every condition row, before filtering by place (`offeredConditions`). */
export function candidateConditions(place: FormulaPlace): ConditionPattern[] {
  const list: ConditionPattern[] = [{ kind: 'always', value: true }];
  for (const of of candidateQuantities(place)) list.push({ kind: 'compare', left: { kind: 'based', of, steps: [] }, operator: '>=', right: { kind: 'fixed', value: 1 } });
  for (const outcome of Object.keys(ROLL_OUTCOMES) as RollOutcome[]) list.push({ kind: 'outcome', outcome });
  list.push({ kind: 'outcome', outcome: 'totalAtLeast', total: 13 });
  for (const [field, type] of EVENT_FIELDS) {
    if (type === 'boolean') list.push({ kind: 'flag', field });
    if (type === 'string') list.push({ kind: 'text', field, operator: '==', value: '' });
  }
  list.push({ kind: 'text', field: 'roll.weaponRange', operator: '==', value: 'melee', lower: true });
  list.push({ kind: 'flag', fact: 'companionAvailable' }, { kind: 'flag', fact: 'hasSpellcast' });
  list.push({ kind: 'tag', tag: 'attack' }, { kind: 'tag', tag: 'option', option: true });
  for (const what of Object.keys(HAS_CALLS) as HasWhat[]) list.push({ kind: 'has', what, name: '' });
  for (const item of ['armor', 'weapons', 'items'] as const) list.push({ kind: 'equipped', item }, { kind: 'equipped', item, thisOne: true });
  for (const [name, type] of Object.entries(place.results ?? {}))
    if (typeof type === 'object' && 'array' in type && type.array === 'string') list.push({ kind: 'picked', name, value: '' });
  for (const [name, type] of Object.entries(place.states ?? {}))
    if (typeof type === 'object' && 'array' in type && type.array === 'string') list.push({ kind: 'picked', name, value: '', state: true });
  return list;
}
