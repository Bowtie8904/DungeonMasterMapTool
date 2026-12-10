// The "In plain words" summary of a behaviour (docs/CATALOG_EDITOR.md): its trigger, condition and steps as sentences a
// GM without technical background can read, generated from the descriptors. It reads any JSON (an entry being edited may be
// incomplete or carry fields the editor does not know) and never throws, never prints JSON, `undefined` or `[object Object]`:
// what it cannot put in words is "a custom value". Formulas with a pattern (expressions.ts) are put in words; a short
// custom formula is quoted, a long one is "a custom formula". Pass `describeExpression` to word them differently.

import { isObject } from '../core/util/json';
import { AUDIENCE_SUBJECT, EVENTS, NOUNS, PERIOD_SHORT, ROLL_ON_OPTIONS, SETTING_PHRASES, SHAPES, STEPS, SUMMARY_TIDY, TRACK_ONE, TRACK_OPTIONS,
  VALUE_WORDS, WHEN_PHRASES, REPORT_PHRASES } from './descriptors';
import { ownReportLines, reportedDice, reportMode } from './chat-report';
import { describeFormula, parseCharacter, parseCharacterList } from './expressions';
import { CHARACTER_WORDS } from './expression-words';
import type { FieldDescriptor, IdRef, StepDescriptor, SummaryVariant } from './types';

/** The one field of a mixed list's object rows (a `list` with an `item` kind and one field), or undefined for another field. */
export function mixedKey(field: FieldDescriptor): string | undefined {
  const keys = field.kind === 'list' && field.item && field.fields ? Object.keys(field.fields) : [];
  return keys.length === 1 ? keys[0] : undefined;
}
import { capitalize } from '../core/util/format';

export interface SummaryLine {
  text: string;
  children?: SummaryLine[];
}

export interface RuleSummary {
  /** "Before you make an attack roll". */
  when: string;
  /** ", you may choose to" for a behaviour the player chooses. */
  choice?: string;
  /** "only if …", when the rule has a condition. */
  condition?: string;
  steps: SummaryLine[];
  /** "Chat report: …", whether and what the behaviour posts to the chat; absent when its kind posts no report of its own. */
  report?: string;
}

/**
 * What the summary needs to name the things an automation declares by their labels instead of their internal names
 * (`summaryNames`): the GM never sees a counter, resource, saved value, behaviour or effect id.
 */
export interface SummaryNames {
  /** Resource and pool-binding labels by local id; a binding without a label is a shared pool. */
  resources: Record<string, string | undefined>;
  /** Counters by id: their uses and reset period. */
  counters: Record<string, { max: unknown; per: unknown }>;
  /** Saved values by id: their editable field's label, if the sheet shows one. */
  states: Record<string, string | undefined>;
  /** Behaviour labels by rule id. */
  rules: Record<string, string | undefined>;
  /** Effect names by effect key (effects the automation applies or switches to). */
  effects: Record<string, string>;
  /** The plain name of the step that remembers each result (`as`), so a formula reading it names the step. */
  results: Record<string, string>;
  /** The option labels of each "pick" step by its result name and option id. */
  choices: Record<string, Record<string, string>>;
  /** Roll option labels by option id (`presentation.optionId`). */
  options: Record<string, string>;
  /** Sheet button menu labels by menu id (`presentation.actionMenus`). */
  menus: Record<string, string | undefined>;
}

export interface SummaryOptions {
  /** Words for a formula; default: the formula quoted. */
  describeExpression?: (expr: string) => string;
  /** The declarations of the automation the behaviour belongs to (`summaryNames`). */
  names?: Partial<SummaryNames>;
  /** Words for the current item of the "For each…" steps around (`locals.<item>`), such as "that character". */
  locals?: Record<string, string>;
}

/** Whether a result is the pick of an "Ask the player to pick characters" step. */
const isCharacterPick = (name: string, names: Partial<SummaryNames> | undefined) => names?.results?.[name] === STEPS.selectTargets.name;

const fill = (template: string, values: Record<string, string>) => template.replace(/\{(\w+)\}/g, (match, key: string) => values[key] ?? match);

/** A noun for one and for many ("Armor Slot", "Armor Slots"). */
type Noun = { one: string; many: string };

const PLAIN_AMOUNT = /^-?\d+(\.\d+)?( to -?\d+(\.\d+)?)?$/;

/**
 * An amount with its noun in the right number: "1 use", "3 uses", "1 to 3 characters"; "all Stress" for everything;
 * a worked-out amount reads "Stress equal to your level".
 */
export function amountWords(amount: string, noun: Noun, kind: 'number' | 'all' | 'formula' = PLAIN_AMOUNT.test(amount) ? 'number' : 'formula'): string {
  if (kind === 'all') return `${amount} ${noun.many}`;
  if (kind === 'formula') return fill(VALUE_WORDS.equalTo, { noun: noun.many, amount });
  return `${amount} ${amount === '1' ? noun.one : noun.many}`;
}

/** A "Uses per …" in words: "1 use per long rest", "3 uses per rest". */
export function usesWords(max: unknown, per: unknown): string {
  const period = typeof per === 'string' ? PERIOD_SHORT[per] : undefined;
  return typeof max === 'number' && period ? fill(VALUE_WORDS.uses, { max: amountWords(String(max), NOUNS.use), period }) : VALUE_WORDS.usesUnknown;
}

/** Fills `{value}` and `{value*noun}` (a `NOUNS` key) of a setting phrase. */
const fillCount = (template: string, values: Record<string, string>) => template
  .replace(/\{(\w+)\*(\w+)\}/g, (match, key: string, noun: string) => values[key] !== undefined && NOUNS[noun] ? amountWords(values[key], NOUNS[noun]) : match)
  .replace(/\{(\w+)\}/g, (match, key: string) => values[key] ?? match);
const isScalar = (value: unknown): value is string | number | boolean =>
  typeof value === 'string' || typeof value === 'number' && Number.isFinite(value) || typeof value === 'boolean';

/** Longer formulas are not quoted in the summary (words the common ones). */
const MAX_FORMULA = 60;

/** The default words for a formula: its pattern in words, a few other shapes by name, anything else quoted. */
export function describeExpressionDefault(expr: string, names: Partial<SummaryNames> = {}): string {
  const text = expr.trim();
  if (/^-?\d+(\.\d+)?$/.test(text)) return text;
  if (text === 'true') return VALUE_WORDS.always;
  if (text === 'false') return VALUE_WORDS.never;
  const words = describeFormula(text, names, {
    resource: id => refWords('resource', id, names), state: id => refWords('state', id, names), effect: key => refWords('effect', key, names),
  });
  if (words !== undefined) return words;
  const path = /^(results|locals|params|resources|state)\.([A-Za-z_][A-Za-z0-9_]*)$/.exec(text);
  if (path) {
    const name = path[2];
    switch (path[1]) {
      case 'results': return fill(VALUE_WORDS.result, { name });
      case 'locals': return fill(VALUE_WORDS.local, { name });
      case 'params': return fill(VALUE_WORDS.param, { name });
      case 'resources': return refWords('resource', name, names);
      default: return refWords('state', name, names);
    }
  }
  return text.length > MAX_FORMULA ? VALUE_WORDS.longFormula : fill(VALUE_WORDS.formula, { expr: text });
}

/** An internal id is never id-shaped on its own when it reads like a name ("Deathrun"); "wild-surge" or "heal_2" does. */
const ID_SHAPED = /^[a-z0-9]+([-_.:][a-z0-9]+)*$/;

/** A thing an `id` field names, by its label or described ("one of its uses (1 per long rest)"), never by the id itself. */
function refWords(ref: IdRef, id: string, names: Partial<SummaryNames>): string {
  const labelled = (label: string | undefined) => label?.trim() ? fill(VALUE_WORDS.labelled, { label }) : undefined;
  switch (ref) {
    case 'counter': {
      const counter = names.counters?.[id];
      return counter ? usesWords(counter.max, counter.per) : VALUE_WORDS.usesUnknown;
    }
    case 'otherCounter': return VALUE_WORDS.otherUses;
    case 'resource':
      return labelled(names.resources?.[id]) ?? (names.resources && Object.hasOwn(names.resources, id) ? VALUE_WORDS.sharedPool : VALUE_WORDS.ownResource);
    case 'pool': return VALUE_WORDS.sharedPool;
    case 'state': return labelled(names.states?.[id]) ?? VALUE_WORDS.savedValue;
    case 'rule': return labelled(names.rules?.[id]) ?? VALUE_WORDS.rule;
    case 'effect': return labelled(names.effects?.[id]) ?? (ID_SHAPED.test(id) ? VALUE_WORDS.effect : fill(VALUE_WORDS.labelled, { label: id }));
    case 'entry': {
      const name = id.replace(/^(feat|card|weapon|armor|item):/, '');
      return name !== id && name.trim() ? fill(VALUE_WORDS.labelled, { label: name }) : VALUE_WORDS.entry;
    }
    case 'template': return VALUE_WORDS.template;
    case 'handler': return VALUE_WORDS.handler;
    case 'mode': return VALUE_WORDS.mode;
    case 'entity': return VALUE_WORDS.entity;
    case 'craft': return VALUE_WORDS.craft;
    case 'restMove': return VALUE_WORDS.restMove;
    case 'actionMenu': return labelled(names.menus?.[id]) ?? VALUE_WORDS.actionMenu;
  }
}

class Words {
  constructor(private readonly options: SummaryOptions) {}

  expression(value: unknown): string | undefined {
    if (!isObject(value) || typeof value.expr !== 'string') return undefined;
    return this.options.describeExpression ? this.options.describeExpression(value.expr) : describeExpressionDefault(value.expr, this.options.names);
  }

  number(value: unknown): string | undefined {
    if (typeof value === 'number' && Number.isFinite(value)) return String(value);
    return this.expression(value);
  }

  dice(value: unknown): string | undefined {
    if (!isObject(value)) return this.expression(value);
    const count = typeof value.count === 'number' ? String(value.count) : undefined;
    const sides = typeof value.sides === 'number' ? String(value.sides) : undefined;
    if (count === undefined || sides === undefined) return VALUE_WORDS.diceFormula;
    const bonus = typeof value.bonus === 'number' && value.bonus !== 0 ? (value.bonus > 0 ? `+${value.bonus}` : String(value.bonus))
      : isObject(value.bonus) ? ` + ${this.expression(value.bonus)}` : '';
    return `${value.subtract === true ? '−' : ''}${count}d${sides}${bonus}`;
  }

  /** What a resource field counts, for one and for many: "Armor Slot(s)", "point(s) of the shared pool", "“Favor”". */
  resourceNoun(value: unknown): Noun | undefined {
    if (!isObject(value)) return undefined;
    if (typeof value.track === 'string') {
      const many = this.resource(value);
      return many === undefined ? undefined : { one: TRACK_ONE[value.track] ?? many, many };
    }
    if (typeof value.resource === 'string') {
      const names = this.options.names ?? {};
      const label = names.resources?.[value.resource];
      if (label?.trim()) {
        const words = fill(VALUE_WORDS.labelled, { label });
        return { one: words, many: words };
      }
      return names.resources && Object.hasOwn(names.resources, value.resource) ? NOUNS.poolPoint : NOUNS.resourcePoint;
    }
    const words = this.expression(value);
    return words === undefined ? undefined : { one: words, many: words };
  }

  /** An amount field with its noun ("3 Hope", "1 Armor Slot", "all Stress", "Hope equal to your level"). */
  amount(value: unknown, descriptor: FieldDescriptor | undefined, noun: Noun): string | undefined {
    if (typeof value === 'number' && Number.isFinite(value)) return amountWords(String(value), noun, 'number');
    const words = this.value(value, descriptor);
    if (words === undefined) return undefined;
    const option = descriptor?.options?.some(item => item.value === value);
    return amountWords(words, noun, option ? 'all' : isObject(value) ? 'formula' : undefined);
  }

  resource(value: unknown): string | undefined {
    if (!isObject(value)) return undefined;
    if (typeof value.track === 'string') return TRACK_OPTIONS.find(option => option.value === value.track)?.label ?? `“${value.track}”`;
    if (typeof value.resource === 'string') return refWords('resource', value.resource, this.options.names ?? {});
    return this.expression(value);
  }

  /** A value in words by its field descriptor; undefined when it is not set. */
  value(value: unknown, descriptor: FieldDescriptor | undefined): string | undefined {
    if (value === undefined || value === null) return undefined;
    const character = descriptor?.character ? this.character(value, descriptor.character) : undefined;
    if (character !== undefined) return character;
    const expression = this.expression(value);
    if (expression !== undefined) return expression;
    const label = (item: unknown) => descriptor?.options?.find(option => option.value === item)?.label;
    if (descriptor?.ref) {
      const ref = descriptor.ref;
      const one = (item: unknown) => typeof item === 'string' ? refWords(ref, item, this.options.names ?? {}) : undefined;
      return Array.isArray(value) ? this.join(value.map(one), VALUE_WORDS.andJoin) : one(value) ?? VALUE_WORDS.custom;
    }
    switch (descriptor?.kind) {
      case 'choice': case 'period': case 'duration': {
        if (Array.isArray(value)) return this.join(value.map(item => label(item) ?? this.value(item, undefined)), VALUE_WORDS.andJoin);
        return label(value) ?? (isScalar(value) ? `“${String(value)}”` : VALUE_WORDS.custom);
      }
      case 'resource': return this.resource(value) ?? VALUE_WORDS.custom;
      case 'dice': return this.dice(value) ?? VALUE_WORDS.custom;
      case 'toggle': return value === false ? VALUE_WORDS.no : VALUE_WORDS.yes;
      case 'condition': return value === true ? VALUE_WORDS.always : value === false ? VALUE_WORDS.never : VALUE_WORDS.custom;
      case 'effect': return isObject(value) && typeof value.name === 'string' ? value.name : VALUE_WORDS.custom;
      case 'number': case 'whole': case 'decimal':
        return label(value) ?? this.number(value) ?? VALUE_WORDS.custom;
      case 'options':
        return Array.isArray(value)
          ? this.join(value.map(option => isObject(option) && typeof option.label === 'string' ? `“${option.label}”` : undefined), VALUE_WORDS.orJoin)
          : VALUE_WORDS.custom;
      case 'steps':
        return Array.isArray(value) ? value.length ? fill(VALUE_WORDS.steps, { count: String(value.length) }) : VALUE_WORDS.noSteps : VALUE_WORDS.custom;
      case 'list':
        if (!Array.isArray(value)) return VALUE_WORDS.custom;
        // A list of fixed choices means "any of these" ("Severe or Massive").
        if (descriptor.options) return this.join(value.map(item => label(item) ?? (isScalar(item) ? String(item) : undefined)), VALUE_WORDS.orJoin);
        if (mixedKey(descriptor)) {
          // A mixed list's object rows by their one field ("Rope, Heal ingredient").
          const key = mixedKey(descriptor)!;
          return this.join(value.map(item => isScalar(item) ? String(item) : isObject(item) && isScalar(item[key]) ? String(item[key]) : undefined),
            VALUE_WORDS.listJoin);
        }
        return value.every(isScalar) ? this.join(value.map(String), VALUE_WORDS.listJoin) : fill(VALUE_WORDS.list, { count: String(value.length) });
      case 'numbers':
        return isObject(value) ? this.join(Object.entries(value).map(([key, item]) => {
          const words = Array.isArray(item) ? item.every(isScalar) ? item.join('/') : undefined : this.number(item);
          return words === undefined ? undefined : `${key} ${words}`;
        }), VALUE_WORDS.listJoin) : VALUE_WORDS.custom;
      case 'values':
        return isObject(value) ? this.join(Object.keys(value), VALUE_WORDS.listJoin) : VALUE_WORDS.custom;
      case 'group': case 'automation': return VALUE_WORDS.group;
      default:
        if (isScalar(value)) return typeof value === 'boolean' ? value ? VALUE_WORDS.yes : VALUE_WORDS.no : String(value);
        if (Array.isArray(value)) return value.every(isScalar) ? this.join(value.map(String), VALUE_WORDS.listJoin)
          : fill(VALUE_WORDS.list, { count: String(value.length) });
        return VALUE_WORDS.custom;
    }
  }

  /** A character field in words ("the picked character", "that character"), or undefined for the usual words. */
  character(value: unknown, kind: 'one' | 'list'): string | undefined {
    if (kind === 'list') {
      const pattern = parseCharacterList(value).pattern;
      return pattern.kind === 'picked' && isCharacterPick(pattern.name, this.options.names) ? CHARACTER_WORDS.summaryList : undefined;
    }
    const pattern = parseCharacter(value).pattern;
    if (pattern.kind === 'picked' && isCharacterPick(pattern.name, this.options.names)) return CHARACTER_WORDS.summaryPicked;
    if (pattern.kind === 'each') return this.options.locals?.[pattern.item];
    return undefined;
  }

  private join(items: Array<string | undefined>, last: string): string {
    const words = items.map(item => item ?? VALUE_WORDS.custom);
    if (!words.length) return VALUE_WORDS.none;
    return words.length === 1 ? words[0] : `${words.slice(0, -1).join(VALUE_WORDS.listJoin)}${last}${words[words.length - 1]}`;
  }
}

/** The descriptor of a (possibly dotted) field of a step, following shapes and sub-fields. */
function fieldOf(descriptor: StepDescriptor, path: string[]): FieldDescriptor | undefined {
  let current: FieldDescriptor | undefined = descriptor.fields[path[0]];
  for (const key of path.slice(1)) {
    const table: Readonly<Record<string, FieldDescriptor>> | undefined = current?.fields ?? (current?.shape ? SHAPES[current.shape].fields : undefined);
    current = table?.[key];
  }
  return current;
}

function lookup(step: Record<string, unknown>, path: string[]): unknown {
  let current: unknown = step;
  for (const key of path) current = isObject(current) ? current[key] : undefined;
  return current;
}

/** Fills a summary template (`StepDescriptor.summary`); undefined when a required placeholder outside `[ … ]` is not set. */
function render(template: string, resolve: (placeholder: string) => string | undefined): string | undefined {
  const placeholders = (part: string): string | undefined => {
    let missing = false;
    const text = part.replace(/\{([+-]?[\w.]+(?:\*\w+)?(?:\|\w+)?)\}/g, (_match, key: string) => {
      const words = resolve(key);
      if (words === undefined) missing = true;
      return words ?? '';
    });
    return missing ? undefined : text;
  };
  let out = '';
  let index = 0;
  for (const match of template.matchAll(/\[([^\]]*)\]/g)) {
    const before = placeholders(template.slice(index, match.index));
    if (before === undefined) return undefined;
    out += before + (placeholders(match[1]) ?? '');
    index = match.index! + match[0].length;
  }
  const rest = placeholders(template.slice(index));
  return rest === undefined ? undefined : out + rest;
}

/**
 * Whether a step field counts as set for a summary variant; a character field counts only when it names a character
 * in words ("that character"), not "you" or a custom formula.
 */
function isSet(step: Record<string, unknown>, descriptor: StepDescriptor, key: string, words: Words): boolean {
  const value = step[key];
  if (value === undefined || value === null || value === false) return false;
  const character = descriptor.fields[key]?.character;
  return !character || words.character(value, character) !== undefined;
}

function variantMatches(variant: SummaryVariant, step: Record<string, unknown>, descriptor: StepDescriptor, words: Words): boolean {
  const keys = typeof variant.when === 'string' ? [variant.when] : variant.when;
  if (!keys.every(key => isSet(step, descriptor, key, words))) return false;
  const value = step[keys[0]];
  if (variant.is && !variant.is.includes(value as string | number | boolean)) return false;
  if (variant.formula && !(isObject(value) && typeof value.expr === 'string')) return false;
  return !variant.negative || typeof value === 'number' && value < 0;
}

function stepSentence(step: Record<string, unknown>, descriptor: StepDescriptor, words: Words): string {
  const resolve = (placeholder: string): string | undefined => {
    const [key, phrase] = placeholder.split('|');
    if (key === 'settings') {
      const settings = Object.entries(SETTING_PHRASES[step.type as string] ?? {})
        .filter(([name]) => step[name] !== undefined && step[name] !== false)
        .map(([name, text]) => fillCount(text, { value: words.value(step[name], descriptor.fields[name]) ?? VALUE_WORDS.custom }));
      return settings.length ? settings.join(VALUE_WORDS.listJoin) : undefined;
    }
    // An amount with its noun, "{amount*resource}" (the step's resource field) or "{count*die}" (`NOUNS`).
    const counted = /^([\w.]+)\*(\w+)$/.exec(key);
    if (counted) {
      const [, field, nounKey] = counted;
      const noun = descriptor.fields[nounKey] ? words.resourceNoun(step[nounKey]) : NOUNS[nounKey];
      if (!noun) return undefined;
      if (field === 'pick') {
        const pick = resolve('pick');
        return pick === undefined ? undefined : amountWords(pick, noun);
      }
      return words.amount(lookup(step, field.split('.')), fieldOf(descriptor, field.split('.')), noun);
    }
    if (key === 'pick') {
      const min = words.number(step.min);
      const max = words.number(step.max);
      if (min === undefined || max === undefined) return undefined;
      return min === max ? min : fill(VALUE_WORDS.range, { min, max });
    }
    if (key.startsWith('+') || key.startsWith('-')) {
      const value = lookup(step, [key.slice(1)]);
      if (typeof value === 'number') return key.startsWith('-') ? String(Math.abs(value)) : value < 0 ? `−${-value}` : `+${value}`;
      return words.value(value, descriptor.fields[key.slice(1)]);
    }
    const path = key.split('.');
    const value = lookup(step, path);
    if (phrase !== undefined) {
      if (value === undefined) return undefined;
      const phrases = descriptor.phrases?.[`${key}|${phrase}`] ?? descriptor.phrases?.[key];
      if (phrases) return phrases[String(value)] ?? phrases['*'] ?? (key === 'operation' ? words.value(value, fieldOf(descriptor, path)) : '');
    }
    return words.value(value, fieldOf(descriptor, path));
  };
  // The first variant for the step's settings that can be filled, else the usual sentence.
  let text: string | undefined;
  for (const variant of descriptor.variants ?? []) {
    if (variantMatches(variant, step, descriptor, words)) text = render(variant.summary, resolve);
    if (text !== undefined) break;
  }
  text ??= render(descriptor.summary, resolve);
  let sentence = (text ?? `${descriptor.name}.`).replace(/\s+/g, ' ').replace(/\s+([.,:)])/g, '$1').trim();
  for (const [pattern, replacement] of SUMMARY_TIDY) sentence = sentence.replace(pattern, replacement);
  return capitalize(sentence);
}

/** The summary lines of a list of steps (a branch gives two: "If …" and "Otherwise"). */
export function summarizeSteps(steps: unknown, options: SummaryOptions = {}): SummaryLine[] {
  if (!Array.isArray(steps)) return [];
  const words = new Words(options);
  return steps.flatMap(step => stepLines(step, words, options));
}

function stepLines(step: unknown, words: Words, options: SummaryOptions): SummaryLine[] {
  if (!isObject(step) || typeof step.type !== 'string' || !Object.hasOwn(STEPS, step.type)) return [{ text: capitalize(VALUE_WORDS.custom) + '.' }];
  const descriptor = STEPS[step.type];
  let text: string;
  try {
    text = stepSentence(step, descriptor, words);
  } catch {
    text = `${descriptor.name}.`;
  }
  const line: SummaryLine = { text };
  const nested = (value: unknown) => summarizeSteps(value, options);
  switch (step.type) {
    case 'branch': {
      line.children = nested(step.then);
      if (Array.isArray(step.else) && step.else.length) return [line, { text: VALUE_WORDS.otherwise, children: nested(step.else) }];
      break;
    }
    case 'forEach': {
      // "For each picked character:", whose steps name the current one "that character".
      const pattern = step.type === 'forEach' ? parseCharacterList(step.collection).pattern : undefined;
      if (pattern?.kind === 'picked' && isCharacterPick(pattern.name, options.names) && typeof step.item === 'string') {
        line.text = CHARACTER_WORDS.forEachPicked;
        line.children = summarizeSteps(step.steps, { ...options, locals: { ...options.locals, [step.item]: CHARACTER_WORDS.summaryEach } });
      } else line.children = nested(step.steps);
      break;
    }
    case 'generatedWeapon': line.children = nested(step.steps); break;
    case 'table':
      if (Array.isArray(step.outcomes)) line.children = step.outcomes.map(outcome => {
        if (!isObject(outcome)) return { text: capitalize(VALUE_WORDS.custom) };
        const min = typeof outcome.min === 'number' ? outcome.min : undefined;
        const max = typeof outcome.max === 'number' ? outcome.max : min;
        const range = min === undefined ? VALUE_WORDS.custom : max === min ? String(min) : `${min}–${max}`;
        const text = typeof outcome.text === 'string' && outcome.text.trim() ? ` ${fill(VALUE_WORDS.rowText, { text: outcome.text })}` : '';
        return { text: fill(VALUE_WORDS.row, { range }) + text, children: nested(outcome.steps) };
      });
      break;
    case 'applyEffect': case 'setMode': {
      const rules = isObject(step.effect) && isObject(step.effect.automation) && Array.isArray(step.effect.automation.rules)
        ? step.effect.automation.rules : [];
      // The effect is a source of its own: its declarations name its steps, the outer ones stay known for shared pools.
      const inner = { ...options, names: mergeNames(options.names, summaryNames((step.effect as Record<string, unknown>).automation)) };
      if (rules.length) line.children = [{ text: VALUE_WORDS.effectWhile, children: rules.map(rule => ruleLine(rule, inner)) }];
      break;
    }
  }
  if (line.children && !line.children.length) delete line.children;
  return [line];
}

/** The roll a roll trigger reacts to, in words ("an attack roll", "the roll of “Dark Whispers”"). */
export function rollTarget(on: unknown): string {
  if (typeof on !== 'string') return VALUE_WORDS.custom;
  const option = ROLL_ON_OPTIONS.find(item => item.value === on);
  if (option) return option.label;
  if (on.startsWith('source:')) {
    const tag = on.slice('source:'.length);
    if (tag === 'experience') return VALUE_WORDS.experienceRoll;
    if (tag === 'companion') return VALUE_WORDS.companionRoll;
    const match = /^(featureAction:|option:)?(?:card|feat|weapon|armor|item):(.+)$/.exec(tag);
    // A feature action's or option's roll ends in the action's or option's id, which the GM never sees.
    const name = match ? match[1] ? match[2].replace(/:[^:]*$/, '') : match[2] : tag;
    return fill(WHEN_PHRASES.sourceRoll, { name });
  }
  return `“${on}”`;
}

/** The "When" part of a rule: "Before you make an attack roll, you may choose to". */
export function describeTrigger(trigger: unknown, options: SummaryOptions = {}): string {
  const [when, choice] = triggerParts(trigger, options);
  return when + choice;
}

/** The "When" part of a rule and the player's choice (", you may choose to"), kept apart so a condition can go between them. */
function triggerParts(trigger: unknown, options: SummaryOptions): [string, string] {
  const words = new Words(options);
  if (!isObject(trigger)) return [capitalize(VALUE_WORDS.custom), ''];
  switch (trigger.type) {
    case 'passive': return [WHEN_PHRASES.passive, ''];
    case 'action': {
      let text = WHEN_PHRASES.action[typeof trigger.timing === 'string' ? trigger.timing : 'action'] ?? WHEN_PHRASES.action.action;
      if (trigger.visibility === 'chat') text += WHEN_PHRASES.actionChat;
      if (trigger.visibility === 'both') text += WHEN_PHRASES.actionBoth;
      if (trigger.offer !== undefined) text += WHEN_PHRASES.allyDamage;
      return [text, ''];
    }
    case 'roll': {
      const subject = AUDIENCE_SUBJECT[typeof trigger.audience === 'string' ? trigger.audience : 'self'] ?? AUDIENCE_SUBJECT.self;
      const kinds = Array.isArray(trigger.weaponClassifiers) ? trigger.weaponClassifiers.filter(id => typeof id === 'string') : [];
      const scope = (typeof trigger.scope === 'string' ? WHEN_PHRASES.scope[trigger.scope] ?? '' : '')
        + (kinds.length ? WHEN_PHRASES.classifiers.replace('{classifiers}', kinds.join(' or ')) : '');
      const activation = typeof trigger.activation === 'string' ? WHEN_PHRASES.activation[trigger.activation] ?? '' : '';
      return [`${trigger.phase === 'after' ? WHEN_PHRASES.after : WHEN_PHRASES.before} ${subject} ${rollTarget(trigger.on)}${scope}`, activation];
    }
    case 'event': {
      const event = typeof trigger.event === 'string' && Object.hasOwn(EVENTS, trigger.event) ? EVENTS[trigger.event as keyof typeof EVENTS] : undefined;
      if (!event) return [capitalize(VALUE_WORDS.custom), ''];
      return [capitalize(event.when), trigger.activation === 'optional' ? WHEN_PHRASES.eventChoice : ''];
    }
    case 'watch': {
      const condition = words.expression(trigger.condition) ?? VALUE_WORDS.custom;
      const edge = trigger.edge === 'exit' ? 'exit' : 'enter';
      if (condition === VALUE_WORDS.always) return [WHEN_PHRASES.watchAlways[edge], ''];
      return [fill(WHEN_PHRASES.watch[edge], { condition }), ''];
    }
    case 'claim': return [WHEN_PHRASES.claim, ''];
    default: return [capitalize(VALUE_WORDS.custom), ''];
  }
}

/** A behaviour in plain words: when, only if, and its steps. Never throws. */
export function summarizeRule(rule: unknown, options: SummaryOptions = {}): RuleSummary {
  const value = isObject(rule) ? rule : {};
  const words = new Words(options);
  const [when, choice] = triggerParts(value.trigger, options);
  const summary: RuleSummary = { when, ...choice && { choice }, steps: summarizeSteps(value.steps, options) };
  if (value.condition !== undefined)
    summary.condition = fill(WHEN_PHRASES.onlyIf, { condition: words.value(value.condition, SHAPES.rule.fields.condition) ?? VALUE_WORDS.custom });
  const report = reportWords(value);
  if (report) summary.report = report;
  return summary;
}

/** The "Chat report: …" sentence of a behaviour (`RuleSummary.report`). */
function reportWords(rule: Record<string, unknown>): string | undefined {
  const mode = reportMode(rule);
  if (mode === 'none') return undefined;
  if (mode === 'off') return REPORT_PHRASES.off;
  const texts = isObject(rule.texts) ? rule.texts : {};
  const title = typeof texts.reportTitle === 'string' && texts.reportTitle.trim() ? texts.reportTitle.trim() : undefined;
  const lines = mode === 'explicit' ? REPORT_PHRASES.explicitLines : ownReportLines(rule).length ? REPORT_PHRASES.ownLines : REPORT_PHRASES.autoLines;
  const posts = fill(REPORT_PHRASES.posts, { title: title ?? '', lines }).replace('“”', REPORT_PHRASES.noTitle);
  if (mode === 'explicit') return posts;
  const dice = reportedDice(rule);
  return dice ? `${posts} ${REPORT_PHRASES[dice]}` : posts;
}

function heading(summary: RuleSummary): string {
  return `${summary.when}${summary.condition ? `, ${summary.condition}` : ''}${summary.choice ?? ''}:`;
}

function ruleLine(rule: unknown, options: SummaryOptions): SummaryLine {
  const summary = summarizeRule(rule, options);
  const children = summary.steps.length ? summary.steps : [{ text: WHEN_PHRASES.stepsNone }];
  return { text: heading(summary), children: summary.report ? [...children, { text: summary.report }] : children };
}

/**
 * A behaviour as text lines: the "When" heading, then its steps numbered, nested steps indented under them, and last whether
 * it posts a chat report: "When you use it:", "  1. Spend 1 Hope.", "  Chat report: posts “Used” to the chat, listing what it did.".
 */
export function summaryLines(rule: unknown, options: SummaryOptions = {}): string[] {
  const summary = summarizeRule(rule, options);
  const lines = [heading(summary)];
  const add = (items: SummaryLine[], depth: number) => items.forEach((item, i) => {
    lines.push(`${'  '.repeat(depth)}${depth === 1 ? `${i + 1}.` : '-'} ${item.text}`);
    if (item.children) add(item.children, depth + 1);
  });
  if (summary.steps.length) add(summary.steps, 1);
  else lines.push(`  ${WHEN_PHRASES.stepsNone}`);
  if (summary.report) lines.push(`  ${summary.report}`);
  return lines;
}

/** A behaviour as one sentence-like paragraph ("When …: Step. Step. Chat report: …"); nested steps are left out. */
export function ruleSentence(rule: unknown, options: SummaryOptions = {}): string {
  const summary = summarizeRule(rule, options);
  const steps = summary.steps.map(step => step.text).join(' ');
  return `${heading(summary)} ${steps || WHEN_PHRASES.stepsNone}${summary.report ? ` ${summary.report}` : ''}`;
}

const text = (value: unknown) => typeof value === 'string' && value.trim() ? value : undefined;

/** The declarations of an automation by id, for `SummaryOptions.names` (nested automations of effects are left to their own). */
export function summaryNames(automation: unknown): SummaryNames {
  const names: SummaryNames = { resources: {}, counters: {}, states: {}, rules: {}, effects: {}, results: {}, choices: {}, options: {}, menus: {} };
  if (!isObject(automation)) return names;
  const rules = Array.isArray(automation.rules) ? automation.rules : [];
  const visit = (steps: unknown): void => {
    if (!Array.isArray(steps)) return;
    for (const step of steps) {
      if (!isObject(step)) continue;
      const id = typeof step.id === 'string' ? step.id : undefined;
      if (id && (step.type === 'resource' || step.type === 'bindPool')) names.resources[id] = text(step.label);
      if (id && step.type === 'counter') names.counters[id] = { max: step.max, per: step.per };
      if (id && step.type === 'state' && !Object.hasOwn(names.states, id)) names.states[id] = undefined;
      if ((step.type === 'applyEffect' || step.type === 'setMode') && isObject(step.effect) && typeof step.effect.key === 'string'
          && typeof step.effect.name === 'string') names.effects[step.effect.key] = step.effect.name;
      const as = typeof step.as === 'string' ? step.as : undefined;
      if (as && typeof step.type === 'string' && Object.hasOwn(STEPS, step.type) && !Object.hasOwn(names.results, as))
        names.results[as] = STEPS[step.type].name;
      if (as && step.type === 'choose' && Array.isArray(step.options) && !Object.hasOwn(names.choices, as))
        names.choices[as] = Object.fromEntries(step.options.flatMap(option => isObject(option) && typeof option.id === 'string'
          && typeof option.label === 'string' && option.label.trim() ? [[option.id, option.label]] : []));
      for (const key of ['then', 'else', 'steps']) visit(step[key]);
      if (Array.isArray(step.outcomes)) step.outcomes.forEach(outcome => isObject(outcome) && visit(outcome.steps));
    }
  };
  for (const rule of rules) {
    if (!isObject(rule)) continue;
    if (typeof rule.id === 'string') names.rules[rule.id] = text(rule.label);
    const optionId = isObject(rule.presentation) && typeof rule.presentation.optionId === 'string' ? rule.presentation.optionId : undefined;
    const optionLabel = text(rule.label);
    if (optionId && optionLabel && !Object.hasOwn(names.options, optionId)) names.options[optionId] = optionLabel;
    visit(rule.steps);
  }
  const presentation = isObject(automation.presentation) ? automation.presentation : {};
  for (const field of Array.isArray(presentation.stateFields) ? presentation.stateFields : [])
    if (isObject(field) && typeof field.state === 'string') names.states[field.state] = text(field.label);
  for (const menu of Array.isArray(presentation.actionMenus) ? presentation.actionMenus : [])
    if (isObject(menu) && typeof menu.id === 'string') names.menus[menu.id] = text(menu.label);
  return names;
}

function mergeNames(outer: Partial<SummaryNames> | undefined, inner: SummaryNames): SummaryNames {
  return {
    resources: { ...outer?.resources, ...inner.resources }, counters: { ...outer?.counters, ...inner.counters },
    states: { ...outer?.states, ...inner.states }, rules: inner.rules, effects: { ...outer?.effects, ...inner.effects },
    results: inner.results, choices: inner.choices, options: { ...outer?.options, ...inner.options }, menus: inner.menus,
  };
}
