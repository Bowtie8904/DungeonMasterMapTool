// Task CE1: the "In plain words" summary of a behaviour (docs/CATALOG_EDITOR.md): its trigger, condition and steps as sentences a
// GM without technical background can read, generated from the descriptors. It reads any JSON (an entry being edited may be
// incomplete or carry fields the editor does not know) and never throws, never prints JSON, `undefined` or `[object Object]`:
// what it cannot put in words is "a custom value". Formulas are quoted as they are until task CE2 maps them to menus; pass
// `describeExpression` to word them.

import { isObject } from '../automation-v2/diagnostics';
import { AUDIENCE_SUBJECT, EVENTS, ROLL_ON_OPTIONS, SETTING_PHRASES, SHAPES, STEPS, TRACK_OPTIONS, VALUE_WORDS, WHEN_PHRASES }
  from './descriptors';
import type { FieldDescriptor, StepDescriptor } from './types';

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
}

export interface SummaryOptions {
  /** Words for a formula (task CE2); default: the formula quoted. */
  describeExpression?: (expr: string) => string;
  /** The names of the entry's own resources by internal name (`{resource: id}`), from its "Resource" steps. */
  resources?: Readonly<Record<string, string>>;
}

const fill = (template: string, values: Record<string, string>) => template.replace(/\{(\w+)\}/g, (match, key: string) => values[key] ?? match);
const capitalize = (text: string) => text.charAt(0).toUpperCase() + text.slice(1);
const isScalar = (value: unknown): value is string | number | boolean =>
  typeof value === 'string' || typeof value === 'number' && Number.isFinite(value) || typeof value === 'boolean';

/** Longer formulas are not quoted in the summary (task CE2 words the common ones). */
const MAX_FORMULA = 60;

/** The default words for a formula: a few common shapes by name, anything else quoted. */
export function describeExpressionDefault(expr: string): string {
  const text = expr.trim();
  if (/^-?\d+(\.\d+)?$/.test(text)) return text;
  if (text === 'true') return VALUE_WORDS.always;
  if (text === 'false') return VALUE_WORDS.never;
  const path = /^(results|locals|params|resources|state)\.([A-Za-z_][A-Za-z0-9_]*)$/.exec(text);
  if (path) {
    const name = path[2];
    switch (path[1]) {
      case 'results': return fill(VALUE_WORDS.result, { name });
      case 'locals': return fill(VALUE_WORDS.local, { name });
      case 'params': return fill(VALUE_WORDS.param, { name });
      case 'resources': return fill(VALUE_WORDS.resource, { name });
      default: return fill(VALUE_WORDS.state, { name });
    }
  }
  return text.length > MAX_FORMULA ? VALUE_WORDS.longFormula : fill(VALUE_WORDS.formula, { expr: text });
}

class Words {
  constructor(private readonly options: SummaryOptions) {}

  expression(value: unknown): string | undefined {
    if (!isObject(value) || typeof value.expr !== 'string') return undefined;
    return (this.options.describeExpression ?? describeExpressionDefault)(value.expr);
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

  resource(value: unknown): string | undefined {
    if (!isObject(value)) return undefined;
    if (typeof value.track === 'string') return TRACK_OPTIONS.find(option => option.value === value.track)?.label ?? `“${value.track}”`;
    if (typeof value.resource === 'string') return this.options.resources?.[value.resource] ?? `“${value.resource}”`;
    return this.expression(value);
  }

  /** A value in words by its field descriptor; undefined when it is not set. */
  value(value: unknown, descriptor: FieldDescriptor | undefined): string | undefined {
    if (value === undefined || value === null) return undefined;
    const expression = this.expression(value);
    if (expression !== undefined) return expression;
    const label = (item: unknown) => descriptor?.options?.find(option => option.value === item)?.label;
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
        if (descriptor.options) return this.join(value.map(item => label(item) ?? (isScalar(item) ? String(item) : undefined)), VALUE_WORDS.andJoin);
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
    const text = part.replace(/\{(\+?[\w.]+(?:\|\w+)?)\}/g, (_match, key: string) => {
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

function stepSentence(step: Record<string, unknown>, descriptor: StepDescriptor, words: Words): string {
  const resolve = (placeholder: string): string | undefined => {
    const [key, phrase] = placeholder.split('|');
    if (key === 'settings') {
      const settings = Object.entries(SETTING_PHRASES[step.type as string] ?? {})
        .filter(([name]) => step[name] !== undefined && step[name] !== false)
        .map(([name, text]) => fill(text, { value: words.value(step[name], descriptor.fields[name]) ?? VALUE_WORDS.custom }));
      return settings.length ? settings.join(VALUE_WORDS.listJoin) : undefined;
    }
    if (key === 'pick') {
      const min = words.number(step.min);
      const max = words.number(step.max);
      if (min === undefined || max === undefined) return undefined;
      return min === max ? min : fill(VALUE_WORDS.range, { min, max });
    }
    if (key.startsWith('+')) {
      const value = lookup(step, [key.slice(1)]);
      if (typeof value === 'number') return value < 0 ? `−${-value}` : `+${value}`;
      return words.value(value, descriptor.fields[key.slice(1)]);
    }
    const path = key.split('.');
    const value = lookup(step, path);
    if (phrase !== undefined) {
      if (value === undefined) return undefined;
      const phrases = descriptor.phrases?.[key];
      if (phrases) return phrases[String(value)] ?? phrases['*'] ?? (key === 'operation' ? words.value(value, fieldOf(descriptor, path)) : '');
    }
    return words.value(value, fieldOf(descriptor, path));
  };
  const text = render(descriptor.summary, resolve);
  return capitalize((text ?? `${descriptor.name}.`).replace(/\s+/g, ' ').replace(/\s+([.,:)])/g, '$1').trim());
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
    case 'forEach': case 'generatedWeapon': line.children = nested(step.steps); break;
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
      if (rules.length) line.children = [{ text: VALUE_WORDS.effectWhile, children: rules.map(rule => ruleLine(rule, options)) }];
      break;
    }
  }
  if (line.children && !line.children.length) delete line.children;
  return [line];
}

function rollTarget(on: unknown): string {
  if (typeof on !== 'string') return VALUE_WORDS.custom;
  const option = ROLL_ON_OPTIONS.find(item => item.value === on);
  if (option) return option.label;
  if (on.startsWith('source:')) {
    const name = on.slice('source:'.length).replace(/^(featureAction:|option:)?(card|feat|weapon|armor|item):/, '');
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
      const scope = typeof trigger.scope === 'string' ? WHEN_PHRASES.scope[trigger.scope] ?? '' : '';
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
      return [fill(WHEN_PHRASES.watch[trigger.edge === 'exit' ? 'exit' : 'enter'], { condition }), ''];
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
  return summary;
}

function heading(summary: RuleSummary): string {
  return `${summary.when}${summary.condition ? `, ${summary.condition}` : ''}${summary.choice ?? ''}:`;
}

function ruleLine(rule: unknown, options: SummaryOptions): SummaryLine {
  const summary = summarizeRule(rule, options);
  return { text: heading(summary), children: summary.steps.length ? summary.steps : [{ text: WHEN_PHRASES.stepsNone }] };
}

/**
 * A behaviour as text lines: the "When" heading, then its steps numbered, nested steps indented under them:
 * "Before you make an attack roll, you may choose to:", "  1. Spend 1 Hope.", "  2. Add 1d6 to the roll.".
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
  return lines;
}

/** A behaviour as one sentence-like paragraph ("When …: Step. Step."); nested steps are left out. */
export function ruleSentence(rule: unknown, options: SummaryOptions = {}): string {
  const summary = summarizeRule(rule, options);
  const steps = summary.steps.map(step => step.text).join(' ');
  return `${heading(summary)} ${steps || WHEN_PHRASES.stepsNone}`;
}

/** The names of an automation's resources by internal name, for `SummaryOptions.resources`. */
export function resourceNames(automation: unknown): Record<string, string> {
  const names: Record<string, string> = {};
  const rules = isObject(automation) && Array.isArray(automation.rules) ? automation.rules : [];
  for (const rule of rules) for (const step of isObject(rule) && Array.isArray(rule.steps) ? rule.steps : [])
    if (isObject(step) && (step.type === 'resource' || step.type === 'bindPool') && typeof step.id === 'string' && typeof step.label === 'string')
      names[step.id] = step.label;
  return names;
}
