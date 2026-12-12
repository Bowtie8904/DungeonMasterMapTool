// Automation sheet surfaces. Read models of a source's rules for the generic widgets:
// sheet actions with costs, limits and blockers, declared resources and counters, roll options and triggers,
// and action reports. Everything is derived from rule and step data through the runtime, never from feature
// names or IDs. Runs stage their result and hand it to an injected commit callback; nothing here applies state.
// Contract: docs/AUTOMATION_V2_SCHEMA.md, "Sheet UI surfaces".

import { formatText, type TextVars } from '../../core/util/text-template';
import { signed } from '../../core/util/format';
import { TRAIT_ORDER, type AdvantageDie } from '../data';
import { noUsesLeftText, signedDice, type ExtraDamagePool } from '../engine';
import { applyReportLines, notEnoughTrackText, periodText, trackCountText } from '../texts';
import { sharedJoin, sharedPlural, sharedText } from '../text-catalog';
import type { RollSource, UsedRollOption } from '../../protocol';
import type { JsonValue, RollContextData, RollData } from '../../automation/evaluate';
import { CANCELLED, collectPassive, counterOverride, dieByDie, evaluateExpression, isPassiveRollModifier, isSourcePoolKey, poolDeclarations, poolDefinitionByKey, resourceCapacity, ruleCondition, rollMatches, runRule, sourcePoolLabel,
  summonUnavailable, type Interactions, type Operation, type RollMeta,
  type RuntimeContext, type RuntimeEvent, type RuntimeResult, type RuntimeSource, type WorkflowState } from '../../automation/runtime';
import { type ActionMenu, type Automation, type ChatButtonStyle, type Reset, type ResourceRef, type Rule, type Step, type Track, type Trigger, type Value } from '../../automation/schema';
import { walkSteps } from '../../automation/step-tree';
import { isRollRewardRule, requiredRuleTexts } from '../../automation/validate';
import { fillRuleTexts, ruleText, sourceActionLabel, stepText } from '../../automation/required-texts';
import { pluralName, trackNoun } from '../../automation/text-source';

type ResourceStep = Extract<Step, { type: 'resource' }>;
type CounterStep = Extract<Step, { type: 'counter' }>;
type StateStep = Extract<Step, { type: 'state' }>;
export type Completed = Extract<RuntimeResult, { status: 'completed' }>;

/** Display context of a source: the acting character's name and, for features, the class or heritage origin. */
export interface SurfaceLabels { actor: string; origin?: string }

/** A pool a spend or change addresses: a core track or a source-local resource. */
/** A core track, a source-local resource, or a shared pool by its pool key. */
export type PoolId = { actor: string; track: Track } | { actor: string; source: string; resource: string } | { actor: string; pool: string };

export interface CostPart { pool: PoolId; label: string; amount: number }
export interface ResourceView {
  id: string;
  label: string;
  value: number;
  /** The number to show instead of `value` (the step's `display`): read-only; `value` stays the raw one costs and rules read. */
  shown?: number;
  max?: number;
  /** Highest value it may hold now: its maximum minus what the rest of its group holds, when it declares a groupMax. */
  room?: number;
  /** Shared header group of grouped resources: they render as the circular slot widget (`resourceGroupField`). */
  group?: string;
  /** The group's total limit (`groupMax`), for the widget's "group: total / limit" tooltip. */
  groupMax?: number;
  /** Shown only on its own row or card, never in the sheet header (`cardOnly` step or `presentation.cardOnly` rule). */
  cardOnly?: boolean;
}
export interface CounterView { id: string; max: number; used: number; left: number; per: Reset; text: string }

export interface ActionView {
  rule: Rule;
  /** Button text: `texts.button` or the rule label, followed by the automatic cost. */
  text: string;
  cost: CostPart[];
  /** Why the action cannot run now; the button is disabled. */
  blocker?: string;
  /** Tooltip shown on a blocked button (`texts.blocked` prefix and the blocker). */
  title?: string;
  /** Counters the rule uses, in step order. */
  counters: string[];
}

/**
 * A sheet button menu (`presentation.actionMenus`) with two or more shown actions: one button, `text` (its formatted label),
 * that opens a menu of `actions`. It is blocked only when every action is blocked for the same reason.
 */
export interface ActionMenuView {
  menu: ActionMenu;
  text: string;
  actions: ActionView[];
  blocker?: string;
  title?: string;
}

/** One control of a source's action row: an action button or a button menu. */
export type ActionItem = ActionView | ActionMenuView;

/** Whether a row control is a button menu. */
export const isActionMenu = (item: ActionItem): item is ActionMenuView => 'menu' in item;

/** The rules behind a row control. */
const itemRules = (item: ActionItem): Rule[] => isActionMenu(item) ? item.actions.map(action => action.rule) : [item.rule];

/** A read-only display of an active effect's counter ("3 / d6", or "Inactive"). */
export interface EffectCounterView { label: string; text: string; cardOnly?: boolean }

/** The active mode of one of a source's mode groups: the group and the name of the mode's effect. */
export interface ModeView { group: string; mode: string; label: string }

/** One entity a source holds (`createEntity`): its name and its stats, as saved. */
export interface EntityView { id: string; kind: string; name: string; stats: Record<string, number> }

export interface SourceView {
  source: RuntimeSource;
  resources: ResourceView[];
  /** Active modes of the source's `setMode` groups, in group order; a group without an active mode is omitted. */
  modes: ModeView[];
  /** The entities the source holds, in the order they were created. */
  entities: EntityView[];
  effectCounters: EffectCounterView[];
  /** Editable number fields of the source's `presentation.stateFields`. */
  stateFields: StateFieldView[];
  /** `card`: resources show in the header and on the compact card, not in the action row. */
  resourceLayout?: 'card';
  counters: CounterView[];
  actions: ActionView[];
  /**
   * Row layout: free actions, then counter groups, then counters shown at the row end. The actions of a button menu are one
   * control, placed where its first action is; a counter any of them uses groups the whole menu.
   */
  layout: { loose: ActionItem[]; groups: { counter: CounterView; actions: ActionItem[] }[]; trailing: CounterView[] };
}

export interface RollRuleView {
  source: RuntimeSource;
  rule: Rule;
  activation: 'automatic' | 'optional' | 'required';
  /** Bold source name and the short text after it. */
  name: string;
  text: string;
  value?: number;
  preview?: { value: number; dice: string[] };
  dice: string[];
  cost: CostPart[];
  costText: string;
  counter?: CounterView;
  /** Description, note and remaining uses. */
  detail: string;
  blocker?: string;
  /** Initial selection: selected when default-on, required or automatic and not blocked. */
  checked: boolean;
  /** Required and automatic rows cannot be toggled; blocked rows cannot be selected. */
  disabled: boolean;
  /** After-roll section: `result`, `feature` or `other`. */
  section: 'result' | 'feature' | 'other';
  /** After-roll button text with cost. */
  button: string;
  title?: string;
  /** `presentation.hidden` automatic or required before-roll rule: applied without a row. */
  hidden?: boolean;
  amount?: { binding: string; label: string; min: number; max: number; value: number; costSuffix?: string; bonusSuffix?: string };
  choices?: { binding: string; label: string; ariaLabel: string; value: string;
    options: { id: string; label: string; detail?: number }[] }[];
}

const STOPS = new Set<Step['type']>(['choose', 'requestAmount', 'selectTargets', 'selectEntities', 'requestRoll',
  'branch', 'forEach', 'call', 'handler', 'repostRoll', 'summonEntities', 'borrowCard', 'transform']);
/**
 * Roll-pipeline operations the roll owner folds into the roll itself, and the report-only record of a summon (which
 * entities the pool change before it added). A commit run lists them in `folded` and never in `result.operations`, so a commit
 * adapter does not send them as state changes.
 */
export const FOLDED_OPERATIONS: ReadonlySet<string> = new Set(['rollModifier', 'rollDifficulty', 'rollTrait', 'rollOutcome',
  'dualityDice', 'damageRules', 'experienceCost', 'outgoingDamage', 'requestChatRoll', 'requestDamage', 'summonEntities']);
/** Advantage and disadvantage die sizes the roll dialog can roll. */
const ADVANTAGE_DICE = new Set([4, 6, 8, 10, 12, 20, 100]);
const isAdvantageDie = (size: number | undefined): size is AdvantageDie => size !== undefined && ADVANTAGE_DICE.has(size);
/** Steps that only change Duality rolls. */
const DUALITY_ONLY = new Set<Step['type']>(['dualityDice', 'rollDifficulty']);
const DUALITY_KINDS = new Set(['action', 'reaction']);

const CANCEL_ALL: Interactions = {
  choose: () => CANCELLED, selectTargets: () => CANCELLED, selectEntities: () => CANCELLED, selectDice: () => CANCELLED,
  requestAmount: () => CANCELLED, requestRoll: () => CANCELLED, requestChatRoll: () => CANCELLED, requestDamage: () => CANCELLED,
  summonEntities: () => CANCELLED, borrowCard: () => CANCELLED, transform: () => CANCELLED,
};
/** The neutral faces of a blocker probe: it shows no result, so it throws no dice. */
const NO_DICE = dieByDie(() => 1);

const number = (value: JsonValue | undefined): number | undefined => typeof value === 'number' ? value : undefined;
const sentence = (text: string) => text && text[0].toUpperCase() + text.slice(1);
/** The name of a counter's refresh period ("long rest"; texts.json `period.<id>`). */
export const perText = (per: Reset) => periodText(per);

/** Resource and counter declarations: top-level steps of unconditional passive rules. */
export function declarations(automation: Automation): { resources: ResourceStep[]; counters: CounterStep[]; states: StateStep[] } {
  const resources: ResourceStep[] = [];
  const counters: CounterStep[] = [];
  const states: StateStep[] = [];
  for (const rule of automation.rules) {
    if (rule.trigger.type !== 'passive' || rule.condition !== undefined) continue;
    for (const step of rule.steps)
      if (step.type === 'resource') resources.push(step);
      else if (step.type === 'counter') counters.push(step);
      else if (step.type === 'state') states.push(step);
  }
  return { resources, counters, states };
}

/** The step at a runtime diagnostic path (`/rules/<i>/steps/<j>...`), if any. */
export function stepAt(automation: Automation, path: string): Step | undefined {
  if (!path.startsWith('/rules/')) return undefined;
  let node: unknown = automation;
  for (const raw of path.slice(1).split('/')) {
    if (node === null || typeof node !== 'object') return undefined;
    node = (node as Record<string, unknown>)[raw.replace(/~1/g, '/').replace(/~0/g, '~')];
  }
  return node !== null && typeof node === 'object' && typeof (node as { type?: unknown }).type === 'string' ? node as Step : undefined;
}

/**
 * Evaluates a value as a step of `source` would (`evaluateExpression` of the runtime, read-only, nothing staged). Returns
 * undefined when the value cannot be evaluated now.
 */
export async function probe(ctx: RuntimeContext, source: RuntimeSource, value: Value,
  options: { trigger?: Trigger; lets?: readonly Step[]; event?: RuntimeEvent } = {}): Promise<JsonValue | undefined> {
  const result = evaluateExpression(ctx, source, value, options);
  return result.ok ? result.value : undefined;
}

function textVars(source: RuntimeSource, rule: Rule, labels: SurfaceLabels): TextVars {
  return { actor: labels.actor, source: source.name, origin: labels.origin, label: rule.label };
}

/**
 * Title of a roll a rule makes or requests: its `texts.roll` (required exactly when the rule requests, posts or reposts a
 * roll); undefined for a rule that makes none.
 */
export function ruleRollTitle(source: RuntimeSource, rule: Rule, labels: SurfaceLabels): string | undefined {
  return rule.texts?.roll !== undefined || requiredRuleTexts(rule).includes('roll')
    ? formatText(ruleText(rule, 'roll'), textVars(source, rule, labels)) : undefined;
}

/** Text of a rule's chat button (a follow-up; an after-roll trigger; a claim): its `texts.chatButton` (required). */
export function ruleChatButtonText(source: RuntimeSource, rule: Rule, labels: SurfaceLabels): string {
  return formatText(ruleText(rule, 'chatButton'), textVars(source, rule, labels));
}

/** A pool's name; a core track's noun for `n`. */
export function poolLabel(ctx: RuntimeContext, pool: PoolId, n = 2): string {
  if ('track' in pool) return trackNoun(pool.track, n);
  if ('pool' in pool) {
    if (isSourcePoolKey(pool.pool)) return sourcePoolLabel(Object.values(ctx.sources ?? {}), pool.pool);
    const definition = poolDefinitionByKey(Object.values(ctx.sources ?? {}), pool.pool);
    return definition ? declarations(definition.source.automation).resources.find(r => r.id === definition.resource)?.label ?? pool.pool
      : pool.pool;
  }
  const owner = ctx.sources?.[pool.source];
  return owner ? declarations(owner.automation).resources.find(r => r.id === pool.resource)?.label ?? pool.resource : pool.resource;
}

export function poolOf(json: JsonValue | undefined): PoolId | undefined {
  const target = json && typeof json === 'object' && !Array.isArray(json) ? json.resource : undefined;
  if (!target || typeof target !== 'object' || Array.isArray(target) || typeof target.actor !== 'string') return undefined;
  if (typeof target.track === 'string') return { actor: target.actor, track: target.track as Track };
  if (typeof target.pool === 'string') return { actor: target.actor, pool: target.pool };
  return typeof target.source === 'string' && typeof target.resource === 'string'
    ? { actor: target.actor, source: target.source, resource: target.resource } : undefined;
}

export const samePool = (a: PoolId, b: PoolId) => a.actor === b.actor && ('track' in a ? 'track' in b && a.track === b.track
  : 'pool' in a ? 'pool' in b && a.pool === b.pool
  : 'source' in b && a.source === b.source && a.resource === b.resource);

async function resolvePool(ctx: RuntimeContext, source: RuntimeSource, ref: ResourceRef,
  options: { trigger?: Trigger; lets?: readonly Step[]; event?: RuntimeEvent }): Promise<PoolId | undefined> {
  if ('track' in ref) return { actor: ctx.actor, track: ref.track };
  if ('resource' in ref) {
    // A shared or bound pool is a character-level pool, which the runtime resolves.
    const { shared, bound } = poolDeclarations(source.automation);
    if (!shared.some(item => item.id === ref.resource) && !bound.some(item => item.id === ref.resource))
      return { actor: ctx.actor, source: source.key, resource: ref.resource };
    return poolOf(await probe(ctx, source, { expr: `resource(${JSON.stringify(ref.resource)})` }, options));
  }
  return poolOf(await probe(ctx, source, ref, options));
}

const resourceRead = async (ctx: RuntimeContext, source: RuntimeSource, id: string) =>
  number(await probe(ctx, source, { expr: `resources[${JSON.stringify(id)}]` }));

/**
 * Highest value a declared resource may hold: the runtime's capacity rule (`resourceCapacity`), so the sheet's inputs and
 * manual adjustment use the one computation every change step uses. It counts each shared pool once. Throws when a limit
 * cannot be read.
 */
export async function resourceRoom(ctx: RuntimeContext, source: RuntimeSource, step: ResourceStep): Promise<number> {
  const room = resourceCapacity(ctx, source, step.id);
  return room === undefined ? Number.POSITIVE_INFINITY : Math.max(0, room);
}

/** Current value and maximum of each declared resource of a source, and the room its group leaves (`room`). */
export async function resourceViews(ctx: RuntimeContext, source: RuntimeSource): Promise<ResourceView[]> {
  const views: ResourceView[] = [];
  for (const rule of source.automation.rules) {
    if (rule.trigger.type !== 'passive' || rule.condition !== undefined) continue;
    for (const step of rule.steps) {
      if (step.type === 'bindPool' && step.display !== undefined) {
        // A binding of the pool of the character that applied the effect is that character's own pool when it is this sheet's: the
        // sheet's own resource field already shows it, so the binding adds no second field.
        if (step.actor === 'source' && source.applier !== undefined && source.applier === ctx.ownActor) continue;
        // A bound pool with a display is shown read-only under its binding's label (the applying character's pool, for a held effect).
        const value = await resourceRead(ctx, source, step.id);
        const shown = value === undefined ? undefined : number(await probe(ctx, source, step.display));
        if (value !== undefined && shown !== undefined) views.push({ id: step.id, label: stepText(step, 'label'), value, shown });
        continue;
      }
      if (step.type !== 'resource') continue;
      const value = await resourceRead(ctx, source, step.id);
      if (value === undefined) continue;
      const shown = step.display === undefined ? undefined : number(await probe(ctx, source, step.display));
      const max = step.max === undefined ? undefined : number(await probe(ctx, source, step.max));
      let room: number | undefined;
      let groupMax: number | undefined;
      if (step.group !== undefined && step.groupMax !== undefined) {
        try { room = await resourceRoom(ctx, source, step); } catch { room = undefined; }
        try { groupMax = number(await probe(ctx, source, step.groupMax)); } catch { groupMax = undefined; }
      }
      views.push({ id: step.id, label: step.label, value, ...shown !== undefined && { shown }, ...max !== undefined && { max }, ...room !== undefined && { room },
        ...step.group && { group: step.group }, ...groupMax !== undefined && { groupMax },
        ...(step.cardOnly || rule.presentation?.cardOnly) && { cardOnly: true } });
    }
  }
  return views;
}

/** Source kinds whose resources show on their own card, never in the sheet header. */
const CARD_PLACED = new Set<RuntimeSource['kind']>(['card', 'spell', 'borrowed']);
const cardPlaced = (source: RuntimeSource) => CARD_PLACED.has(source.kind) || source.inventory;

/**
 * The resources of the sheet header, in source order. A resource shows there unless it is `cardOnly`, its source is inactive, its source is a domain card
 * (a loadout or borrowed card or a spell) or an inventory item, or it shares a pool such a source declares: those
 * show on their card. A binding of another character's pool (`bindPool {actor: "source"}`) shows on its effect. Class, subclass, heritage, equipment and effect resources keep the header.
 */
export function headerResources<T extends { source: RuntimeSource; resources: readonly ResourceView[] }>(rows: readonly T[]):
  Array<{ source: RuntimeSource; resource: ResourceView }> {
  const cardPools = new Set(rows.filter(row => !row.source.inactive && cardPlaced(row.source))
    .flatMap(row => poolDeclarations(row.source.automation).shared.map(item => item.pool)));
  return rows.flatMap(row => {
    if (row.source.inactive || cardPlaced(row.source)) return [];
    const pools = poolDeclarations(row.source.automation);
    return row.resources.filter(resource => {
      if (resource.cardOnly) return false;
      const bound = pools.bound.find(item => item.id === resource.id);
      if (bound) return bound.actor !== 'source' && !cardPools.has(bound.pool);
      const pool = pools.shared.find(item => item.id === resource.id)?.pool;
      return pool === undefined || !cardPools.has(pool);
    }).map(resource => ({ source: row.source, resource }));
  });
}
/** Rule ID of a manual resource adjustment; the host batch records it as the workflow rule. */
export const ADJUST_RULE = 'manual-resource-adjust';

/**
 * Manual adjustment of a declared source resource (the sheet's resource input): a run that sets the resource to `value`,
 * clamped to 0 and `resourceRoom`. Resolves undefined when the clamped value
 * equals the current one, and an error message when the run fails.
 */
export async function resourceAdjustment(ctx: RuntimeContext, source: RuntimeSource, id: string, value: number,
  labels: SurfaceLabels): Promise<CommitRun | string | undefined> {
  const step = declarations(source.automation).resources.find(item => item.id === id);
  if (!step) return `${source.name} has no resource "${id}".`;
  if (!Number.isFinite(value)) return `${step.label}: enter a whole number.`;
  const current = await resourceRead(ctx, source, id);
  if (current === undefined) return `${step.label} cannot be read.`;
  let limit: number;
  try { limit = await resourceRoom(ctx, source, step); } catch (error) { return (error as Error).message; }
  const next = Math.max(0, Math.min(limit, Math.floor(value)));
  if (next === current) return undefined;
  const rule: Rule = { id: ADJUST_RULE, label: step.label, trigger: { type: 'action' },
    steps: [{ type: 'change', resource: { resource: id }, operation: 'set', amount: next }] };
  // The edit's report is titled as the field's run always was ("<origin> - <source> - <field>").
  fillRuleTexts(rule, { source: source.name, ...labels.origin && { origin: labels.origin } });
  const derived: RuntimeSource = { ...source, automation: { ...source.automation,
    rules: [...source.automation.rules.filter(item => item.id !== ADJUST_RULE), rule] } };
  const result = await runRule({ ...ctx, interactions: undefined }, derived, ADJUST_RULE);
  if (result.status !== 'completed')
    return `Could not adjust ${step.label}: ${result.status === 'failed' ? result.diagnostics[0]?.message ?? 'unknown error' : result.status}`;
  return commitRun(ctx, source, rule, result, labels, { label: step.label });
}

/**
 * An editable state of a source: its value, or none for an optional state that holds none. `options` lists the
 * values of an enum state (a choice field, whose value is one of them); `once` shows a field that holds a value read-only.
 */
export interface StateFieldView { state: string; label: string; value?: number | string; optional: boolean; options?: string[]; once?: boolean }

/** The `presentation.stateFields` of a source with their current values. A value that cannot be read is left out. */
export async function stateFieldViews(ctx: RuntimeContext, source: RuntimeSource): Promise<StateFieldView[]> {
  const views: StateFieldView[] = [];
  for (const field of source.automation.presentation?.stateFields ?? []) {
    const step = declarations(source.automation).states.find(item => item.id === field.state);
    if (!step) continue;
    const ref = `state[${JSON.stringify(field.state)}]`;
    const optional = step.optional === true;
    const options = typeof step.valueType === 'object' && 'enum' in step.valueType ? [...step.valueType.enum] : undefined;
    const base = { state: field.state, label: field.label, optional, ...options && { options }, ...field.once && { once: true } };
    if (optional && await probe(ctx, source, { expr: `present(${ref})` }) !== true) {
      views.push(base);
      continue;
    }
    if (options) {
      // A choice field: the saved value must be one of the enum's values (the runtime checks the type when it reads it).
      const value = await probe(ctx, source, { expr: optional ? `coalesce(${ref}, ${JSON.stringify(options[0])})` : ref });
      if (typeof value === 'string' && options.includes(value)) views.push({ ...base, value });
      continue;
    }
    const value = number(await probe(ctx, source, { expr: optional ? `coalesce(${ref}, 0)` : ref }));
    if (value !== undefined) views.push({ ...base, value });
  }
  return views;
}

/** The rule id of a state field edit (see `stateFieldEdit`). */
export const STATE_FIELD_RULE = 'state-field';

/**
 * A state field edit as a one-step rule of the source (the probe's pattern), so it commits through the ordinary commit
 * path: `setState` of a whole number, or `clear` for a blank optional field. It logs no report not.
 */
export function stateFieldEdit(source: RuntimeSource, view: StateFieldView, value: number | string | undefined): { source: RuntimeSource; rule: Rule } {
  const rule: Rule = { id: STATE_FIELD_RULE, label: view.label, trigger: { type: 'action', visibility: 'chat' }, presentation: { noReport: true },
    steps: [value === undefined ? { type: 'setState', state: view.state, clear: true } : { type: 'setState', state: view.state, value }] };
  fillRuleTexts(rule, { source: source.name });
  return { source: { ...source, automation: { ...source.automation, rules: [...source.automation.rules.filter(item => item.id !== STATE_FIELD_RULE), rule] } }, rule };
}

/** The counter of the first active effect with each `presentation.effectCounters` key. */
export async function effectCounterViews(ctx: RuntimeContext, source: RuntimeSource): Promise<EffectCounterView[]> {
  const views: EffectCounterView[] = [];
  for (const entry of source.automation.presentation?.effectCounters ?? []) {
    let text = sharedText('effectCounter.inactive');
    for (const effect of Object.values(ctx.sources ?? {})) {
      if (effect.kind !== 'effect' || effect.name !== entry.effect) continue;
      const step = declarations(effect.automation).states.find(item => item.id === 'counter' && item.valueType === 'number');
      if (!step) continue;
      const value = number(await probe(ctx, effect, { expr: 'state.counter' }));
      const max = step.max === undefined ? 0 : number(await probe(ctx, effect, step.max));
      if (value === undefined || max === undefined) throw new Error(`Could not read the counter of ${effect.name}`);
      text = sharedText('effectCounter.value', { amount: value, dice: `d${max}` });
      break;
    }
    views.push({ label: entry.label, text, ...entry.cardOnly && { cardOnly: true } });
  }
  return views;
}

/** Display name of a mode: the name of the effect a `setMode` step of the group applies for it, else the mode ID. */
function modeLabel(automation: Automation, group: string, mode: string): string {
  for (const rule of automation.rules)
    for (const step of walkSteps(rule.steps))
      if (step.type === 'setMode' && step.group === group && step.mode === mode) return step.effect.name;
  return mode;
}

/** Active modes of the source's declared mode groups, read from its saved state. */
export function modeViews(ctx: RuntimeContext, source: RuntimeSource): ModeView[] {
  const groups: string[] = [];
  for (const rule of source.automation.rules)
    for (const step of walkSteps(rule.steps))
      if (step.type === 'setMode' && !groups.includes(step.group)) groups.push(step.group);
  const saved = ctx.state.sources[source.key]?.modes ?? {};
  return groups.flatMap(group => {
    const mode = Object.hasOwn(saved, group) ? saved[group].mode : undefined;
    return mode ? [{ group, mode, label: modeLabel(source.automation, group, mode) }] : [];
  });
}

/** The entities the source holds, read from its saved state (its `entities`, as `createEntity` steps made them). */
export function entityViews(ctx: RuntimeContext, source: RuntimeSource): EntityView[] {
  return (ctx.state.sources[source.key]?.entities ?? []).map(entity =>
    ({ id: entity.id, kind: entity.kind, name: entity.name, stats: { ...entity.stats } }));
}

/** Remaining uses of a declared counter. */
export async function counterView(ctx: RuntimeContext, source: RuntimeSource, step: CounterStep): Promise<CounterView | undefined> {
  const declared = number(await probe(ctx, source, step.max));
  if (declared === undefined) return undefined;
  const max = Math.max(declared, counterOverride(ctx, source, step.id));
  const used = ctx.state.sources[source.key]?.counters?.[step.id]?.used ?? 0;
  const left = Math.max(0, max - used);
  return { id: step.id, max, used, left, per: step.per, text: sharedText('counter.text', { uses: left, usesMax: max, period: perText(step.per) }) };
}

/** Upfront cost: top-level spends before the first interactive or control step, merged per pool. */
export async function ruleCost(ctx: RuntimeContext, source: RuntimeSource, rule: Rule, event?: RuntimeEvent,
  overrides: readonly Step[] = [], basis: 'payment' | 'preview' = 'payment'): Promise<CostPart[]> {
  const lets: Step[] = [];
  const parts: CostPart[] = [];
  for (const step of rule.steps) {
    if (step.type === 'requestAmount') {
      const override = overrides.find(item => item.type === 'let' && item.as === step.as);
      lets.push(override ?? { type: 'let', as: step.as, value: step.inline ? 1 : 0 });
      continue;
    }
    if (step.type === 'choose' && step.inline && step.options?.length) {
      const override = overrides.find(item => item.type === 'let' && item.as === step.as);
      if (override) { lets.push(override); continue; }
      const selected = step.inline.default === undefined ? step.options[0].id
        : await probe(ctx, source, step.inline.default, { trigger: rule.trigger, lets, event });
      if (typeof selected !== 'string' || !step.options.some(option => option.id === selected)) break;
      lets.push({ type: 'let', as: step.as, value: [selected] });
      continue;
    }
    // A transformation pays its Stress after the form is chosen; the button shows it as the action's cost.
    if (step.type === 'transform' && step.stress) {
      const pool: PoolId = { actor: ctx.actor, track: 'stress' };
      const existing = parts.find(part => samePool(part.pool, pool));
      if (existing) existing.amount += step.stress;
      else parts.push({ pool, label: poolLabel(ctx, pool), amount: step.stress });
    }
    if (STOPS.has(step.type)) break;
    if (step.type === 'let') { lets.push(step); continue; }
    if (step.type !== 'spend') continue;
    const options = { trigger: rule.trigger, lets, event };
    const pool = await resolvePool(ctx, source, step.resource, options);
    const shown = basis === 'preview' && step.preview !== undefined ? step.preview : step.amount;
    const probed = typeof shown === 'number' ? shown : number(await probe(ctx, source, shown, options));
    const amount = shown === step.preview && probed !== undefined ? Math.max(0, probed) : probed;
    if (!pool || amount === undefined) throw new Error(`Could not determine the cost of ${rule.label ?? rule.id}`);
    const existing = parts.find(part => samePool(part.pool, pool));
    if (existing) existing.amount += amount;
    else parts.push({ pool, label: poolLabel(ctx, pool), amount });
  }
  return parts;
}

/** Cost wording: "1 Hope, 2 Armor Slots"; zero amounts are omitted. */
export function costText(parts: readonly CostPart[]): string {
  return parts.filter(part => part.amount)
    .map(part => 'track' in part.pool ? trackCountText(part.pool.track, part.amount) : sharedText('cost.part', { amount: part.amount, resource: part.label }))
    .join(sharedJoin('cost.join'));
}

function unpayableText(ctx: RuntimeContext, pool: PoolId, amount?: number): string {
  if (!('track' in pool)) return sharedText('blocked.notEnough', { resource: poolLabel(ctx, pool) });
  // The gold cost blocker names the coins the cost needs.
  return notEnoughTrackText(pool.track, amount);
}

/**
 * Why a rule cannot run now. Exhausted top-level counters come first, then a dry run with
 * every interaction cancelled reports the first unpayable spend, exhausted counter or missing item.
 */
export async function ruleBlocker(ctx: RuntimeContext, source: RuntimeSource, rule: Rule, event?: RuntimeEvent): Promise<string | undefined> {
  const availability = await ruleAvailability(ctx, source, rule, event);
  return availability === NOTHING_TO_EDIT ? undefined : availability;
}

/** {@link ruleAvailability}: the rule's dry run found no die to pick or edit (diagnostic code `nodice`). */
const NOTHING_TO_EDIT: unique symbol = Symbol('nothing to edit');

/**
 * {@link ruleBlocker}, but a dry run that stops at a `selectDice` or posted-roll `editDice` with no die to pick or edit (code
 * `nodice`) gives {@link NOTHING_TO_EDIT}: such a dice trigger stays off the chat card (`damageDiceBelow`, `rerollResourceDice`).
 */
async function ruleAvailability(ctx: RuntimeContext, source: RuntimeSource, rule: Rule, event?: RuntimeEvent): Promise<string | typeof NOTHING_TO_EDIT | undefined> {
  // `require` steps at the start of a rule are its availability checks. They (a short amount resource, a missing Spellcast
  // trait, rest-only timing) are reported before the uses and cost shortfalls below, so they are read first.
  for (const step of rule.steps) {
    if (step.type !== 'require') break;
    if (await probe(ctx, source, step.when, { trigger: rule.trigger, event }) === false)
      return formatText(step.unavailable, { source: source.name });
  }
  // A death-move action's death-state checks are reported before its uses.
  for (const step of rule.steps) {
    if (step.type !== 'deathMove' || step.move === undefined) continue;
    const blocker = ctx.deathMoveAvailability?.(step.move);
    if (blocker) return blocker;
  }
  for (const step of rule.steps) {
    if (step.type !== 'requestRoll') continue;
    if (typeof step.trait === 'object') continue;
    const blocker = ctx.rollAvailability?.({ trait: step.trait, attack: !!step.attack, reaction: !!step.reaction,
      origin: { source: source.key, action: step.action } });
    if (blocker) return blocker;
  }
  // A full Entity limit is reported before the uses and the cost.
  for (const step of rule.steps) {
    if (step.type !== 'summonEntities') continue;
    const blocker = summonUnavailable(ctx, source, step);
    if (blocker) return blocker;
  }
  const counters = declarations(source.automation).counters;
  for (const step of rule.steps) {
    if (step.type !== 'use') continue;
    const counter = counters.find(item => item.id === step.counter);
    const view = counter && await counterView(ctx, source, counter);
    if (view && view.left <= 0) return noUsesLeftText(view.per);
  }
  for (const cost of await ruleCost(ctx, source, rule, event)) {
    let available: number | undefined;
    if ('track' in cost.pool) {
      const track = ctx.state.actors[cost.pool.actor]?.tracks[cost.pool.track];
      available = track && ('current' in track ? track.current : track.max - track.marked);
    } else if ('pool' in cost.pool) {
      const definition = poolDefinitionByKey(Object.values(ctx.sources ?? {}), cost.pool.pool);
      available = ctx.state.pools?.[cost.pool.pool] ?? (isSourcePoolKey(cost.pool.pool) ? 0 : undefined) ?? (definition
        ? number(await probe(ctx, definition.source, { expr: `resources[${JSON.stringify(definition.resource)}]` })) : undefined);
    } else available = number(await probe(ctx, source, { expr: `resources[${JSON.stringify(cost.pool.resource)}]` }));
    if (available !== undefined && cost.amount > available) return unpayableText(ctx, cost.pool, cost.amount);
  }
  const result = await runRule({ ...ctx, interactions: CANCEL_ALL, rollDice: NO_DICE }, source, rule.id, event);
  if (result.status !== 'failed') return undefined;
  const diagnostic = result.diagnostics[0];
  const step = stepAt(source.automation, diagnostic.path)
    ?? (diagnostic.code === 'range' ? stepAt(source.automation, diagnostic.path.slice(0, diagnostic.path.lastIndexOf('/'))) : undefined);
  if (diagnostic.code === 'range' && step?.type === 'requestAmount')
    return step.inline ? undefined : stepText(step, 'unavailable');
  if (diagnostic.code === 'unavailable') return diagnostic.message;
  if (diagnostic.code === 'nodice') return NOTHING_TO_EDIT;
  if (diagnostic.code === 'unpayable') {
    const pool = step?.type === 'spend' ? await resolvePool(ctx, source, step.resource, { trigger: rule.trigger, event }) : undefined;
    return pool ? unpayableText(ctx, pool, diagnostic.amount || undefined) : diagnostic.message;
  }
  if (diagnostic.code === 'exhausted')
    return noUsesLeftText(step?.type === 'use' ? counters.find(item => item.id === step.counter)?.per : undefined);
  return diagnostic.code === 'inventory' ? diagnostic.message : undefined;
}

function blockedTitle(rule: Rule, blocker: string, vars: TextVars): string {
  return rule.texts?.blocked ? sharedText('blocked.withPrefix', { prefix: formatText(rule.texts.blocked, vars), reason: blocker }).trim() : blocker;
}

function buttonText(template: string, vars: TextVars, cost: string): string {
  const text = formatText(template, vars);
  return cost ? sharedText('cost.withCost', { text, cost }) : text;
}

/** Sheet-visible action rules: action timing, not chat-only, not hidden. */
export function isSheetAction(rule: Rule): boolean {
  const trigger = rule.trigger;
  return trigger.type === 'action' && trigger.visibility !== 'chat' && (trigger.timing ?? 'action') === 'action'
    && !rule.presentation?.hidden;
}

const usesCounter = (rule: Rule, id: string) => [...walkSteps(rule.steps)].some(step => step.type === 'use' && step.counter === id);

async function actionView(ctx: RuntimeContext, source: RuntimeSource, rule: Rule, labels: SurfaceLabels): Promise<ActionView | undefined> {
  const condition = ruleCondition(ctx, source, rule);
  if (condition.ok && !condition.value) return undefined;
  const highest = rule.steps.some(step => step.type === 'requestRoll' && step.trait === 'highest');
  const traits = ctx.state.actors[ctx.actor].stats.traits;
  const trait = TRAIT_ORDER.reduce((best, name) => traits[name] > traits[best] ? name : best);
  const vars = { ...textVars(source, rule, labels), ...highest && { trait, traitValue: signed(traits[trait]) } };
  const cost = await ruleCost(ctx, source, rule);
  const blocker = condition.ok ? await ruleBlocker(ctx, source, rule) : sharedText('blocked.unavailableCondition', { problem: condition.diagnostic.message });
  const counters = [...walkSteps(rule.steps)].flatMap(step => step.type === 'use' ? [step.counter] : []);
  // An attack with the highest trait (`texts.button` "Attack {traitValue} ({trait})") shows no cost.
  return { rule, text: buttonText(ruleText(rule, 'button'), vars, highest ? '' : costText(cost)), cost,
    ...blocker && { blocker, title: blockedTitle(rule, blocker, vars) }, counters: [...new Set(counters)] };
}

/**
 * The row controls of a source's shown actions, in rule order: the actions of a button menu (`presentation.menu`) become one
 * menu where its first action is; a menu with one shown action is that action's own button.
 */
function actionItems(source: RuntimeSource, actions: ActionView[], labels: SurfaceLabels): ActionItem[] {
  const menus = source.automation.presentation?.actionMenus ?? [];
  const items: ActionItem[] = [];
  for (const action of actions) {
    const menu = menus.find(item => item.id === action.rule.presentation?.menu);
    const members = menu ? actions.filter(other => other.rule.presentation?.menu === menu.id) : [];
    if (!menu || members.length < 2) { items.push(action); continue; }
    if (members[0] !== action) continue;
    const blockers = new Set(members.map(member => member.blocker));
    const blocker = blockers.size === 1 ? members[0].blocker : undefined;
    items.push({ menu, text: formatText(menu.label, textVars(source, action.rule, labels)), actions: members,
      ...blocker && { blocker, title: members[0].title } });
  }
  return items;
}

/** The sheet row of one source: resources, actions and limited-use counters laid out */
export async function sourceView(ctx: RuntimeContext, source: RuntimeSource, labels: SurfaceLabels): Promise<SourceView> {
  const resources = await resourceViews(ctx, source);
  const declared = declarations(source.automation).counters;
  const counters: CounterView[] = [];
  for (const step of declared) {
    const view = await counterView(ctx, source, step);
    if (view) counters.push(view);
  }
  const actions: ActionView[] = [];
  for (const rule of source.automation.rules) {
    if (!isSheetAction(rule)) continue;
    const view = await actionView(ctx, source, rule, labels);
    if (view) actions.push(view);
  }
  const items = actionItems(source, actions, labels);
  const sheetRules = source.automation.rules.filter(isSheetAction);
  const grouped = new Set<ActionItem>();
  const groups: SourceView['layout']['groups'] = [];
  const trailing: CounterView[] = [];
  for (const counter of counters) {
    const users = sheetRules.filter(rule => usesCounter(rule, counter.id));
    // A counter no sheet action spends (one a roll option, chat trigger or damage option spends, or none) is shown at the
    // row end, so the card always shows its uses left.
    if (!users.length) { trailing.push(counter); continue; }
    if (users.length === sheetRules.length) { trailing.push(counter); continue; }
    const members = items.filter(item => itemRules(item).some(rule => users.includes(rule)) && !grouped.has(item));
    members.forEach(item => grouped.add(item));
    groups.push({ counter, actions: members });
  }
  return { source, resources, modes: modeViews(ctx, source), entities: entityViews(ctx, source), effectCounters: await effectCounterViews(ctx, source), stateFields: await stateFieldViews(ctx, source),
    counters, actions,
    ...source.automation.presentation?.resourceLayout && { resourceLayout: source.automation.presentation.resourceLayout },
    layout: { loose: items.filter(item => !grouped.has(item)), groups, trailing } };
}

function diceText(json: JsonValue | undefined): string | undefined {
  if (!json || typeof json !== 'object' || Array.isArray(json)) return undefined;
  const count = number(json.count), sides = number(json.sides), bonus = number(json.bonus);
  if (count === undefined || sides === undefined) return undefined;
  if (count === 0) return bonus ? signed(bonus) : undefined;
  // Subtracted dice (a penalty die) are a negative dice term, as `-1d6`; a bonus keeps its own sign.
  return signedDice(`${json.subtract === true ? '-' : ''}${count}d${sides}${bonus ? signed(bonus) : ''}`);
}

/** The roll card section of each chat button style: a primary button sits with the result, a secondary one with the features. */
const STYLE_SECTION: Record<ChatButtonStyle, RollRuleView['section']> = { primary: 'result', secondary: 'feature', tertiary: 'other' };
/** The button classes of each chat button style. */
const STYLE_CLASS: Record<ChatButtonStyle, string> = { primary: 'small primary', secondary: 'small', tertiary: 'small related' };

/** A chat card button's classes: its rule's `presentation.chatButton` (`style`) when it sets one, else the button's default style. */
export function chatButtonClass(style: ChatButtonStyle | undefined, fallback: ChatButtonStyle): string {
  return STYLE_CLASS[style ?? fallback];
}

/** The classes of a roll card section's buttons. */
export function sectionButtonClass(section: RollRuleView['section']): string {
  return { result: STYLE_CLASS.primary, feature: STYLE_CLASS.secondary, other: STYLE_CLASS.tertiary }[section];
}

/**
 * After-roll section: the rule's `presentation.chatButton` when it sets one, else `feature` (secondary) for source-targeted
 * triggers, else `other` (tertiary).
 */
export function rollSection(trigger: Extract<Trigger, { type: 'roll' }>, presentation?: Rule['presentation']): RollRuleView['section'] {
  const style = presentation?.chatButton;
  return style ? STYLE_SECTION[style] : trigger.on.startsWith('source:') ? 'feature' : 'other';
}

export async function rollPreview(ctx: RuntimeContext, source: RuntimeSource, rule: Rule, event: RuntimeEvent,
  lets: Step[] = []): Promise<{ value: number; dice: string[] }> {
  const options = { trigger: rule.trigger, event, lets };
  let value = 0;
  const dice: string[] = [];
  for (const step of rule.steps) {
    if (step.type !== 'rollModifier') continue;
    if (step.value !== undefined) value += number(await probe(ctx, source, step.value, options)) ?? 0;
    if (step.dice) {
      const { count, sides, bonus, subtract } = step.dice;
      const text = diceText(await probe(ctx, source, { count, sides, ...bonus !== undefined && { bonus }, ...subtract && { subtract } }, options));
      if (text) dice.push(text);
    }
  }
  return { value, dice };
}

async function rollRuleView(ctx: RuntimeContext, source: RuntimeSource, rule: Rule, event: RuntimeEvent,
  labels: SurfaceLabels, initial?: { attackFear?: number }): Promise<RollRuleView | undefined> {
  const trigger = rule.trigger;
  if (trigger.type !== 'roll') return undefined;
  const condition = ruleCondition(ctx, source, rule, event);
  if (condition.ok && !condition.value) return undefined;
  const vars = textVars(source, rule, labels);
  const lets: Step[] = [];
  let amount: RollRuleView['amount'];
  const choices: NonNullable<RollRuleView['choices']> = [];
  for (const step of rule.steps) {
    if (step.type === 'requestAmount' && step.inline) {
      const min = number(await probe(ctx, source, step.min, { trigger, event, lets }));
      const max = number(await probe(ctx, source, step.max, { trigger, event, lets }));
      if (min === undefined || max === undefined) throw new Error(`${step.prompt}: amount bounds are unavailable`);
      const limit = Math.min(max, step.maxLimit ?? 1000);
      const fear = initial?.attackFear;
      const value = step.initialFrom === 'attackFear' && Number.isInteger(fear) && fear! >= min && fear! <= limit
        ? fear! : step.default ?? min;
      amount = { binding: step.as, label: step.prompt, min, max: limit, value,
        costSuffix: step.costSuffix, bonusSuffix: step.bonusSuffix };
      lets.push({ type: 'let', as: step.as, value });
    } else if (step.type === 'choose' && step.inline && step.options) {
      const options: NonNullable<RollRuleView['choices']>[number]['options'] = [];
      for (const option of step.options) {
        const detail = option.detail === undefined ? undefined : number(await probe(ctx, source, option.detail, { trigger, event, lets }));
        if (option.detail !== undefined && detail === undefined) throw new Error(`${step.prompt}: option details are unavailable`);
        options.push({ id: option.id, label: option.label, ...detail !== undefined && { detail } });
      }
      const value = step.inline.default === undefined ? options[0]?.id
        : await probe(ctx, source, step.inline.default, { trigger, event, lets });
      if (typeof value !== 'string' || !options.some(option => option.id === value))
        throw new Error(`${step.prompt}: the default is not an available choice`);
      choices.push({ binding: step.as, label: step.prompt,
        ariaLabel: step.inline.ariaLabel?.replace(/\{sourceAction\}/g, sourceActionLabel(labels.origin, source.name, ruleText(rule, 'label')))
          ?? step.prompt, value, options });
      lets.push({ type: 'let', as: step.as, value: [value] });
    } else if (step.type !== 'require') break;
  }
  const preview = await rollPreview(ctx, source, rule, event, lets);
  const { value } = preview;
  const displayDice = rule.presentation?.optionDice;
  const dice = displayDice === undefined ? preview.dice
    : [diceText(await probe(ctx, source, { count: displayDice.count, sides: displayDice.sides,
      ...displayDice.bonus !== undefined && { bonus: displayDice.bonus } }, { trigger, event }))].filter((text): text is string => !!text);
  const displayValue = rule.presentation?.optionValue === undefined ? value
    : number(await probe(ctx, source, rule.presentation.optionValue, { trigger, event })) ?? 0;
  const cost = await ruleCost(ctx, source, rule, event);
  const costLabel = costText(rule.steps.some(step => step.type === 'spend' && step.preview !== undefined)
    ? await ruleCost(ctx, source, rule, event, [], 'preview') : cost);
  const declared = declarations(source.automation).counters;
  const use = rule.steps.find((step): step is Extract<Step, { type: 'use' }> => step.type === 'use');
  const counterStep = use && declared.find(step => step.id === use.counter);
  const counter = counterStep && await counterView(ctx, source, counterStep);
  const availability = condition.ok ? await ruleAvailability(ctx, source, rule, event)
    : sharedText('blocked.unavailableCondition', { problem: condition.diagnostic.message });
  // A rule with no die to pick or edit on this roll is not offered.
  if (availability === NOTHING_TO_EDIT) return undefined;
  const blocker = availability;
  const activation = trigger.activation;
  const optionNote = rule.texts?.optionNote ? formatText(rule.texts.optionNote, vars)
    : activation === 'required' ? sharedText('option.note.required') : activation === 'automatic' ? sharedText('option.note.automatic') : '';
  const consumption = source.inventory && rule.steps.some(step => step.type === 'consumeItem' && step.amount === 1);
  const quantity = ctx.state.quantities[source.key];
  if (consumption && quantity === undefined) throw new Error(`Inventory quantity is unavailable for ${source.name}`);
  const note = [consumption ? sharedText('option.note.consumes', { item: source.name, qty: quantity }) : '', optionNote].filter(Boolean)
    .join(sharedJoin('option.note.join'));
  const before = trigger.phase === 'before';
  return {
    source, rule, activation,
    // A before-roll row shows its `texts.name` and `texts.option`; an after-roll rule is named by its label.
    name: before ? formatText(ruleText(rule, 'name'), vars) : ruleText(rule, 'label'),
    text: before ? formatText(ruleText(rule, 'option'), vars) : ruleText(rule, 'label'),
    ...displayValue && { value: displayValue }, preview, dice, cost, costText: costLabel, ...amount && { amount },
    ...choices.length && { choices },
    ...counter && { counter },
    detail: [rule.description, sentence(note), counter ? sharedText('option.usesLeft', { uses: counter.left, usesMax: counter.max }) : '']
      .filter(Boolean).join(' '),
    ...blocker && { blocker, title: blockedTitle(rule, blocker, vars) },
    checked: !blocker && (activation !== 'optional' || !!trigger.defaultOn),
    disabled: !!blocker || activation !== 'optional',
    section: rollSection(trigger, rule.presentation),
    // Only an after-roll rule is a chat button.
    button: before ? '' : buttonText(ruleText(rule, 'chatButton'), vars, costLabel),
  };
}

/**
 * Roll-dialog option rows: before-roll rules that apply to this roll, in sheet source order. Hidden automatic
 * and required rules are included with `hidden` set, so they apply without a row; hidden optional rules are not.
 */
export async function rollOptionViews(ctx: RuntimeContext, sources: readonly RuntimeSource[], roll: RollContextData,
  meta: RollMeta, labels: (source: RuntimeSource) => SurfaceLabels, initial?: { attackFear?: number }): Promise<RollRuleView[]> {
  return rollViews(ctx, sources, 'before', roll, meta, labels, initial);
}

/** The roll reward bonuses that apply to a finished roll, and the rules that grant them (named in the reward claim). */
export interface RollRewardBonus {
  hope: number;
  stress: number;
  rules: { source: string; rule: string }[];
  /** Rules whose condition could not be evaluated: they add nothing, and the roll owner tells the player once per source. */
  problems?: { source: string; message: string }[];
}

/**
 * The roll reward bonus rules (`isRollRewardRule`) of `sources` whose trigger matches the roll and whose condition holds, in sheet
 * order, with their summed amounts. A rule whose condition cannot be evaluated adds nothing and is listed in `problems`.
 */
export function rollRewardBonus(ctx: RuntimeContext, sources: readonly RuntimeSource[], roll: RollData, meta: RollMeta): RollRewardBonus {
  const bonus: RollRewardBonus = { hope: 0, stress: 0, rules: [] };
  for (const source of sources)
    for (const rule of source.automation.rules) {
      if (!isRollRewardRule(rule) || !rollMatches(rule.trigger, roll, meta, ctx.actor, source.key)) continue;
      const condition = ruleCondition(ctx, source, rule, { roll });
      if (!condition.ok) {
        (bonus.problems ??= []).push({ source: source.key, message: `${source.name}: ${condition.diagnostic.message}` });
        continue;
      }
      if (!condition.value) continue;
      for (const step of rule.steps) if (step.type === 'rollReward') {
        bonus.hope += step.hope ?? 0;
        bonus.stress += step.stress ?? 0;
      }
      bonus.rules.push({ source: source.key, rule: rule.id });
    }
  return bonus;
}

/** After-roll trigger buttons for a finished roll. */
export async function rollTriggerViews(ctx: RuntimeContext, sources: readonly RuntimeSource[], roll: RollData,
  meta: RollMeta, labels: (source: RuntimeSource) => SurfaceLabels): Promise<RollRuleView[]> {
  return rollViews(ctx, sources, 'after', roll, meta, labels);
}

async function rollViews(ctx: RuntimeContext, sources: readonly RuntimeSource[], phase: 'before' | 'after',
  roll: RollContextData, meta: RollMeta, labels: (source: RuntimeSource) => SurfaceLabels,
  initial?: { attackFear?: number }): Promise<RollRuleView[]> {
  const views: RollRuleView[] = [];
  for (const source of sources)
    for (const rule of source.automation.rules) {
      const trigger = rule.trigger;
      if (trigger.type !== 'roll' || trigger.phase !== phase) continue;
      // Passive roll modifiers fold into the roll's bonus modifiers ; they are not option rows.
      if (phase === 'before' && isPassiveRollModifier(rule)) continue;
      // Roll reward bonuses fold into the roll's reward claim ; they are not triggers.
      if (phase === 'after' && isRollRewardRule(rule)) continue;
      const hidden = !!rule.presentation?.hidden;
      if (hidden && (phase === 'before' ? trigger.activation === 'optional' : trigger.activation !== 'automatic')) continue;
      if (!rollMatches(trigger, roll, meta, ctx.actor, source.key)) continue;
      if (phase === 'before' && !DUALITY_KINDS.has(roll.kind) && rule.steps.length
        && rule.steps.every(step => DUALITY_ONLY.has(step.type))) continue;
      const view = await rollRuleView(ctx, source, rule, { roll }, labels(source), initial);
      // An after-roll trigger with no uses left stays off the chat card; before-roll rows stay, disabled, with the reason.
      if (view && phase === 'after' && view.counter && view.counter.left <= 0) continue;
      if (view) views.push(hidden ? { ...view, hidden } : view);
    }
  return views;
}

/**
 * "ACTION USED" lines for a completed run: leading spends merge into one "spent..." line, then
 * one line per visible change, then report texts. `texts.report` replaces the generated effect lines.
 */
export function actionReport(ctx: RuntimeContext, source: RuntimeSource, rule: Rule, result: Completed,
  labels: SurfaceLabels): { title: string; lines: string[]; silent?: true } {
  const vars = textVars(source, rule, labels);
  const actorName = (id: string) => result.state.actors[id]?.name ?? ctx.state.actors[id]?.name ?? id;
  // A line about another character names them (texts.json `report.otherActor`).
  const prefix = (actor: string, line: string) => actor === ctx.actor ? line : sharedText('report.otherActor', { actor: actorName(actor), line });
  const operations = result.operations;
  const leading: CostPart[] = [];
  let index = 0;
  for (; index < operations.length; index++) {
    const op = operations[index];
    if (op.type === 'use' || op.type === 'requestChatRoll' || op.type === 'requestDamage') continue;
    if (op.type !== 'spend') break;
    const pool = poolOf(op.resource);
    if (!pool) break;
    const existing = leading.find(part => samePool(part.pool, pool));
    if (existing) existing.amount += number(op.amount) ?? 0;
    else leading.push({ pool, label: poolLabel(ctx, pool), amount: number(op.amount) ?? 0 });
  }
  const costLine = costText(leading) ? sharedText('report.spent', { cost: costText(leading) }) : undefined;
  const lines: string[] = costLine ? [costLine] : [];
  const effectNames = new Map<string, string>();
  // A mode effect applied by an earlier run is named by the source's own mode definitions.
  for (const item of source.automation.rules)
    for (const step of walkSteps(item.steps)) if (step.type === 'setMode') effectNames.set(step.effect.key, step.effect.name);
  // A mode change reports the mode it entered and left, not the effect it applied and removed for it.
  const modeEffects = new Set(operations.flatMap(op => op.type === 'setMode' && typeof op.effect === 'string' ? [op.effect] : []));
  // A summon reports the entities it added ("summoned 2 Fate Spirits (First Circle)"), not the pool change before it.
  const summoned = new Set(operations.flatMap((op, i) => op.type === 'summonEntities' && operations[i - 1]?.type === 'change' ? [i - 1] : []));
  // Entity names for entity-change lines: as the run left them, else as they were before it (a removed entity).
  const entityName = (source: JsonValue | undefined, id: JsonValue | undefined) => {
    const find = (state: WorkflowState) => state.sources[String(source)]?.entities?.find(entity => entity.id === id)?.name;
    return find(result.state) ?? find(ctx.state) ?? String(id);
  };
  operations.slice(index).forEach((op, i) => {
    // `presentation.explicitReport`: only the cost line and the rule's own report steps.
    if (rule.presentation?.explicitReport && op.type !== 'report') return;
    if (summoned.has(index + i)) return;
    const line = operationLine(ctx, op, effectNames, prefix, modeEffects, entityName);
    if (line) lines.push(line);
  });
  // A sheet action that changed nothing visible is reported as "used"; an action roll posts its own roll card instead.
  const reported = applyReportLines(rule.texts, lines, vars, costLine !== undefined);
  return {
    // Every reporting rule sets its own title (an entry-level `texts.reportTitle` is not read); a rule of a kind
    // that posts no titled report (a before-roll option, an event rule other than rest.reported) has none.
    title: rule.texts?.reportTitle !== undefined || requiredRuleTexts(rule).includes('reportTitle')
      ? formatText(ruleText(rule, 'reportTitle'), vars) : '',
    lines: reported,
    // A run whose only record is its chat roll (no line of its own) posts no report: the chat roll is its record.
    ...!reported.length && operations.some(op => op.type === 'requestChatRoll') && { silent: true as const },
  };
}

/** "hp 3, stress 1" for an entity's stats. */
function statText(stats: JsonValue | undefined): string {
  return stats && typeof stats === 'object' && !Array.isArray(stats)
    ? Object.entries(stats).map(([key, value]) => sharedText('report.entity.stat', { stat: key, amount: String(value) }))
      .join(sharedJoin('report.entity.statJoin')) : '';
}

// Every generated report line is a texts.json template (`report.*`).
function operationLine(ctx: RuntimeContext, op: Operation, effectNames: Map<string, string>,
  prefix: (actor: string, line: string) => string, modeEffects: ReadonlySet<string>,
  entityName: (source: JsonValue | undefined, id: JsonValue | undefined) => string): string | undefined {
  const amount = number(op.amount) ?? 0;
  const total = (roll: JsonValue | undefined) => roll && typeof roll === 'object' && !Array.isArray(roll)
    && roll.roll && typeof roll.roll === 'object' && !Array.isArray(roll.roll) ? number(roll.roll.total) : undefined;
  switch (op.type) {
    case 'spend': case 'change': {
      const pool = poolOf(op.resource);
      if (!pool) return undefined;
      const who = (line: string) => prefix(pool.actor, line);
      const vars = { amount, resource: poolLabel(ctx, pool, amount) };
      if (op.type === 'spend') return who(sharedText('report.spend', vars));
      if (op.operation === 'set') return who(sharedText('report.set', { resource: poolLabel(ctx, pool), amount: number(op.after) ?? 0 }));
      if (!('track' in pool)) return who(sharedText(op.operation === 'gain' ? 'report.gain' : 'report.spend', vars));
      // The wording for the ownerless core tracks: scars are gained or healed, permanent HP slots are lost.
      if (pool.track === 'scars') return who(sharedPlural(op.operation === 'clear' ? 'report.scars.heal' : 'report.scars.gain', amount, { amount }));
      if (pool.track === 'permanentHp') return who(sharedPlural('report.permanentHp.lose', amount, { amount }));
      return who(sharedText(op.operation === 'clear' ? 'report.clear' : op.operation === 'gain' ? 'report.gain' : 'report.mark', vars));
    }
    case 'changeFear': {
      const before = number(op.before) ?? 0, after = number(op.after) ?? 0;
      return op.operation === 'set' ? sharedText('report.fear.set', { amount: after })
        : op.operation === 'gain' ? sharedText('report.fear.gain', { amount: after - before })
        : sharedText('report.fear.clear', { amount: before - after });
    }
    case 'applyEffect': {
      const effect = op.effect && typeof op.effect === 'object' && !Array.isArray(op.effect) ? op.effect : {};
      const name = typeof effect.name === 'string' ? effect.name : String(effect.key ?? '');
      if (typeof effect.key === 'string') effectNames.set(effect.key, name);
      if (typeof op.id === 'string') effectNames.set(`id:${op.id}`, name);
      if (typeof op.id === 'string' && modeEffects.has(op.id)) return undefined;
      return prefix(String(op.holder), sharedText(effect.kind === 'debuff' ? 'report.effect.afflicted' : 'report.effect.gained', { effect: name }));
    }
    case 'removeEffect':
      if (op.reason === 'replaced') return undefined;
      return prefix(String(op.holder), sharedText(op.reason === 'mode changed' ? 'report.effect.left' : 'report.effect.ended',
        { effect: effectNames.get(String(op.key)) ?? String(op.key) }));
    case 'setMode': return sharedText('report.mode.entered', { effect: effectNames.get(`id:${String(op.effect)}`) ?? String(op.mode) });
    // The summon line, and the generic entity changes.
    case 'summonEntities': {
      const count = number(op.count) ?? 0;
      return sharedText('report.summoned', { count, name: count === 1 ? String(op.name) : pluralName(String(op.name)), label: String(op.label) });
    }
    case 'createEntity': {
      const stats = statText(op.stats);
      return stats ? sharedText('report.entity.addedStats', { name: String(op.name), stats }) : sharedText('report.entity.added', { name: String(op.name) });
    }
    case 'updateEntity': {
      const stats = statText(op.stats);
      const name = entityName(op.source, op.id);
      return stats ? sharedText('report.entity.updatedStats', { name, stats }) : sharedText('report.entity.updated', { name });
    }
    case 'removeEntity': return sharedText('report.entity.removed', { name: entityName(op.source, op.id) });
    case 'roll': return typeof op.label === 'string' ? sharedText('report.roll', { label: op.label, result: total(op.roll) ?? 0 }) : undefined;
    case 'chatRoll': return sharedText('report.chatRoll', { label: String(op.label), result: total(op.roll) ?? 0 });
    case 'damageRoll': return typeof op.damageType === 'string'
      ? sharedText('report.damageRollTyped', { damageType: op.damageType, result: total(op.roll) ?? 0 })
      : sharedText('report.damageRoll', { result: total(op.roll) ?? 0 });
    case 'requestRoll': return undefined;
    case 'editDice':
      // An edit of the posted roll is rolled and reported by the host; only an edit of the rule's own roll has a total here.
      return op.from === 'event-roll' ? undefined : sharedText('report.editDice', { result: total(op.roll) ?? 0 });
    case 'dualityDice': return undefined;
    case 'rollOutcome': return sharedText(op.outcome === 'fear' ? 'report.rollOutcome.fear' : 'report.rollOutcome.hope');
    case 'rollModifier': {
      const parts = [number(op.value) ? signed(number(op.value)!) : '', diceText(op.dice) ?? ''].join('');
      return parts ? sharedText('report.rollModifier', { amount: parts }) : undefined;
    }
    case 'table': {
      const outer = op.roll && typeof op.roll === 'object' && !Array.isArray(op.roll) ? op.roll : undefined;
      const roll = outer?.roll && typeof outer.roll === 'object' && !Array.isArray(outer.roll) ? outer.roll : outer;
      const dice = roll && Array.isArray(roll.dice) ? roll.dice : [];
      const sides = dice.length && typeof dice[0] === 'object' && dice[0] !== null && !Array.isArray(dice[0])
        ? number(dice[0].sides) : undefined;
      const faces = dice.reduce<number>((sum, die) => sum + (die && typeof die === 'object' && !Array.isArray(die)
        ? number(die.face) ?? 0 : 0), 0);
      const result = total(op.roll) ?? 0;
      if (sides !== undefined) {
        const bonus = result - faces;
        return sharedText('report.tableDice', { dice: `${dice.length}d${sides}${bonus > 0 ? `+${bonus}` : bonus < 0 ? bonus : ''}`, result,
          text: String(op.text) });
      }
      return sharedText('report.table', { result, text: String(op.text) });
    }
    case 'report': return typeof op.text === 'string' ? op.text : undefined;
    // A GM countdown the host starts, and a permanent slot grant.
    case 'startCountdown': return sharedText('report.countdown', { name: String(op.name), amount: number(op.start) ?? 0 });
    // An item the host adds to the inventory.
    case 'gainItem': return sharedText('report.gainItem', { item: String(op.item) });
    // A card moved to the vault, or swapped with a vault card.
    case 'moveCard':
      return op.operation === 'swap' ? sharedText('report.card.swap', { card: String(op.card), take: String(op.take) })
        : sharedText(op.permanent ? 'report.card.vaultPermanent' : 'report.card.vault', { card: String(op.card) });
    // The character's ancestry replaced, keeping one of its features.
    case 'replaceAncestry': return sharedText('report.ancestry', { ancestry: String(op.ancestry), feature: String(op.feature) });
    // A rest report's die rerolled: the host, which knows the resting character and what the kept value
    // cleared, adds the report lines.
    case 'rerollRestDie': return undefined;
    // Invigoration's restore line.
    case 'restoreUse': return sharedText('report.restoreUse', { actor: String(op.actorName), name: String(op.name) });
    // The refreshUses line.
    case 'refreshUses': {
      const refreshed = number(op.refreshed) ?? 0;
      return sharedPlural('report.refreshUses', refreshed, { count: refreshed, through: String(op.through) });
    }
    case 'grant':
      if (op.lifetime !== 'permanent' || (op.stat !== 'hp' && op.stat !== 'stress')) return undefined;
      return sharedPlural(op.stat === 'hp' ? 'report.grantSlots.hp' : 'report.grantSlots.stress', amount, { amount });
    default: return undefined;
  }
}

/** One staged run of a commit request. */
export interface CommitRun {
  source: RuntimeSource;
  /** Rule ID that produced the result. */
  rule: string;
  label: string;
  event?: RuntimeEvent;
  /** Roll phase of a roll-triggered run. */
  phase?: 'before' | 'after';
  /** The workflow state the run started from. */
  before: WorkflowState;
  /** The completed result without `FOLDED_OPERATIONS`; these are the state changes to apply. */
  result: Completed;
  /**
   * Roll-pipeline operations the roll owner folds into the roll itself. Never state changes: a commit adapter
   * must not send them to the host. After-roll runs list the outcome and total changes their chat card shows.
   */
  folded: Operation[];
  /** Report of the whole run, folded operations included. */
  /** `silent`: the run's chat roll is its only record, so no report is posted. */
  report: { title: string; lines: string[]; silent?: true };
  /**
   * The roll in chat of an after-roll run, as the run saw it. A commit adapter sends it as the batch's `roll`: the host records the
   * rule's per-roll claims on it, even for a run without operations, and applies the run's posted-roll operations (see
   * `isPostedRollChange`) to it.
   */
  roll?: PostedRollRef;
}

/**
 * A roll in chat: its message identity, the faces (`rolls`) and total the run read, and for each `event.roll.dice` entry its
 * position among those faces (`dice`), which a commit adapter uses to address the dice an `editDice` of the event roll selected.
 */
export interface PostedRollRef { id: string | number; ts: number; rolls: number[]; total: number; dice: number[] }

/**
 * An after-roll operation that changes the roll in chat, which the host applies: a roll modifier, an outcome, a Duality
 * dice swap, bonus or reroll, or a dice edit of the event roll. A `repeat` is not one: the roll owner posts it as a new roll.
 * So is the `rollReward {instead}` of an alternative reward, which closes the roll's one reward claim (the host records it).
 */
export function isPostedRollChange(op: Operation): boolean {
  return op.type === 'rollModifier' || op.type === 'rollOutcome' || op.type === 'dualityDice' && op.operation !== 'repeat'
    || op.type === 'editDice' && op.from === 'event-roll' || op.type === 'rollReward' && op.instead === true;
}

/**
 * Staged, completed runs handed to the owner for committing together. Each run starts from the previous run's
 * staged state. The callback decides how to apply them and applies all or nothing.
 */
export interface CommitRequest {
  /** Workflow actor ID of the acting character. */
  actor: string;
  sources: readonly RuntimeSource[];
  /** What is being applied, for messages. */
  label: string;
  runs: CommitRun[];
  /**
   * The chat reports that record this request, in order (the sheet's "ACTION USED" cards). An adapter that records its
   * commit in the chat (the host batch) posts exactly these, atomically with the commit; an empty list posts nothing.
   * Undefined leaves the record to the adapter's default.
   */
  reports?: ActionReport[];
  /** After-roll options this request used on its roll in chat, which the host appends to that roll's `usedOptions`. */
  usedOptions?: UsedRollOption[];
  /**
   * What an earlier commit of the same interaction already applied (a requested roll's paid prefix and posted roll), so a
   * failure of this one reports that rather than "Nothing was applied".
   */
  partial?: string;
  /**
   * The roll this request pays for is already in chat (rolls are sent first, before their costs commit), so a failure
   * says the roll was sent but its automation costs could not be applied.
   */
  rollSent?: boolean;
  /**
   * The request claims a benefit of a chat report for its actor: the report's message and the claimed option (a claim
   * rule of another character's source). The host checks the claim and records it with the commit.
   */
  claim?: { message: { id: string | number; ts: number }; benefit: string };
}

/** One "ACTION USED" chat report: title and lines, posted for the acting character with an optional chat roll source. */
export interface ActionReport { title: string; lines: string[]; rollSource?: RollSource;
  /**
   * The rule's chat follow-up (`Rule.followUp`) and the source instance of the run that produced this report, which the
   * host resolves against that run and attaches to the posted report as `actionFollowUp`.
   */
  followUp?: { rule: string; source: string };
  /**
   * The rule that invites claims (`Rule.invite`) and the source instance of the run that produced this report: the host
   * resolves it against that run and attaches the claims to the posted report as its `actionBenefits`. `maxClaims` is the
   * run's value of an expression-valued `invite.maxClaims` (the run result's `inviteMaxClaims`).
   */
  invite?: { rule: string; source: string; maxClaims?: number } }

/** Applies staged results. Resolves true once applied; false when nothing was applied (the callback informs the user). */
export type SheetCommit = (request: CommitRequest) => Promise<boolean>;

/** A commit run of a completed result: folded operations move from the result to `folded`. */
export function commitRun(ctx: RuntimeContext, source: RuntimeSource, rule: Rule, result: Completed, labels: SurfaceLabels,
  options: { label?: string; event?: RuntimeEvent; phase?: 'before' | 'after'; roll?: PostedRollRef } = {}): CommitRun {
  // After a roll, changes of the posted roll are state changes the host applies; everything else of the pipeline is folded.
  const folded = (op: Operation) => FOLDED_OPERATIONS.has(op.type) && !(options.phase === 'after' && isPostedRollChange(op));
  return {
    source, rule: rule.id, label: options.label ?? ruleText(rule, 'label'),
    ...options.event && { event: options.event }, ...options.phase && { phase: options.phase },
    // Every after-roll run names its roll: the host records the rule's per-roll claims on it and applies its changes.
    ...options.phase === 'after' && options.roll && { roll: options.roll },
    before: ctx.state,
    result: { ...result, operations: result.operations.filter(op => !folded(op)) },
    folded: result.operations.filter(folded),
    report: actionReport(ctx, source, rule, result, labels),
  };
}

/**
 * The commit runs of a completed result (`commitRun`). A run with parts that ran as another source (the pool changes and
 * `entities.summoned` rules of a summon, `result.segments`) becomes one chained run per part, so the host checks each part's pool
 * and state writes as its own source's; the first run carries the whole run's report and the others none.
 */
export function commitRuns(ctx: RuntimeContext, sources: readonly RuntimeSource[], source: RuntimeSource, rule: Rule, result: Completed,
  labels: SurfaceLabels, options: { label?: string; event?: RuntimeEvent; phase?: 'before' | 'after'; roll?: PostedRollRef } = {}): CommitRun[] {
  const whole = commitRun(ctx, source, rule, result, labels, options);
  if (!result.segments) return [whole];
  const runs: CommitRun[] = [];
  let before = ctx.state;
  let start = 0;
  for (const segment of result.segments) {
    const part = result.operations.slice(start, start + segment.operations);
    start += segment.operations;
    const owner = segment.source === source.key ? source : sources.find(item => item.key === segment.source);
    if (!owner) throw new Error(`Automation source "${segment.source}" of this run is not available.`);
    runs.push({ ...whole, source: owner, before,
      result: { ...result, state: segment.state, operations: part.filter(op => !FOLDED_OPERATIONS.has(op.type)), segments: undefined },
      folded: part.filter(op => FOLDED_OPERATIONS.has(op.type)), report: runs.length ? { title: whole.report.title, lines: [] } : whole.report });
    before = segment.state;
  }
  return runs;
}

export type RunOutcome =
  | { status: 'applied'; request: CommitRequest }
  | { status: 'notApplied'; request: CommitRequest }
  | { status: 'cancelled' }
  | { status: 'skipped'; message: string }
  | { status: 'failed'; message: string }
  /** The run staged roll changes its owner cannot apply; nothing was committed. */
  | { status: 'blocked'; message: string };

/**
 * Runs one rule with the given interactions and hands a completed result to `commit`. Cancelling at
 * `presentation.confirm` or any prompt stages nothing; failures and skips come back as messages. `check`
 * may block a completed result before anything is committed. A result without state changes (only folded
 * roll operations, or nothing at all) is applied without calling `commit`.
 */
export async function runAndCommit(ctx: RuntimeContext, sources: readonly RuntimeSource[], source: RuntimeSource, rule: Rule,
  labels: SurfaceLabels, commit: SheetCommit, options: { event?: RuntimeEvent; phase?: 'before' | 'after'; roll?: PostedRollRef;
    confirm?: (text: string) => Promise<boolean>; check?: (result: Completed) => string | undefined;
    /** The request's chat reports (`CommitRequest.reports`), derived from its run. */
    reports?: (run: CommitRun) => ActionReport[];
    /** The options the run used on its roll in chat (`CommitRequest.usedOptions`), derived from its run. */
    used?: (run: CommitRun) => UsedRollOption[] } = {}): Promise<RunOutcome> {
  const label = ruleText(rule, 'label');
  const blockerBefore = await ruleBlocker(ctx, source, rule, options.event);
  if (blockerBefore) return { status: 'blocked', message: blockerBefore };
  const confirm = async () => !rule.presentation?.confirm || !options.confirm
    || await options.confirm(formatText(rule.presentation.confirm, textVars(source, rule, labels)));
  const first = rule.steps.find(step => step.type !== 'require');
  const amountFirst = first?.type === 'requestAmount' && !first.inline;
  if (!amountFirst && !await confirm()) return { status: 'cancelled' };
  let confirmed = !amountFirst;
  const interactions = amountFirst ? { ...ctx.interactions, requestAmount: async (request: import('../../automation/runtime').AmountRequest) => {
    const answer = await ctx.interactions?.requestAmount?.(request) ?? CANCELLED;
    if (answer === CANCELLED || confirmed || !Number.isInteger(answer) || answer < request.min || answer > request.max) return answer;
    confirmed = await confirm();
    return confirmed ? answer : CANCELLED;
  } } : ctx.interactions;
  const result = await runRule({ ...ctx, interactions }, source, rule.id, options.event);
  if (result.status === 'cancelled') return { status: 'cancelled' };
  if (result.status === 'skipped') return { status: 'skipped', message: sharedText('notice.notAvailableNow', { label }) };
  if (result.status === 'failed')
    return { status: 'failed', message: sharedText('notice.couldNotUse', { label, error: result.diagnostics[0]?.message ?? 'unknown error' }) };
  const blocker = options.check?.(result);
  if (blocker) return { status: 'blocked', message: blocker };
  const runs = commitRuns(ctx, sources, source, rule, result, labels, { event: options.event, phase: options.phase, roll: options.roll });
  const used = options.used?.(runs[0]) ?? [];
  const request: CommitRequest = { actor: ctx.actor, sources, label, runs,
    ...options.reports && { reports: options.reports(runs[0]) }, ...used.length && { usedOptions: used } };
  if (!needsCommit(request)) return { status: 'applied', request };
  return await commit(request) ? { status: 'applied', request } : { status: 'notApplied', request };
}

/**
 * True when a request has state changes to apply, or an after-roll run whose per-roll claim the host must record; before-roll
 * runs that only fold into a roll need no commit.
 */
export function needsCommit(request: CommitRequest): boolean {
  // A claim is recorded by the host, and an invitation attached by it, even when the run changed nothing.
  return request.runs.some(run => run.result.operations.length > 0 || run.roll !== undefined) || request.claim !== undefined
    || !!request.reports?.some(report => report.invite !== undefined);
}

/** Roll contributions of before-roll operations: one per `rollModifier`, labelled options. */
export function rollModifierParts(view: Pick<RollRuleView, 'source' | 'rule'>, operations: readonly Operation[], labels: SurfaceLabels):
  { label: string; expression: string; notes?: { label: string; impact: string }[] }[] {
  return operations.flatMap(op => {
    if (op.type !== 'rollModifier') return [];
    // Only a rule that adds a modifier has (and needs) its texts.applied.
    const label = ruleAppliedLabel(view, labels);
    const value = number(op.value);
    const dice = diceText(op.dice);
    return [{ label, expression: `${value ?? 0}${dice ?? ''}`, ...diceResourceNotes(op.diceResource) }];
  });
}

/**
 * The "Dice resource" note naming the pool a contribution's dice belong to (`rollModifier.diceResource`). The host keeps
 * it on the breakdown entry, where after-roll rules read it as `event.roll.dice[].resource` and the host's readers find it too.
 * A machine marker (protocol, also matched by the host's WarriorAutomation), not a configurable text.
 */
export const DICE_RESOURCE_NOTE = 'Dice resource';
export function diceResourceNotes(pool: JsonValue | undefined): { notes?: { label: string; impact: string }[] } {
  return typeof pool === 'string' && pool ? { notes: [{ label: DICE_RESOURCE_NOTE, impact: pool }] } : {};
}

/** Label of a selected roll rule's contributions: its `texts.applied` (required on rules that add a modifier or outgoing damage). */
export function ruleAppliedLabel(view: Pick<RollRuleView, 'source' | 'rule'>, labels: SurfaceLabels): string {
  return formatText(ruleText(view.rule, 'applied'), textVars(view.source, view.rule, labels));
}

/** Concrete modifier values from a completed run, for the roll owner's combined expression. */
export function rollModifierValues(operations: readonly Operation[]): { value: number; dice: string[] } {
  const result = { value: 0, dice: [] as string[] };
  for (const op of operations) {
    if (op.type !== 'rollModifier') continue;
    result.value += number(op.value) ?? 0;
    const dice = diceText(op.dice);
    if (dice) result.dice.push(dice.replace(/^\+/, ''));
  }
  return result;
}

/** Before-roll changes of a roll other than its modifiers, folded from every selected option. */
export interface BeforeRollFold {
  /** Difficulty of a Duality roll; the last option that sets one wins. */
  difficulty?: number;
  /** Labels of the options that ignore disadvantage. */
  ignoreDisadvantage: string[];
  /** Largest advantage or disadvantage die size set by an option. */
  advantageDie?: AdvantageDie;
  disadvantageDie?: AdvantageDie;
  /** The trait the roll uses instead of its own (`rollTrait`); the first selected option that sets one wins. */
  trait?: string;
  /** Duality dice replaced by a d20. */
  hopeD20: boolean;
  fearD20: boolean;
  /**
   * Helpers' advantage dice (`dualityDice helperDie`), by the source that gave each. The roll owner rolls them beside the
   * roller's own advantage die and the host keeps only the highest (`RollRequest.advantagePool`).
   */
  helperDice: { size: AdvantageDie; source: string }[];
}

/** One option's `outgoingDamage` step: what the roll owner applies to its damage roll, or carries from an attack to its damage. */
export interface OutgoingDamageSetting {
  label: string;
  proficiency?: number;
  damageDie?: number;
  multiplier?: 2;
  /** With `multiplier`, the breakdown label of the doubling entry (`texts.doubled`). */
  doubled?: string;
  /** With `combo`, the breakdown label of the Combo Dice (`texts.combo`). */
  comboLabel?: string;
  magic?: boolean;
  /** The option lets the player maximize one damage die. */
  maximizeDie?: boolean;
  /** With `maximizeDie`, the label of the maximized die's breakdown note (the option's shown name, `texts.name`). */
  maximizeLabel?: string;
  /** The option starts a Combo Strike: a weapon damage roll carries the Combo die. */
  combo?: boolean;
  /** The option doubles matching damage dice: a damage roll carries `damageRules.matchingDice`. */
  matchingDice?: boolean;
  /** `proficiency` applies only while the damage roll is a critical hit ; the roll owner filters it. */
  critical?: boolean;
  /** The option rerolls damage dice below a value its staged run evaluates (`RollStage.rerollBelow`). */
  rerollBelow?: boolean;
  /** Index of the damage die the roll dialog's control selected (set by the roll owner, not by the rule). */
  maximize?: number;
  /** The option's source instance key and rule ID (set by the roll owner), which the host reads the setting from. */
  source?: string;
  rule?: string;
  /** 0 scales the damage by the unfloored Proficiency (never below 0) instead of the sheet's floor of 1. */
  minimumProficiency?: 0;
  /**
   * The option's `option:` roll tag when a rule of its source reads it (`optionTag`), set by the roll owner. A weapon
   * damage roll carries it in its tags and, for a Proficiency option, on the weapon dice it scales (`event.roll.dice[].option`).
   */
  tag?: string;
}

export const emptyBeforeRollFold = (): BeforeRollFold => ({ ignoreDisadvantage: [], hopeD20: false, fearD20: false, helperDice: [] });

/** The `outgoingDamage` settings of a rule's steps (they are constants, so previews and staged runs agree). */
/** `label` is read only for a rule with an outgoing damage step. */
export function outgoingDamageSettings(rule: Rule, label: string | (() => string)): OutgoingDamageSetting | undefined {
  const step = rule.steps.find((item): item is Extract<Step, { type: 'outgoingDamage' }> => item.type === 'outgoingDamage');
  return step && { label: typeof label === 'function' ? label() : label, ...step.proficiency !== undefined && { proficiency: step.proficiency },
    ...step.damageDie !== undefined && { damageDie: step.damageDie }, ...step.multiplier !== undefined && { multiplier: step.multiplier },
    // The breakdown labels of the doubling entry and of the Combo Dice (required texts of such a rule).
    ...step.multiplier === 2 && { doubled: ruleText(rule, 'doubled') }, ...step.combo === true && { comboLabel: ruleText(rule, 'combo') },
    ...step.magic !== undefined && { magic: step.magic }, ...step.maximizeDie !== undefined && { maximizeDie: step.maximizeDie },
    ...step.maximizeDie === true && { maximizeLabel: ruleText(rule, 'name') },
    ...step.combo !== undefined && { combo: step.combo }, ...step.matchingDice !== undefined && { matchingDice: step.matchingDice },
    ...step.critical !== undefined && { critical: step.critical },
    ...step.minimumProficiency !== undefined && { minimumProficiency: step.minimumProficiency },
    ...step.rerollBelow !== undefined && { rerollBelow: true } };
}

const cannotApply = (label: string, what: string) =>
  `${label} changes this roll in a way the roll dialog cannot apply yet (${what}). The roll was not sent.`;
const cannotChange = (label: string, what: string) =>
  `${label} changes this roll in a way its chat card cannot show yet (${what}). Nothing was applied.`;
export const adjustDamageBlocker = (label: string) =>
  `${label} adjusts damage, which belongs to the damage pipeline and is not available yet. Nothing was applied.`;

function foldDuality(fold: BeforeRollFold, op: Operation, label: string): string | undefined {
  const size = number(op.size);
  switch (op.operation) {
    // The dialog's advantage control stays authoritative; option rows only suggest a setting.
    case 'advantage': case 'disadvantage': return undefined;
    case 'ignoreDisadvantage': fold.ignoreDisadvantage.push(label); return undefined;
    case 'advantageDie': case 'disadvantageDie': {
      if (!isAdvantageDie(size))
        return cannotApply(label, `d${size} ${op.operation === 'advantageDie' ? 'advantage' : 'disadvantage'} die`);
      if (size > (fold[op.operation] ?? 0)) fold[op.operation] = size;
      return undefined;
    }
    case 'helperDie':
      if (!isAdvantageDie(size)) return cannotApply(label, `d${size} helper die`);
      fold.helperDice.push({ size, source: String(op.source) });
      return undefined;
    case 'replaceDie':
      if (size === 12) return undefined;
      if (size !== 20) return cannotApply(label, `d${size} ${op.die === 'fear' ? 'Fear' : 'Hope'} die`);
      if (op.die === 'fear') fold.fearD20 = true; else fold.hopeD20 = true;
      return undefined;
    default: return cannotApply(label, `Duality dice: ${String(op.operation)}`);
  }
}

/**
 * Folds one option's before-roll operations into `fold`. Roll modifiers are folded through `rollModifierParts`;
 * Duality-only changes are no-ops on other rolls. Returns why the roll cannot be sent when an operation
 * cannot be applied by the roll dialog.
 */
export function foldBeforeRoll(fold: BeforeRollFold, operations: readonly Operation[], label: string, duality: boolean): string | undefined {
  for (const op of operations) {
    let problem: string | undefined;
    switch (op.type) {
      case 'rollDifficulty': if (duality && typeof op.value === 'number') fold.difficulty = op.value; break;
      case 'rollTrait': if (typeof op.trait === 'string') fold.trait ??= op.trait; break;
      case 'dualityDice': if (duality) problem = foldDuality(fold, op, label); break;
      // The roll owner reads these from the selected rows (`RollPanel.outgoing`); the staged run only has to accept them.
      case 'outgoingDamage': break;
      case 'adjustDamage': case 'damageGate': problem = adjustDamageBlocker(label); break;
      case 'rollOutcome': problem = cannotApply(label, 'outcome before the roll'); break;
      case 'damageRules': problem = cannotApply(label, 'damage dice rules outside a passive rule'); break;
    }
    if (problem) return problem;
  }
  return undefined;
}

/**
 * Advantage suggestion of roll rules; the roll dialog's advantage control stays authoritative. `helpers` counts the helper
 * dice among the advantage votes: they make the roll an advantage roll but are not the roller's own advantage die.
 */
export interface RollVotes { balance: number; advantageDie?: AdvantageDie; disadvantageDie?: AdvantageDie; helpers?: number }

/** Advantage suggestions of rules' steps: +1 per advantage, -1 per disadvantage, and the largest literal die sizes. */
export function rollVotes(rules: readonly Rule[]): RollVotes {
  let balance = 0;
  let helpers = 0;
  let advantageDie: AdvantageDie | undefined;
  let disadvantageDie: AdvantageDie | undefined;
  for (const rule of rules)
    for (const step of walkSteps(rule.steps)) {
      if (step.type !== 'dualityDice') continue;
      if (step.operation === 'advantage') balance++;
      else if (step.operation === 'helperDie') { balance++; helpers++; }
      else if (step.operation === 'disadvantage') balance--;
      else if (step.operation === 'advantageDie' && isAdvantageDie(step.size) && step.size > (advantageDie ?? 0)) advantageDie = step.size;
      else if (step.operation === 'disadvantageDie' && isAdvantageDie(step.size) && step.size > (disadvantageDie ?? 0)) disadvantageDie = step.size;
    }
  return { balance, ...advantageDie && { advantageDie }, ...disadvantageDie && { disadvantageDie }, ...helpers && { helpers } };
}

/**
 * Damage dice rules (`damageRules`) of active passive rules as extra damage pools for a damage roll, labelled
 * with the step's required `label`. Rules of a weapon source apply only to rolls with that weapon
 * (`weapon` is the rolled weapon's source key). Other `damageRules` operations are blocked by `foldBeforeRoll`.
 */
const DAMAGE_POOL_FIELDS = ['extraDice', 'dropLowest', 'maximumOnes', 'proficiencyOnly', 'onesAs', 'onesBonus', 'explode'] as const;

/**
 * True when an active passive `damageRules` step offers the physical/magic damage type choice (`typeChoice`): a
 * weapon's own rules only for that weapon's damage (`weapon` is its source key), any other source's for every weapon.
 */
export async function passiveDamageTypeChoice(ctx: RuntimeContext, sources: readonly RuntimeSource[], weapon?: string): Promise<boolean> {
  const { operations } = await collectPassive(ctx, sources.filter(source => source.kind !== 'weapon' || source.key === weapon));
  return operations.some(op => op.type === 'damageRules' && op.typeChoice === true);
}

export async function passiveDamagePools(ctx: RuntimeContext, sources: readonly RuntimeSource[], weapon?: string):
  Promise<{ source: RuntimeSource; pool: ExtraDamagePool }[]> {
  const { operations } = await collectPassive(ctx, sources.filter(source => source.kind !== 'weapon' || source.key === weapon));
  return operations.flatMap(op => {
    const source = op.type === 'damageRules' ? sources.find(item => item.key === op.source) : undefined;
    if (!source) return [];
    // Damage rules that only offer the damage type choice (`typeChoice`, see passiveDamageTypeChoice) add no pool.
    if (DAMAGE_POOL_FIELDS.every(field => op[field] === undefined)) return [];
    const onesAs = number(op.onesAs), onesBonus = number(op.onesBonus);
    return [{ source, pool: {
      extraDice: number(op.extraDice) ?? 0, dropLowest: number(op.dropLowest) ?? 0,
      ...op.maximumOnes === true && { maximumOnes: true }, ...op.proficiencyOnly === true && { proficiencyOnly: true },
      ...onesAs && { onesAs }, ...onesBonus && { onesBonus },
      ...(op.explode === 'once' || op.explode === 'repeat') && { explode: op.explode },
      // The step's required breakdown label (no fallback to the source's name), a template with `{source}`.
      label: formatText(String(op.label), { source: source.name }),
    } }];
  });
}

/** After-roll changes of a finished roll, as its roller's chat card shows them. */
export interface AfterRollFold {
  /** The event roll after its last `editDice`, if any. */
  edited?: RollData;
  /** Sum of flat after-roll modifiers. */
  bonus: number;
  outcome?: 'hope' | 'fear';
}

/**
 * Folds an after-roll run's operations. Dice edits of the event roll are folded (the last one wins); edits of
 * rolls the rule made itself stay ordinary operations. Returns a blocker for changes the chat card cannot show.
 */
export function foldAfterRoll(operations: readonly Operation[], label: string): { fold: AfterRollFold } | { blocker: string } {
  const fold: AfterRollFold = { bonus: 0 };
  for (const op of operations)
    switch (op.type) {
      case 'rollModifier':
        if (op.dice !== undefined) return { blocker: cannotChange(label, 'dice added after the roll') };
        fold.bonus += number(op.value) ?? 0;
        break;
      case 'rollOutcome': fold.outcome = op.outcome === 'fear' ? 'fear' : 'hope'; break;
      case 'editDice': {
        const roll = op.roll && typeof op.roll === 'object' && !Array.isArray(op.roll) ? op.roll.roll : undefined;
        if (op.from === 'event-roll' && roll && typeof roll === 'object') fold.edited = roll as unknown as RollData;
        break;
      }
      case 'dualityDice': return { blocker: cannotChange(label, `Duality dice: ${String(op.operation)}`) };
      case 'adjustDamage': case 'damageGate': return { blocker: adjustDamageBlocker(label) };
      case 'rollDifficulty': case 'damageRules': return { blocker: cannotChange(label, op.type) };
    }
  return { fold };
}

const POSTED_CHANGE = new Map([['rollDifficulty', 'difficulty'], ['damageRules', 'damage dice rules']]);

/**
 * Why an after-roll run of a roll already in chat cannot be applied. The host applies roll modifiers, outcomes, Duality
 * dice changes and dice edits of the posted roll (`isPostedRollChange`); a difficulty or damage dice rules after the roll,
 * and damage adjustment outside `damage.before`, have no host path. Edits of rolls the rule made itself are ordinary operations.
 */
export function postedRollChange(operations: readonly Operation[], label: string): string | undefined {
  for (const op of operations) {
    if (op.type === 'adjustDamage' || op.type === 'damageGate') return adjustDamageBlocker(label);
    const what = POSTED_CHANGE.get(op.type);
    if (what) return `${label} changes a roll that is already in chat (${what}), which the host cannot apply. Nothing was applied.`;
  }
  return undefined;
}

/** A finished roll with an after-roll fold applied: edited dice, then flat modifiers, then the outcome. */
export function applyAfterRoll(roll: RollData, fold: AfterRollFold): RollData {
  const base = fold.edited ?? roll;
  const total = base.total + fold.bonus;
  const outcome = roll.hasDuality && fold.outcome ? fold.outcome : base.outcome;
  return { ...base, tags: [...base.tags], dice: base.dice.map(die => ({ ...die })), total, outcome,
    success: base.successKnown && (base.critical || total >= base.difficulty) };
}
