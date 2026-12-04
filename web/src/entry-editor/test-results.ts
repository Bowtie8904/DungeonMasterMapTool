// What the "Test it" sandbox shows (docs/CATALOG_EDITOR.md, "Test it"): the trace of a run in plain words (TEST_WORDS: the
// condition, the questions asked and answered, the dice, each change with before and after numbers, and why a run stopped), the
// player view of the entry, and why each after-roll behaviour is or is not offered on a roll in chat. Ids and JSON appear only in each
// trace line's `technical` part (expert view).

import { derivedStats, traitTotal } from '../daggerheart/engine';
import { trackNoun } from '../automation/text-source';
import { TRAIT_ORDER, type CharacterSheet } from '../daggerheart/data';
import { sourceLabels } from '../daggerheart/sheet/automation-context';
import { type PostedRoll } from '../daggerheart/sheet/posted-roll';
import { isObject } from '../core/util/json';
import type { JsonValue } from '../automation/evaluate';
import {
  counterUses, poolDefinitionByKey, rollMatches, ruleCondition, sourcePoolLabel, type Operation, type RuntimeContext,
  type RuntimeDiagnostic,
} from '../automation/runtime';
import {
  declarations, rollTriggerViews, sourceView, stepAt, type RollRuleView, type SourceView,
} from '../daggerheart/automation/surfaces';
import { ruleText } from '../automation/required-texts';
import { signed } from '../core/util/format';
import type { Rule } from '../automation/schema';
import { isRollRewardRule } from '../automation/validate';
import { buildCondition, parseCondition } from './expressions';
import type { LogEntry } from '../chat';
import type { RollMessage } from '../protocol';
import { describeTrigger, summarizeRule, summarizeSteps, summaryNames } from './summary';
import { STEPS } from './descriptors';
import { TEST_WORDS, words } from './editor-words';
import { SAMPLE_IDS } from './test-samples';
import { labelsOf, sandboxContext, type OwnSource, type Sandbox, type TestDice } from './test-sandbox';

// ------------------------------------------------------------------------------------------------------------ trace

/** One line of the step-by-step list. `technical` (ids, JSON, the runtime's own message) shows only in expert view. */
export interface TraceEntry {
  text: string;
  tone: 'ok' | 'stop' | 'info' | 'ask';
  technical?: string;
  /** The step (or behaviour) the line is about, to open it in the Automation tab: pointers inside the entry. */
  place?: { source: string; rule?: string; step?: string };
}

export interface RunResult {
  status: 'completed' | 'skipped' | 'cancelled' | 'failed' | 'blocked';
  trace: TraceEntry[];
  chat: LogEntry[];
  /** The roll this run posted, whose after-roll behaviours can be tried next. */
  posted?: PostedRoll;
  /**
   * The roll in chat as an after-roll run changed it (its new Hope or Fear, which the host sets in play): the chat preview shows
   * this card in place of the one with the same id, and `posted` is the changed roll.
   */
  rollUpdate?: RollMessage;
}

/** How a resource of a change or spend is called in words; never an id (an unnamed one is "a resource of this entry"). */
function resourceWords(ctx: RuntimeContext, json: JsonValue | undefined, amount: number): string {
  const target = isObject(json) && isObject(json.resource) ? json.resource as Record<string, unknown> : undefined;
  if (!target) return TEST_WORDS.someResource;
  if (typeof target.track === 'string') return trackNoun(target.track, amount);
  const sources = Object.values(ctx.sources ?? {});
  if (typeof target.pool === 'string') {
    const definition = poolDefinitionByKey(sources, target.pool);
    const label = definition ? declarations(definition.source.automation).resources.find(item => item.id === definition.resource)?.label
      : target.pool.startsWith('source:') ? sourcePoolLabel(sources, target.pool) : undefined;
    return label && label !== target.pool ? label : TEST_WORDS.sharedPool;
  }
  const owner = typeof target.source === 'string' ? ctx.sources?.[target.source] : undefined;
  return owner && declarations(owner.automation).resources.find(item => item.id === target.resource)?.label || TEST_WORDS.someResource;
}

const num = (value: JsonValue | undefined): number | undefined => typeof value === 'number' && Number.isFinite(value) ? value : undefined;

function diceWords(value: JsonValue | undefined): string {
  if (!isObject(value)) return '';
  const count = num(value.count as JsonValue), sides = num(value.sides as JsonValue), bonus = num(value.bonus as JsonValue);
  if (count === undefined || sides === undefined) return '';
  return `${value.subtract === true ? '-' : '+'}${count}d${sides}${bonus ? signed(bonus) : ''}`;
}

function rollTotal(value: JsonValue | undefined): number | undefined {
  if (!isObject(value)) return undefined;
  const inner = isObject(value.roll) ? value.roll : value;
  return num(inner.total as JsonValue);
}

/** One runtime operation in plain words. */
export function operationWords(ctx: RuntimeContext, op: Operation): string {
  const amount = num(op.amount) ?? 0;
  const between = (before: JsonValue | undefined, after: JsonValue | undefined) =>
    num(before) !== undefined && num(after) !== undefined ? words(TEST_WORDS.op.between, { before: num(before)!, after: num(after)! }) : '';
  switch (op.type) {
    case 'spend': return words(TEST_WORDS.op.spend, { amount, resource: resourceWords(ctx, op.resource, amount), between: between(op.before, op.after) });
    case 'change': {
      const resource = resourceWords(ctx, op.resource, amount);
      const key = op.operation === 'set' ? 'set' : op.operation === 'gain' ? 'gain' : op.operation === 'mark' ? 'mark' : 'clear';
      return words(TEST_WORDS.op[key], { amount: op.operation === 'set' ? num(op.after) ?? 0 : amount, resource, between: between(op.before, op.after) });
    }
    case 'changeFear': return words(TEST_WORDS.op.fear, { between: between(op.before, op.after) });
    case 'use': return words(TEST_WORDS.op.use, { used: num(op.used) ?? 0, max: num(op.max) ?? 0 });
    case 'consumeItem': return words(TEST_WORDS.op.consume, { amount, between: between(op.before, op.after) });
    case 'applyEffect': {
      const effect = isObject(op.effect) ? op.effect : {};
      return words(TEST_WORDS.op.applyEffect, { effect: typeof effect.name === 'string' ? effect.name : TEST_WORDS.anEffect });
    }
    case 'removeEffect': return TEST_WORDS.op.removeEffect;
    case 'setState': return op.clear === true ? TEST_WORDS.op.clearState : TEST_WORDS.op.setState;
    case 'rollModifier': {
      const value = num(op.value);
      const text = `${value ? signed(value) : ''}${diceWords(op.dice as JsonValue)}`;
      return text ? words(TEST_WORDS.op.rollModifier, { amount: text }) : TEST_WORDS.op.rollModifierNone;
    }
    case 'rollDifficulty': return words(TEST_WORDS.op.difficulty, { value: num(op.value) ?? 0 });
    case 'rollTrait': return words(TEST_WORDS.op.trait, { trait: String(op.trait) });
    case 'rollOutcome': return op.outcome === 'fear' ? TEST_WORDS.op.withFear : TEST_WORDS.op.withHope;
    case 'report': return typeof op.text === 'string' ? words(TEST_WORDS.op.report, { text: op.text }) : TEST_WORDS.op.reportEmpty;
    case 'roll': case 'chatRoll': case 'damageRoll': case 'table': case 'editDice':
      return words(TEST_WORDS.op.rolled, { total: rollTotal(op.roll) ?? 0 });
    case 'requestRoll': return TEST_WORDS.op.requestRoll;
    case 'requestChatRoll': case 'hostRoll': return TEST_WORDS.op.chatRoll;
    case 'requestDamage': return TEST_WORDS.op.damage;
    case 'modify': return words(TEST_WORDS.op.modify, { amount: signed(num(op.value) ?? 0) });
    default: {
      const name = Object.hasOwn(STEPS, op.type) ? STEPS[op.type].name : TEST_WORDS.op.other;
      return words(TEST_WORDS.op.generic, { name });
    }
  }
}

/** The plain-words reason of a failed run, and the step it stopped at. */
export function failure(own: OwnSource, rule: Rule, diagnostic: RuntimeDiagnostic | undefined): TraceEntry {
  const path = diagnostic?.path ?? '';
  const step = stepAt(own.source.automation, path);
  const ruleIndex = own.source.automation.rules.indexOf(rule);
  const top = /^\/rules\/\d+\/steps\/(\d+)/.exec(path);
  const summary = step ? summarizeSteps([step], { names: summaryNames(own.source.automation) })[0]?.text.replace(/.$/, '') : undefined;
  const code = diagnostic?.code ?? '';
  const reason = code === 'unavailable' || code === 'inventory' ? diagnostic!.message
    : Object.hasOwn(TEST_WORDS.fail, code) ? TEST_WORDS.fail[code as keyof typeof TEST_WORDS.fail] : TEST_WORDS.fail.other;
  const text = step && top ? words(TEST_WORDS.stoppedAtStep, { n: Number(top[1]) + 1, step: summary ?? '', reason })
    : words(TEST_WORDS.stopped, { reason });
  const rulePointer = ruleIndex >= 0 ? `${own.pointer}/rules/${ruleIndex}` : undefined;
  return { text, tone: 'stop', ...diagnostic && { technical: `${diagnostic.code} at ${path || '/'}: ${diagnostic.message}` },
    ...rulePointer && { place: { source: own.pointer, rule: rulePointer, ...top && { step: `${own.pointer}${top[0]}` } } } };
}

export function operationTrace(ctx: RuntimeContext, operations: readonly Operation[], trace: TraceEntry[]): void {
  for (const op of operations) trace.push({ text: operationWords(ctx, op), tone: 'ok', technical: JSON.stringify(op) });
}

export function diceTrace(dice: TestDice, from: number, trace: TraceEntry[]): void {
  for (const die of dice.rolled.slice(from))
    trace.push({ text: words(die.fixed ? TEST_WORDS.dieFixed : TEST_WORDS.dieRandom, { sides: die.sides, face: die.face }), tone: 'info' });
}

// ------------------------------------------------------------------------------------------------------------ player view

export interface PassiveChange { label: string; before: number; after: number }
export interface BehaviourNote { text: string; place: { source: string; rule: string } }

export interface PlayerView {
  rows: Array<{ own: OwnSource; label: string; view?: SourceView; problem?: { text: string; technical: string } }>;
  /** Sheet numbers the entry's passive behaviours change (only the changed ones). */
  passive: PassiveChange[];
  /** Behaviours the sheet does not show as a button or roll option, said in words (when they run, and that the host does it). */
  notes: BehaviourNote[];
}

function sheetNumbers(c: CharacterSheet): Array<[string, number]> {
  const stats = derivedStats(c);
  return [
    [TEST_WORDS.stats.evasion, stats.evasion], [TEST_WORDS.stats.armorSlots, stats.armorSlots], [TEST_WORDS.stats.major, stats.major],
    [TEST_WORDS.stats.severe, stats.severe], [TEST_WORDS.stats.proficiency, stats.proficiency], [TEST_WORDS.stats.loadoutMax, stats.loadoutMax],
    [TEST_WORDS.stats.hp, c.hp.slots], [TEST_WORDS.stats.stress, c.stress.slots], [TEST_WORDS.stats.hope, c.hope.slots],
    ...TRAIT_ORDER.map(trait => [trait as string, traitTotal(c, trait)] as [string, number]),
  ];
}

/** Why a behaviour of the entry is not a button or option here, or undefined when it is one. */
function noteFor(rule: Rule): keyof typeof TEST_WORDS.notes | undefined {
  const trigger = rule.trigger;
  switch (trigger.type) {
    case 'action':
      if (trigger.visibility === 'chat') return 'chatAction';
      if ((trigger.timing ?? 'action') !== 'action') return 'restAction';
      return rule.presentation?.hidden ? 'hiddenAction' : undefined;
    case 'passive': return undefined;
    // A roll dialog lists only the roller's own sheet: an option for another character's roll is never offered.
    case 'roll': return trigger.phase === 'before' && (trigger.audience === 'ally' || trigger.audience === 'otherPlayer') ? 'beforeOthers' : undefined;
    case 'event': return 'event';
    case 'watch': return 'watch';
    case 'claim': return 'claim';
    default: return 'other';
  }
}

/** What the sheet shows for the entry: its rows (buttons, resources, uses), the numbers it changes, and notes. */
export async function playerView(box: Sandbox): Promise<PlayerView> {
  const ctx = sandboxContext(box);
  const rows: PlayerView['rows'] = [];
  for (const own of box.own) {
    const label = own.source.label ?? own.source.name;
    try {
      rows.push({ own, label, view: await sourceView(ctx, own.source, sourceLabels(box.character, own.source)) });
    } catch (error) {
      rows.push({ own, label, problem: { text: words(TEST_WORDS.viewProblem, { name: own.name }), technical: (error as Error).message } });
    }
  }
  const before = new Map(sheetNumbers(box.without));
  const passive = sheetNumbers(box.character).filter(([label, after]) => before.get(label) !== after)
    .map(([label, after]) => ({ label, before: before.get(label) ?? 0, after }));
  const notes: BehaviourNote[] = [];
  for (const own of box.own) own.source.automation.rules.forEach((rule, i) => {
    const kind = noteFor(rule);
    if (!kind) return;
    const when = describeTrigger(rule.trigger, { names: summaryNames(own.source.automation) });
    notes.push({ text: words(TEST_WORDS.notes[kind], { name: ruleText(rule, 'label'), when }),
      place: { source: own.pointer, rule: `${own.pointer}/rules/${i}` } });
  });
  return { rows, passive, notes };
}

// ------------------------------------------------------------------------------------------------------------ conditions

/** The condition line of a run's trace: offered because…, or not offered. Undefined for a rule without a condition. */
export function conditionTrace(ctx: RuntimeContext, own: OwnSource, rule: Rule, event?: Record<string, unknown>): TraceEntry | undefined {
  if (rule.condition === undefined) return undefined;
  const summary = summarizeRuleCondition(own, rule);
  const result = ruleCondition(ctx, own.source, rule, event);
  if (!result.ok) return { text: words(TEST_WORDS.conditionError, { condition: summary }), tone: 'stop', technical: result.diagnostic.message };
  return { text: words(result.value ? TEST_WORDS.conditionMet : TEST_WORDS.conditionNotMet, { condition: summary }), tone: result.value ? 'ok' : 'stop' };
}

function summarizeRuleCondition(own: OwnSource, rule: Rule): string {
  return summarizeRule(rule, { names: summaryNames(own.source.automation) }).condition ?? TEST_WORDS.someCondition;
}

/** The entry's after-roll behaviours for a roll in chat, as its chat card offers them (automatic ones run by themselves). */
export async function afterRollViews(box: Sandbox, posted: PostedRoll): Promise<RollRuleView[]> {
  return rollTriggerViews(sandboxContext(box), box.own.map(item => item.source), posted.roll, posted.meta, labelsOf(box));
}

/** Whether a roll in chat was made by the ally (not the sample holding the entry). */
export const allyRolled = (posted: PostedRoll): boolean => posted.message.actorId === SAMPLE_IDS.ally;

/**
 * Why each optional after-roll behaviour of the entry is, or is not, a button on the roll in chat, in plain words: offered (on an
 * ally's roll: and where it shows in play), shown but blocked, or not offered because of the kind of roll, who made it, which part
 * of its condition does not hold, or its uses. The chat card itself only shows the buttons, as in play.
 */
export async function afterRollReasons(box: Sandbox, posted: PostedRoll): Promise<TraceEntry[]> {
  const ctx = sandboxContext(box);
  const views = await afterRollViews(box, posted);
  const out: TraceEntry[] = [];
  const holder = box.character.name;
  const allyRoll = allyRolled(posted);
  const roller = allyRoll ? box.ally.name : holder;
  for (const own of box.own) own.source.automation.rules.forEach((rule, i) => {
    const trigger = rule.trigger;
    if (trigger.type !== 'roll' || trigger.phase !== 'after' || trigger.activation === 'automatic' || isRollRewardRule(rule)) return;
    if (rule.presentation?.hidden) return;
    const name = ruleText(rule, 'label');
    const place = { source: own.pointer, rule: `${own.pointer}/rules/${i}` };
    const view = views.find(item => item.source.key === own.source.key && item.rule.id === rule.id);
    if (view) {
      out.push(view.blocker ? { text: words(TEST_WORDS.afterBlocked, { name, reason: view.blocker }), tone: 'stop', place }
        : { text: allyRoll ? words(TEST_WORDS.afterOfferedAlly, { name, holder, ally: box.ally.name }) : words(TEST_WORDS.afterOffered, { name }),
          tone: 'ok', place });
      return;
    }
    const when = summarizeRule(rule, { names: summaryNames(own.source.automation) }).when;
    const audience = trigger.audience ?? 'self';
    if (!rollMatches({ ...trigger, audience: 'any', scope: 'any' }, posted.roll, posted.meta, ctx.actor, own.source.key)
      || !rollMatches({ ...trigger, audience: 'any' }, posted.roll, posted.meta, ctx.actor, own.source.key)) {
      out.push({ text: words(TEST_WORDS.notOfferedKind, { name, when }), tone: 'info', place });
      return;
    }
    if (!rollMatches(trigger, posted.roll, posted.meta, ctx.actor, own.source.key)) {
      // With both kinds of behaviours, "Who rolls" picks the other roller.
      const hint = !(box.audiences.others && box.audiences.own) ? ''
        : audience === 'self' ? words(TEST_WORDS.notOfferedPickSelf, { name: words(TEST_WORDS.rollerSelf, { name: holder }) })
        : words(TEST_WORDS.notOfferedPickAlly, { ally: words(TEST_WORDS.rollerAlly, { name: box.ally.name }) });
      out.push({ text: words(TEST_WORDS.notOfferedRoller, { name, when, roller }) + hint, tone: 'stop', place });
      return;
    }
    const failed = conditionParts(ctx, own, rule, { roll: posted.roll });
    if (failed.length) {
      out.push(...failed.map((part): TraceEntry => ({ text: words(part.error ? TEST_WORDS.notOfferedConditionError : TEST_WORDS.notOfferedCondition,
        { name, condition: part.text }), tone: 'stop', place, ...part.technical && { technical: part.technical } })));
      return;
    }
    const use = rule.steps.find(step => step.type === 'use') as { counter?: string } | undefined;
    const uses = use?.counter ? counterUses(ctx, own.source, use.counter) : undefined;
    out.push({ text: words(uses?.ok && uses.used >= uses.max ? TEST_WORDS.notOfferedUsedUp : TEST_WORDS.notOfferedNothing, { name }),
      tone: 'stop', place });
  });
  return out;
}

/**
 * The parts of a rule's condition that do not hold, in plain words: each part of an "all of" condition on its own, else the
 * whole condition. A part the game cannot evaluate is listed with `error`.
 */
function conditionParts(ctx: RuntimeContext, own: OwnSource, rule: Rule, event: Record<string, unknown>):
  Array<{ text: string; error?: true; technical?: string }> {
  if (rule.condition === undefined) return [];
  const whole = ruleCondition(ctx, own.source, rule, event);
  if (whole.ok && whole.value) return [];
  const formula = parseCondition(rule.condition);
  const parts = formula.pattern.kind === 'all' && !formula.pattern.wrap
    ? formula.pattern.items.map(item => buildCondition({ pattern: item, form: formula.form === 'plain' ? 'expr' : formula.form }))
    : [rule.condition];
  const failed: Array<{ text: string; error?: true; technical?: string }> = [];
  for (const condition of parts) {
    const part = { ...rule, condition } as Rule;
    const result = ruleCondition(ctx, own.source, part, event);
    if (result.ok && result.value) continue;
    const text = summarizeRuleCondition(own, part);
    failed.push(result.ok ? { text } : { text, error: true, technical: result.diagnostic.message });
  }
  if (failed.length) return failed;
  // The parts hold one by one but not together (should not happen): the whole condition.
  return [{ text: summarizeRuleCondition(own, rule),
    ...!whole.ok && { error: true as const, technical: whole.diagnostic.message } }];
}
