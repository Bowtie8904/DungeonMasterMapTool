// Task RD1: automation v2 rest choices and downtime actions in the rest dialog. The rest resolution stays code-owned (rest.ts): it
// reads each rule's `restConfig` as a declaration and runs the rule's steps on the rest's copy of the sheet at the point of the rest its
// event (or downtime timing) names, as v1's `resolveRestOnSheet` runs a v1 rest benefit or downtime action there. The whole rest is
// then saved like any v1 rest (or committed through the host's rest request). Contract: "Rest and downtime actions (RD1)" in
// docs/AUTOMATION_V2_SCHEMA.md.

import type { CharacterSheet } from './data';
import { randomId } from '../random-id';
import { armorOverflowHope, syncEffectDependencies, type DiceRoll, type RestKind } from './engine';
import { hpHealingFloor } from './death';
import { formatText, applyReportLines, noUsesLeftText, notEnoughTrackText, trackCountText, trackNoun } from './texts';
import { sharedJoin, sharedPlural, sharedText } from './text-catalog';
import { hasUnassignedV2Row, syncAutomationState, type SourceState } from './automation-state';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import { ruleText } from '../automation-v2/required-texts';
import { counterUses, fillBoundTexts, plainRoll, poolDeclarations, poolDefinitionByKey, resolvePool, resourceCapacity, ruleBindings, ruleChoice, ruleCondition, ruleReport,
  ruleValue, type Operation, type RuntimeContext, type RuntimeSource } from '../automation-v2/runtime';
import type { ActorSnapshot, JsonValue, RuntimeValue } from '../automation-v2/evaluate';
import type { CompendiumEntry } from './compendium';
import { replaceAncestry } from './rules';
import { REFRESH_PERIODS, REST_EVENTS, type Dice, type Expression, type NumberValue, type ResourceRef, type Rule, type Step } from '../automation-v2/schema';

/** The character as the rest started (after the previous rest's locks were released): `event.rest.start`. */
export interface RestStart { hp: number; stress: number; armor: number; hope: number }
export type RestEvent = (typeof REST_EVENTS)[number];
export type RestConfig = Extract<Step, { type: 'restConfig' }>;

/** A v2 rule the rest reads: its active source, the rule and its `restConfig` (the first top-level one). */
export interface V2RestRule { source: RuntimeSource; rule: Rule; config: RestConfig; label: string }

export const restStart = (c: CharacterSheet): RestStart => ({ hp: c.hp.on, stress: c.stress.on, armor: c.armorTrack.on, hope: c.hope.on });

/** The key a move or choice ID names its source by: the source's legacy key (`item:<name>`, ...) when it has one, as v1's IDs do. */
export const restSourceKey = (source: RuntimeSource): string => source.legacyKey ?? source.key;

const configOf = (rule: Rule): RestConfig => (rule.steps.find(step => step?.type === 'restConfig') as RestConfig | undefined) ?? { type: 'restConfig' };

function activeSources(c: CharacterSheet): RuntimeSource[] {
  // A sheet not normalized yet (no instance IDs) is read through a synced copy: IDs are allocated from the sheet alone, so the rest's
  // own synced copy names the same sources.
  if (hasUnassignedV2Row(c)) {
    const copy = structuredClone(c);
    syncAutomationState(copy);
    c = copy;
  }
  // v1's rest reads its sources in this order (rest.ts `sources`): features, heritage, effects, cards, items, weapons, armor.
  return sheetSources(c).sources.filter(source => !source.inactive)
    .map((source, index) => ({ source, index })).sort((a, b) => rank(a.source) - rank(b.source) || a.index - b.index).map(({ source }) => source);
}

const RANKS: Record<string, number> = { feature: 0, effectFeature: 0, heritage: 1, effect: 2, card: 3, spell: 3, borrowed: 3, item: 4, weapon: 5, armor: 6 };
const rank = (source: RuntimeSource) => RANKS[source.kind] ?? 7;

/** A label like v1's rest labels: `<source>: <texts.button>` (a rest choice's button is required, task TX2b). */
function label(source: RuntimeSource, rule: Rule): string {
  return `${source.name}: ${formatText(ruleText(rule, 'button'), { source: source.name, label: ruleText(rule, 'label') })}`;
}

/** Passive `restConfig` declarations of the active sources (v1 `Automation.rest.extraMoves`/`longMovesInShort`). */
export function v2RestPassives(c: CharacterSheet): Array<{ source: RuntimeSource; config: RestConfig }> {
  return activeSources(c).flatMap(source => source.automation.rules
    .filter(rule => rule.trigger.type === 'passive' && rule.condition === undefined)
    .flatMap(rule => rule.steps.filter((step): step is RestConfig => step?.type === 'restConfig').map(config => ({ source, config }))));
}

/** The rest choices of the sheet: rules on a rest event of the active sources, offered in a rest of `kind`. */
export function v2RestChoices(c: CharacterSheet, kind: RestKind, roll?: DiceRoll): V2RestRule[] {
  const start = restStart(c);
  return activeSources(c).flatMap(source => source.automation.rules
    .filter(rule => rule.trigger.type === 'event' && (REST_EVENTS as readonly string[]).includes(rule.trigger.event))
    .map(rule => ({ source, rule, config: configOf(rule), label: label(source, rule) }))
    // v1 offers a benefit of the rest it names whose costs, uses and requirements are met (its condition is read as it applies).
    .filter(choice => (!choice.config.rest || choice.config.rest === kind)
      && !v2RestBlocker(c, choice, { rest: { kind, start, ...choice.rule.trigger.type === 'event' && choice.rule.trigger.event === 'rest.move' && { move: '', ally: false } } }, roll)));
}

/** The downtime actions of the sheet offered as moves of a rest of `kind` (v1 `downtimeActions`): `additional` ones get their own slot. */
export function v2DowntimeActions(c: CharacterSheet, kind: RestKind, additional = false): V2RestRule[] {
  const sources = activeSources(c);
  const ctx = sheetContext(c, { sources });
  return sources.flatMap(source => source.automation.rules
    .filter(rule => rule.trigger.type === 'action' && rule.trigger.timing === 'downtime')
    .map(rule => ({ source, rule, config: configOf(rule), label: label(source, rule) }))
    .filter(move => !!move.config.additional === additional && (!move.config.rest || move.config.rest === kind)
      && ruleCondition(ctx, move.source, move.rule).ok && (ruleCondition(ctx, move.source, move.rule) as { value: boolean }).value
      && !v2RestBlocker(c, move, undefined)));
}

/** Finds the v2 rule a rest move or choice ID names (`<source key>|<rule ID>`), on the sheet as it is now. */
export function v2RestRule(c: CharacterSheet, id: string): V2RestRule | undefined {
  const bar = id.lastIndexOf('|');
  const key = id.slice(0, bar);
  const ruleId = id.slice(bar + 1);
  for (const source of activeSources(c)) {
    if (restSourceKey(source) !== key) continue;
    const rule = source.automation.rules.find(item => item.id === ruleId);
    if (rule) return { source, rule, config: configOf(rule), label: label(source, rule) };
  }
  return undefined;
}

/** The move or choice ID of a rest rule. */
export const v2RestId = (entry: V2RestRule): string => `${restSourceKey(entry.source)}|${entry.rule.id}`;

class Blocked extends Error {}
/** Thrown by a listing check at the first `choose` step: what the player has not chosen yet cannot block the move. */
class Unanswered extends Error {}

/** The answers of the rest dialog to the `choose` steps of a downtime move, by the step's `as`: the chosen option IDs. */
export type RestAnswers = Record<string, string[]>;

/**
 * Task J5: a question of a downtime action, one of its top-level `choose` steps with its options (those whose condition holds) and
 * bounds evaluated on the sheet and the answers to the earlier questions (`results`, as the step would read them).
 */
export interface RestQuestion { as: string; prompt: string; options: Array<{ id: string; label: string }>; min: number; max: number }

/** Reads one `choose` step of a rest rule: its available options and its bounds (the most it allows is the options there are). */
function restQuestion(ctx: RuntimeContext, source: RuntimeSource, rule: Rule, step: Extract<Step, { type: 'choose' }>, at: string,
  event: Record<string, unknown> | undefined, results: Readonly<Record<string, RuntimeValue>>): RestQuestion {
  if (step.inline) throw new Error(`${source.name}: the rest asks no inline choice (${step.prompt})`);
  // Task I6: read as the runtime reads a choice (explicit or data-driven options, `optionsFrom`, with the answers before it), so a
  // question whose options depend on an earlier answer (an ancestry's features) lists them; fewer options than `min` are kept
  // for the rest to report, as before.
  const result = ruleChoice(ctx, source, rule, step, at, event, results, undefined, false);
  if (!result.ok) throw new Error(`${source.name}: ${result.diagnostic.message}`);
  const { options, min, max } = (result as { value: { options: RestQuestion['options']; min: number; max: number } }).value;
  return { as: step.as, prompt: step.prompt, options, min, max };
}

/**
 * Task J5: the questions of a v2 downtime move for the rest dialog: its top-level `choose` steps in order, each read with the answers
 * to the ones before it. Nothing else of the rule runs. A question another step's answer made impossible is reported by the rest.
 */
export function v2RestQuestions(c: CharacterSheet, entry: V2RestRule, answers: RestAnswers = {}, ancestries?: CompendiumEntry[]): RestQuestion[] {
  if (!entry.rule.steps.some(step => step?.type === 'choose')) return [];
  const copy = structuredClone(c);
  syncAutomationState(copy);
  const { sources } = sheetSources(copy);
  const source = sources.find(item => item.key === entry.source.key) ?? entry.source;
  const ctx = sheetContext(copy, { sources, ...ancestries && { ancestries } });
  const index = entry.source.automation.rules.indexOf(entry.rule);
  const results: Record<string, RuntimeValue> = {};
  const out: RestQuestion[] = [];
  entry.rule.steps.forEach((step, i) => {
    if (step?.type !== 'choose') return;
    const question = restQuestion(ctx, source, entry.rule, step, `${index < 0 ? '' : `/rules/${index}`}/steps/${i}`, undefined, results);
    out.push(question);
    results[step.as] = Object.freeze((answers[step.as] ?? []).filter(id => question.options.some(option => option.id === id)));
  });
  return out;
}

/** Why the rule cannot be used now (a requirement, cost or use it cannot meet), read on a copy of the sheet; null when it can. */
export function v2RestBlocker(c: CharacterSheet, entry: V2RestRule, event: Record<string, unknown> | undefined, roll: DiceRoll = () => 1): string | null {
  const copy = structuredClone(c);
  try {
    runSteps(copy, entry, event, roll, { skipCondition: true, listing: true });
    return null;
  } catch (error) {
    if (error instanceof Blocked) return error.message;
    return null;
  }
}

/** Whether a rest choice's condition holds now (a condition that cannot be evaluated fails visibly). */
export function v2ConditionHolds(c: CharacterSheet, entry: V2RestRule, event: Record<string, unknown>): boolean {
  const { sources } = sheetSources(c);
  const source = sources.find(item => item.key === entry.source.key) ?? entry.source;
  const result = ruleCondition(sheetContext(c, { sources }), source, entry.rule, event);
  if (!result.ok) throw new Error(`${entry.source.name}: ${result.diagnostic.message}`);
  return result.value;
}

/**
 * Task Z2: the operations a rest rule's run staged on other characters (a `change` of a core track or an `applyEffect` with a
 * `target`, as the runtime emits them), with the rule and its source. The rest request carries them; the host applies them to the
 * other characters' saved sheets in the rest's transaction (`OnlineSessionServer.resolveBoneValorRest`, through `AutomationBatch`),
 * refusing a change staged from a stale copy (409).
 */
export interface RestAllyRun { source: string; kind: string; name: string; rule: string; label: string; operations: Operation[] }

/** Task Z2: the other characters a rest rule may act on (host-linked copies, `V2SheetOptions.actors`) and its target answer. */
export interface RestTargets {
  /** The other characters' snapshots by actor ID (the resting character is not among them). */
  actors?: Readonly<Record<string, ActorSnapshot>>;
  /** The characters the dialog chose for the rule's prompted `selectTargets` step. */
  targets?: readonly string[];
  /** Where the run's operations on other characters are recorded. */
  allyRuns?: RestAllyRun[];
}

/**
 * Task Z2: the prompted `selectTargets` step of a rest choice (a top-level step without `all`), which the rest dialog asks before the
 * rest (at most one per rule), with its candidates among the other characters and its bounds; undefined when it has none.
 */
export function v2RestTargetQuestion(c: CharacterSheet, entry: V2RestRule, actors: Readonly<Record<string, ActorSnapshot>> = {}):
  { prompt: string; candidates: Array<{ id: string; name: string }>; min: number; max: number } | undefined {
  const step = entry.rule.steps.find((item): item is Extract<Step, { type: 'selectTargets' }> => item?.type === 'selectTargets' && !item.all);
  if (!step) return undefined;
  const { sources } = sheetSources(c);
  const ctx = sheetContext(c, { sources });
  const source = sources.find(item => item.key === entry.source.key) ?? entry.source;
  const bound = (value: NumberValue, at: string): number => {
    if (typeof value === 'number') return value;
    const result = ruleValue(ctx, source, entry.rule, value, at, 'number');
    if (!result.ok) throw new Error(`${entry.source.name}: ${result.diagnostic.message}`);
    return result.value as number;
  };
  const candidates = restCandidates(step, actors).map(actor => ({ id: actor.id, name: actor.name }));
  return { prompt: step.prompt, candidates, min: bound(step.min, 'min'), max: Math.min(bound(step.max, 'max'), candidates.length) };
}

/** Task Z2: the other characters a rest's `selectTargets` step offers (the runtime's candidates, without the resting character). */
function restCandidates(step: Extract<Step, { type: 'selectTargets' }>, actors: Readonly<Record<string, ActorSnapshot>>): ActorSnapshot[] {
  return Object.values(actors).filter(actor => !(actor.sheetless && step.from !== 'anyActor')
    && !(step.from === 'connectedParty' && actor.connected !== true));
}

/**
 * Runs a v2 rest rule's steps on the sheet (the rest's copy) and returns its rest report line, as v1's `runAction` reports a rest
 * benefit or downtime action (`<source>: <label>: <what it did>`), or null when its condition (a rest choice's v1 `condition`) skips
 * it. Throws an Error naming the source when the rule is blocked or uses a step the rest cannot apply.
 */
export function runV2RestRule(c: CharacterSheet, entry: V2RestRule, event: Record<string, unknown> | undefined, roll: DiceRoll,
  options: { skipCondition: boolean; quiet?: boolean; answers?: RestAnswers; ancestries?: CompendiumEntry[] } & RestTargets = { skipCondition: false }): string | null {
  try {
    const log = runSteps(c, entry, event, roll, options);
    if (log === null) return null;
    const { lines, leadingCost, operations } = log;
    if (operations.length) {
      if (!options.allyRuns) throw new Error(`${entry.source.name}: this rest cannot change other characters here`);
      options.allyRuns.push({ source: entry.source.key, kind: entry.source.kind, name: entry.source.name, rule: entry.rule.id,
        label: ruleText(entry.rule, 'label'), operations });
    }
    // Task RD2: v1 reports a move benefit only when it has steps or a cost; a rule that reported nothing (a bonus or an item alone) is quiet.
    if (options.quiet && !lines.length) return null;
    // v1 titles a rest move's line by its source and label (its switch or move shows the button text instead).
    const title = sharedText('rest.ruleTitle', { source: entry.source.name, label: ruleText(entry.rule, 'label') });
    const reported = applyReportLines(entry.rule.texts, lines, { actor: c.name, source: title, label: ruleText(entry.rule, 'label') }, leadingCost);
    return sharedText('rest.ruleLine', { title, lines: reported.join(sharedJoin('rest.lineJoin')) || sharedText('report.used') });
  } catch (error) {
    if (error instanceof Blocked) throw new Error(`${entry.source.name}: ${error.message}`);
    throw error;
  }
}


/** The rest's dice text of a v2 dice spec, rolled through the rest's roller (so its rest dice and reroll apply). */
function diceText(count: number, sides: number, bonus: number): string {
  return `${count}d${sides}${bonus ? `+${bonus}` : ''}`;
}

function runSteps(c: CharacterSheet, entry: V2RestRule, event: Record<string, unknown> | undefined, roll: DiceRoll,
  options: { skipCondition: boolean; answers?: RestAnswers; listing?: boolean; ancestries?: CompendiumEntry[] } & RestTargets):
  { lines: string[]; leadingCost: boolean; operations: Operation[] } | null {
  syncAutomationState(c);
  const { rule } = entry;
  let source = entry.source;
  let scope: { ctx: RuntimeContext; sources: RuntimeSource[] } | undefined;
  const current = () => {
    if (!scope) {
      const { sources } = sheetSources(c);
      scope = { ctx: sheetContext(c, { sources, ...options.ancestries && { ancestries: options.ancestries } }), sources };
      source = sources.find(item => item.key === entry.source.key) ?? entry.source;
    }
    return scope;
  };
  const changed = () => { scope = undefined; };
  const index = entry.source.automation.rules.indexOf(rule);
  const base = index < 0 ? '' : `/rules/${index}`;
  const fail = (result: { ok: false; diagnostic: { message: string } }): never => { throw new Error(`${entry.source.name}: ${result.diagnostic.message}`); };
  if (!options.skipCondition && rule.condition !== undefined) {
    const condition = ruleCondition(current().ctx, source, rule, event);
    if (!condition.ok) fail(condition);
    if (!(condition as { value: boolean }).value) return null;
  }
  const results: Record<string, RuntimeValue> = {};
  const num = (value: NumberValue, path: string): number => {
    if (typeof value === 'number') return value;
    const result = ruleValue(current().ctx, source, rule, value, path, 'number', event, results);
    if (!result.ok) fail(result);
    return (result as { value: number }).value;
  };
  const lines: string[] = [];
  let rolls = 0;
  const spent: string[] = [];
  /** Task TX2a: the first report line is a "spent ..." cost line (structural, for `applyReportLines`). */
  let leadingCost = false;
  /** A run of `spend` steps is one "spent ..." line, as v1 reports an action's cost. */
  const flushCost = () => {
    if (!spent.length) return;
    if (!lines.length) leadingCost = true;
    lines.push(sharedText('report.spent', { cost: spent.join(sharedJoin('cost.join')) }));
    spent.length = 0;
  };
  const rollDice = (dice: Dice, path: string): { total: number; text: string } => {
    const count = num(dice.count, `${path}/count`);
    const sides = num(dice.sides, `${path}/sides`);
    const bonus = dice.bonus === undefined ? 0 : num(dice.bonus, `${path}/bonus`);
    if (!Number.isInteger(count) || count < 0 || count > 1000 || !Number.isInteger(sides) || sides < 2 || sides > 1000)
      throw new Error(`${entry.source.name}: a roll needs 0-1000 dice of 2-1000 sides`);
    const text = diceText(count, sides, bonus);
    return { total: roll(text), text };
  };
  /** A track or the character pool (or the source's local resource) a resource reference names. */
  const pool = (ref: ResourceRef, path: string): { key: string; label: string; local: boolean; definition?: { source: RuntimeSource; id: string } } => {
    if (!('resource' in ref)) throw new Error(`${entry.source.name}: the rest cannot apply ${path}: an expression resource`);
    const pools = poolDeclarations(source.automation);
    const shared = [...pools.shared, ...pools.bound].find(item => item.id === ref.resource);
    const declared = source.automation.rules.flatMap(item => item.trigger.type === 'passive' ? item.steps : [])
      .find(step => step.type === 'resource' && step.id === ref.resource) as Extract<Step, { type: 'resource' }> | undefined;
    if (!shared) return { key: ref.resource, label: declared?.label ?? ref.resource, local: true, definition: { source, id: ref.resource } };
    const key = resolvePool(current().sources, source, shared.pool).key;
    const definition = poolDefinitionByKey(current().sources, key);
    const defined = definition?.source.automation.rules.flatMap(item => item.trigger.type === 'passive' ? item.steps : [])
      .find(step => step.type === 'resource' && step.id === definition.resource) as Extract<Step, { type: 'resource' }> | undefined;
    return { key, label: defined?.label ?? declared?.label ?? key, local: false,
      ...definition && { definition: { source: definition.source, id: definition.resource } } };
  };
  const read = (target: ReturnType<typeof pool>): number => target.local
    ? c.automationState?.sources[source.key]?.resources?.[target.key] ?? 0 : c.resources?.[target.key] ?? 0;
  const write = (target: ReturnType<typeof pool>, value: number) => {
    if (target.local) {
      const saved = record();
      saved.resources = { ...saved.resources, [target.key]: value };
    } else c.resources = { ...c.resources, [target.key]: value };
    changed();
  };
  /** The source's saved state record, created as the runtime creates it (`sourceRecord`); a legacy mirror cannot take v2 state. */
  const record = () => {
    const saved = (c.automationState ??= { version: 1, sources: {} } as NonNullable<CharacterSheet['automationState']>) as { sources: Record<string, SourceState> };
    const found = saved.sources[source.key] ??= { source: { kind: source.kind, name: source.name } };
    if (found.legacy) throw new Error(`${entry.source.name}: this source has a legacy state mirror; v2 state cannot be written to it`);
    return found;
  };
  const track = (name: string) => name === 'hp' ? c.hp : name === 'stress' ? c.stress : name === 'armor' ? c.armorTrack : name === 'hope' ? c.hope : undefined;
  // Task Z2: other characters, staged on copies of their host-linked snapshots; the operations the run records on them; the targets
  // a `selectTargets` step bound (`results.<as>`) and the current item of each `forEach` over them (`locals.<item>`).
  const others = new Map(Object.entries(options.actors ?? {}).map(([id, actor]) => [id, structuredClone(actor) as ActorSnapshot]));
  const operations: Operation[] = [];
  const selections = new Map<string, readonly string[]>();
  const locals = new Map<string, string>();
  /** The other character a step's `target` names: only `locals.<item>` of an enclosing `forEach` over selected targets. */
  const targetOf = (target: Expression, path: string): ActorSnapshot => {
    const match = /^\s*locals\.([A-Za-z_][\w-]*)\s*$/.exec(target.expr);
    const id = match ? locals.get(match[1]) : undefined;
    if (id === undefined) throw new Error(`${entry.source.name}: the rest cannot apply ${path}/target: name the item of a forEach over selected targets`);
    return others.get(id)!;
  };
  const run = (steps: readonly Step[], at: string): void => steps.forEach((step, i) => {
    const path = `${at}/${i}`;
    if (step.type !== 'spend') flushCost();
    switch (step.type) {
      case 'restConfig': return;
      case 'selectTargets': {
        // Task Z2: the other characters a rest rule acts on: every candidate (`all`), or the ones the rest dialog chose.
        if (step.includeSelf) throw new Error(`${entry.source.name}: a rest changes the resting character on its own sheet; a rest target is another character`);
        if (step.filter !== undefined) throw new Error(`${entry.source.name}: the rest cannot read a target filter (${path}/filter)`);
        if (options.listing && !step.all) throw new Unanswered();
        const candidates = restCandidates(step, Object.fromEntries(others));
        const min = num(step.min, `${path}/min`);
        const max = num(step.max, `${path}/max`);
        let chosen: string[];
        if (step.all) {
          if (candidates.length > max) throw new Error(`${entry.source.name}: ${candidates.length} targets are available, more than the ${max} this step allows`);
          chosen = candidates.map(actor => actor.id);
          // Shown in the rest report, so a player resting offline (no host-linked copies) knows the other characters were skipped.
          if (!chosen.length && !options.listing) lines.push('no other characters available');
        } else {
          chosen = [...options.targets ?? []];
          if (new Set(chosen).size !== chosen.length || chosen.some(id => !candidates.some(actor => actor.id === id))
              || chosen.length > Math.min(max, candidates.length))
            throw new Error(`${entry.source.name}: ${step.prompt}: choose available characters`);
        }
        if (chosen.length < min) throw new Blocked(sharedPlural('blocked.chooseTargets', min, { prompt: step.prompt, count: min }));
        selections.set(step.as, Object.freeze(chosen));
        results[step.as] = Object.freeze([...chosen]);
        return;
      }
      case 'forEach': {
        // Task Z2: a forEach over the targets a selectTargets step of this rule chose (`results.<as>`), its item a character.
        const match = /^\s*results\.([A-Za-z_][\w-]*)\s*$/.exec(step.collection.expr);
        const chosen = match ? selections.get(match[1]) : undefined;
        if (!chosen || step.collect !== undefined || step.as !== undefined)
          throw new Error(`${entry.source.name}: the rest runs a forEach only over the targets a selectTargets step chose, without collect`);
        if (chosen.length > step.maxIterations) throw new Error(`${entry.source.name}: more targets than the forEach allows`);
        for (const id of chosen) {
          locals.set(step.item, id);
          run(step.steps, `${path}/steps`);
        }
        locals.delete(step.item);
        return;
      }
      case 'choose': {
        // Task J5: the rest dialog asks a downtime action's choices before the rest; its answers bind the step as the runtime's would.
        if (rule.trigger.type !== 'action') throw new Error(`${entry.source.name}: only a downtime action asks a choice in the rest (${step.prompt})`);
        if (options.listing) throw new Unanswered();
        const question = restQuestion(current().ctx, source, rule, step, path, event, results);
        const answer = options.answers?.[step.as] ?? [];
        if (new Set(answer).size !== answer.length || answer.some(id => !question.options.some(option => option.id === id))
            || answer.length < question.min || answer.length > question.max)
          throw new Error(`${entry.source.name}: ${step.prompt}: choose ${question.min === question.max ? question.min : `${question.min}-${question.max}`} distinct available option${question.max === 1 ? '' : 's'}`);
        results[step.as] = Object.freeze([...answer]);
        return;
      }
      case 'require': {
        const ok = typeof step.when === 'boolean' ? step.when : ruleValue(current().ctx, source, rule, step.when, `${path}/when`, 'boolean', event, results);
        if (typeof ok !== 'boolean' && !ok.ok) fail(ok);
        if (!(typeof ok === 'boolean' ? ok : (ok as { value: boolean }).value)) throw new Blocked(step.unavailable ?? sharedText('blocked.requirementNotMet'));
        return;
      }
      case 'let': {
        const result = typeof step.value === 'object' && step.value !== null && 'expr' in step.value
          ? ruleValue(current().ctx, source, rule, step.value, `${path}/value`, 'number', event, results) : { ok: true as const, value: step.value as number };
        if (!result.ok) fail(result);
        results[step.as] = (result as { value: number }).value;
        return;
      }
      case 'branch': {
        const condition = ruleValue(current().ctx, source, rule, step.condition, `${path}/condition`, 'boolean', event, results);
        if (!condition.ok) fail(condition);
        const value = (condition as { value: boolean }).value;
        run(value ? step.then : step.else ?? [], `${path}/${value ? 'then' : 'else'}`);
        return;
      }
      case 'use': {
        const uses = counterUses(current().ctx, source, step.counter);
        if (!uses.ok) fail(uses);
        const { used, max, per } = uses as { used: number; max: number; per: NonNullable<CharacterSheet['usage'][string]>['per'] };
        if (used >= max) throw new Blocked(noUsesLeftText(per));
        if (step.deferred) return;
        const saved = record();
        saved.counters = { ...saved.counters, [step.counter]: { used: used + 1, per } };
        changed();
        return;
      }
      case 'spend': {
        const amount = num(step.amount, `${path}/amount`);
        if (!Number.isFinite(amount) || amount < 0) throw new Blocked(sharedText('blocked.invalidCost', { resource: 'track' in step.resource ? step.resource.track : 'resource' }));
        if ('track' in step.resource) {
          const name = step.resource.track;
          if (name === 'gold') {
            if ((c.gold ?? 0) < amount) throw new Blocked(notEnoughTrackText('gold', amount));
            c.gold = (c.gold ?? 0) - amount;
          } else {
            const t = track(name);
            if (!t) throw new Error(`${entry.source.name}: the rest cannot spend ${name}`);
            if (name === 'hope' ? t.on < amount : t.on + amount > t.slots)
              throw new Blocked(notEnoughTrackText(name));
            t.on += name === 'hope' ? -amount : amount;
          }
          if (amount) spent.push(trackCountText(name, amount));
        } else {
          const target = pool(step.resource, path);
          const before = read(target);
          if (before < amount) throw new Blocked(sharedText('blocked.notEnough', { resource: target.label }));
          write(target, before - amount);
          if (amount) spent.push(sharedText('cost.part', { amount, resource: target.label }));
        }
        changed();
        return;
      }
      case 'change': {
        if (step.target !== undefined) {
          // Task Z2: a core track of another character, staged on its snapshot and recorded as the runtime records it.
          const other = targetOf(step.target, path);
          if (!('track' in step.resource) || !['hp', 'stress', 'armor', 'hope'].includes(step.resource.track) || step.operation === 'set')
            throw new Error(`${entry.source.name}: the rest changes another character's HP, Stress, Armor or Hope only`);
          const name = step.resource.track as 'hp' | 'stress' | 'armor' | 'hope';
          const hope = name === 'hope';
          if (hope ? step.operation === 'mark' : step.operation === 'gain') throw new Error(`${entry.source.name}: the rest cannot ${step.operation} ${name}`);
          const t = hope ? other.tracks.hope : other.tracks[name];
          const current = hope ? other.tracks.hope.current : other.tracks[name].marked;
          const requested = step.amount === 'all' ? (step.operation === 'clear' ? current : t.max - current) : Math.max(0, num(step.amount, `${path}/amount`));
          const floor = name === 'hp' && step.operation === 'clear'
            ? Math.min(current, t.max, (other.tracks.permanentHp?.marked ?? 0) + Math.max(0, other.lockedHp ?? 0)) : 0;
          const next = step.operation === 'clear' ? current - Math.min(requested, current - floor) : current + Math.min(requested, Math.max(0, t.max - current));
          if (hope) other.tracks.hope = { ...other.tracks.hope, current: next };
          else other.tracks[name] = { ...other.tracks[name], marked: next };
          const actual = Math.abs(next - current);
          operations.push({ type: 'change', resource: { resource: { actor: other.id, track: name } }, operation: step.operation,
            requested, amount: actual, before: current, after: next });
          lines.push(sharedText('report.otherActor', { actor: other.name, line: sharedText(step.operation === 'clear' ? 'report.clear'
            : step.operation === 'mark' ? 'report.mark' : 'report.gain', { amount: actual, resource: trackNoun(name, actual) }) }));
          if (step.as !== undefined) results[step.as] = actual;
          return;
        }
        if ('track' in step.resource) {
          const name = step.resource.track;
          const t = track(name);
          if (!t || name === 'hope' && step.operation !== 'gain' || name !== 'hope' && step.operation === 'gain')
            throw new Error(`${entry.source.name}: the rest cannot ${step.operation} ${name}`);
          const requested = step.amount === 'all' ? (step.operation === 'mark' ? t.slots - t.on : t.on) : Math.max(0, num(step.amount, `${path}/amount`));
          let actual: number;
          if (step.operation === 'gain') {
            actual = Math.min(requested, Math.max(0, t.slots - t.on));
            t.on += actual;
            lines.push(sharedText('report.gain', { amount: actual, resource: trackNoun(name, actual) }));
          } else if (step.operation === 'mark') {
            actual = Math.min(requested, Math.max(0, t.slots - t.on));
            t.on += actual;
            lines.push(sharedText('report.mark', { amount: actual, resource: trackNoun(name, actual) }));
          } else {
            const floor = name === 'hp' ? hpHealingFloor(c) : 0;
            actual = Math.min(Math.max(0, t.on - floor), requested);
            t.on -= actual;
            lines.push(sharedText('report.clear', { amount: actual, resource: trackNoun(name, actual) }));
            if (name === 'armor') {
              const overflow = armorOverflowHope(c, requested, actual);
              if (overflow) lines.push(overflow);
            }
          }
          if (step.as !== undefined) results[step.as] = actual;
        } else {
          const target = pool(step.resource, path);
          const before = read(target);
          const requested = step.amount === 'all' ? before : Math.max(0, num(step.amount, `${path}/amount`));
          let next: number;
          if (step.operation === 'gain') {
            const definition = target.definition;
            const capacity = definition ? resourceCapacity(current().ctx, definition.source, definition.id) : undefined;
            next = Math.min(capacity ?? Number.POSITIVE_INFINITY, before + requested);
          } else next = Math.max(0, before - requested);
          write(target, next);
          lines.push(sharedText(step.operation === 'gain' ? 'report.gain' : 'report.spend', { amount: Math.abs(next - before), resource: target.label }));
          if (step.as !== undefined) results[step.as] = Math.abs(next - before);
        }
        changed();
        return;
      }
      case 'applyEffect': {
        if (step.target !== undefined) {
          // Task Z2: an effect for another character, recorded as the runtime records it, with the removals its stacking makes on
          // that character's copy (the host's batch checks them against the saved sheet).
          const other = targetOf(step.target, path);
          const { bindings: _bindings, ...definition } = structuredClone(step.effect);
          let params: Record<string, unknown> = {};
          if (step.effect.bindings !== undefined) {
            const result = ruleBindings(current().ctx, source, rule, step.effect.bindings, `${path}/effect/bindings`, event, results);
            if (!result.ok) fail(result);
            params = (result as { value: Record<string, unknown> }).value;
            if (definition.text !== undefined)
              definition.text = formatText(definition.text, Object.fromEntries(Object.entries(params).map(([key, value]) => [key, String(value)])));
          }
          if (definition.lockedHp !== undefined) {
            const locked = num(definition.lockedHp, `${path}/effect/lockedHp`);
            if (!Number.isInteger(locked) || locked < 1 || locked > 1000) throw new Error(`${entry.source.name}: locked HP is a whole number from 1 to 1000`);
            definition.lockedHp = locked;
          }
          const effect = step.effect;
          const replaced = (held: ActorSnapshot['effects'][number]) => !held.protected && (effect.group !== undefined && held.group === effect.group
            || effect.stacking === 'replaceKey' && held.key === effect.key
            || (effect.stacking === 'replaceSource' || effect.stacking === 'replaceSourceEverywhere') && held.key === effect.key && held.source === source.key);
          for (const held of other.effects.filter(replaced))
            operations.push({ type: 'removeEffect', holder: other.id, id: held.id, key: held.key, reason: 'replaced' });
          const id = randomId();
          other.effects = [...other.effects.filter(held => !replaced(held)), { id, key: effect.key, source: source.key,
            ...effect.group !== undefined && { group: effect.group } }];
          operations.push({ type: 'applyEffect', holder: other.id, id, source: source.key, effect: definition as unknown as JsonValue,
            params: params as Record<string, JsonValue> });
          lines.push(sharedText('report.otherActor', { actor: other.name,
            line: sharedText(effect.kind === 'debuff' ? 'report.effect.afflicted' : 'report.effect.gained', { effect: effect.name }) }));
          return;
        }
        const { bindings, duration, ...definition } = structuredClone(step.effect);
        let params: Record<string, unknown> = {};
        if (bindings !== undefined) {
          const result = ruleBindings(current().ctx, source, rule, bindings, `${path}/effect/bindings`, event, results);
          if (!result.ok) fail(result);
          params = (result as { value: Record<string, unknown> }).value;
          // Task I7 and Z3: its text, name and own rule labels and descriptions are filled from the bindings.
          fillBoundTexts(definition, params);
        }
        // Task J5: the locked HP is evaluated as the effect is applied (a rest releases the previous rest's locks before it heals).
        if (definition.lockedHp !== undefined) {
          const locked = num(definition.lockedHp, `${path}/effect/lockedHp`);
          if (!Number.isInteger(locked) || locked < 1 || locked > 1000) throw new Error(`${entry.source.name}: locked HP is a whole number from 1 to 1000`);
          definition.lockedHp = locked;
        }
        const replaced = (effect: CharacterSheet['effects'][number]) => {
          if (isProtected(effect)) return false;
          if (step.effect.group !== undefined && effect.group === step.effect.group) return true;
          if (step.effect.stacking === 'stack' || effectKey(effect) !== step.effect.key) return false;
          return step.effect.stacking === 'replaceKey' || (effect as { sourceKey?: string }).sourceKey === source.key;
        };
        c.effects = c.effects.filter(effect => !replaced(effect));
        // The instance the host's batch stores for an applied effect (AutomationBatch.apply), as the damage resolution stores one.
        c.effects.push({ ...definition, id: randomId(), until: duration, source: source.name, sourceKey: source.key,
          params } as unknown as CharacterSheet['effects'][number]);
        syncEffectDependencies(c);
        lines.push(sharedText(step.effect.kind === 'debuff' ? 'report.effect.afflicted' : 'report.effect.gained', { effect: step.effect.name }));
        changed();
        return;
      }
      case 'removeEffect':
        if (step.self) throw new Error(`${entry.source.name}: the rest does not run an effect's own rules`);
        if (step.target !== undefined) throw new Error(`${entry.source.name}: the rest ends effects of the resting character only`);
        c.effects = c.effects.filter(effect => isProtected(effect) || effectKey(effect) !== step.key
          || step.fromSource && (effect as { sourceKey?: string }).sourceKey !== source.key);
        syncEffectDependencies(c);
        lines.push(sharedText('report.effect.ended', { effect: step.key }));
        changed();
        return;
      case 'refreshUses': {
        // Task Z2: v1's runAction in the rest: the usage entries of the periods (but the source's own) and the other sources' v2
        // counters of them are refreshed; the legacy mirrors follow the usage map at the next sync.
        const periods = new Set<string>(REFRESH_PERIODS[step.through]);
        const keys = Object.keys(c.usage ?? {}).filter(key => periods.has(c.usage[key].per) && key !== (source.legacyKey ?? source.key));
        for (const key of keys) delete c.usage[key];
        let refreshed = keys.length;
        for (const [key, saved] of Object.entries(c.automationState?.sources ?? {})) {
          if (key === source.key || saved.legacy || !saved.counters) continue;
          for (const [id, counter] of Object.entries(saved.counters)) {
            if (!periods.has(counter.per)) continue;
            if (counter.used > 0) refreshed++;
            delete saved.counters[id];
          }
          if (!Object.keys(saved.counters).length) delete saved.counters;
        }
        lines.push(sharedPlural('report.refreshUses', refreshed, { count: refreshed, through: step.through }));
        changed();
        return;
      }
      case 'consumeItem': {
        const amount = num(step.amount, `${path}/amount`);
        const row = source.inventory ? c.inventory.find(item => (item as { instanceId?: string }).instanceId === source.key) : undefined;
        if (!row || row.qty < amount) throw new Blocked(sharedText('blocked.noneLeft'));
        row.qty -= amount;
        changed();
        return;
      }
      case 'replaceAncestry': {
        // Task I6: the core-owned ancestry replacement on the rest's copy of the sheet, as v1's rest replaces it.
        const text = (value: typeof step.ancestry, at: string): string => {
          if (typeof value === 'string') return value;
          const result = ruleValue(current().ctx, source, rule, value, at, 'string', event, results);
          if (!result.ok) fail(result);
          return (result as { value: string }).value;
        };
        const ancestry = text(step.ancestry, `${path}/ancestry`);
        const feature = text(step.feature, `${path}/feature`);
        if (!options.ancestries) throw new Error(`${entry.source.name}: the ancestry catalog is not loaded; reopen the rest`);
        replaceAncestry(options.ancestries, c, ancestry, feature);
        if (!rule.presentation?.explicitReport) lines.push(sharedText('report.ancestry', { ancestry, feature }));
        changed();
        return;
      }
      case 'report': {
        const result = ruleReport(current().ctx, source, rule, step, path, event, results);
        if (!result.ok) fail(result);
        lines.push((result as { value: string }).value);
        return;
      }
      case 'roll': {
        // Each die through the rest's roller, bound as a roll value (`results.<as>.total`, `.faces`), as the runtime binds a roll.
        const count = num(step.dice.count, `${path}/dice/count`);
        const sides = num(step.dice.sides, `${path}/dice/sides`);
        const bonus = step.dice.bonus === undefined ? 0 : num(step.dice.bonus, `${path}/dice/bonus`);
        if (!Number.isInteger(count) || count < 0 || count > 1000 || !Number.isInteger(sides) || sides < 2 || sides > 1000)
          throw new Error(`${entry.source.name}: a roll needs 0-1000 dice of 2-1000 sides`);
        // A single die whose total alone is cleared from a track (v1's "clear 1d10 HP") is recorded with that track, as v1 records it.
        const next = steps[i + 1];
        const clearing = count === 1 && bonus === 0 && next?.type === 'change' && next.operation === 'clear' && 'track' in next.resource
          && (next.resource.track === 'hp' || next.resource.track === 'stress' || next.resource.track === 'armor')
          && typeof next.amount === 'object' && 'expr' in next.amount && next.amount.expr === `max(0, results.${step.as}.total)` ? next.resource.track : undefined;
        const faces = Array.from({ length: count }, () => roll(`1d${sides}`, clearing));
        results[step.as] = plainRoll(`rest-${++rolls}`, faces, sides, source.name, 'plain', 'dice', bonus);
        return;
      }
      case 'table': {
        const rolled = rollDice(step.dice, `${path}/dice`);
        const outcome = step.outcomes.find(item => rolled.total >= item.min && rolled.total <= (item.max ?? item.min));
        lines.push(outcome ? sharedText('report.tableDice', { dice: rolled.text, result: rolled.total, text: outcome.text })
          : sharedText('report.rolledDice', { dice: rolled.text, result: rolled.total }));
        if (step.as !== undefined) results[step.as] = rolled.total;
        if (outcome?.steps) run(outcome.steps, `${path}/outcomes/${step.outcomes.indexOf(outcome)}/steps`);
        return;
      }
      default:
        throw new Error(`${entry.source.name}: the rest cannot apply a ${step.type} step of ${rule.label ?? rule.id}`);
    }
  });
  run(rule.steps, `${base}/steps`);
  flushCost();
  return { lines, leadingCost, operations };
}

const effectKey = (effect: CharacterSheet['effects'][number]) => {
  const key = (effect as { key?: unknown }).key;
  return typeof key === 'string' && key ? key : effect.name;
};

/** Never replaced or removed by a rule (as the runtime's effect snapshot): DM-managed or permanent. */
const isProtected = (effect: CharacterSheet['effects'][number]) => !!effect.dmManaged || (effect.until as string | undefined) === 'permanent';

/**
 * Task RD1: a downtime move's result table (`restConfig.table`, v1 `downtime.table`), rolled after the move's steps: the repeat
 * roll (when declared) gives the number of results, then each result rolls the table's dice and reads `outcomes[total - 1]` clamped
 * to the list. Each of v1's report lines is pushed as its roll is made (the rest records a die with the line it belongs to).
 */
export function rollRestTable(c: CharacterSheet, entry: V2RestRule, dice: (expression: string) => { value: number; text: string },
  push: (line: string) => void): void {
  const table = entry.config.table!;
  const index = entry.source.automation.rules.indexOf(entry.rule);
  const at = `${index < 0 ? '' : `/rules/${index}`}/steps/${entry.rule.steps.indexOf(entry.config)}/table`;
  const { sources } = sheetSources(c);
  const ctx = sheetContext(c, { sources });
  const source = sources.find(item => item.key === entry.source.key) ?? entry.source;
  const num = (value: NumberValue, path: string): number => {
    if (typeof value === 'number') return value;
    const result = ruleValue(ctx, source, entry.rule, value, path, 'number');
    if (!result.ok) throw new Error(`${source.name}: ${result.diagnostic.message}`);
    return result.value as number;
  };
  const text = (dice: Dice, path: string) => diceText(num(dice.count, `${path}/count`), num(dice.sides, `${path}/sides`),
    dice.bonus === undefined ? 0 : num(dice.bonus, `${path}/bonus`));
  let count = 1;
  if (table.repeat) {
    const expression = text(table.repeat, `${at}/repeat`);
    const rolled = dice(expression);
    count = Math.max(0, Math.floor(rolled.value));
    if (count > 100) throw new Error('Downtime table exceeds 100 results');
    push(sharedPlural('rest.table.repeat', count, { source: source.name, dice: expression, result: rolled.text, count }));
  }
  const expression = text(table.dice, `${at}/dice`);
  for (let i = 0; i < count; i++) {
    const rolled = dice(expression);
    const outcome = table.outcomes[Math.max(0, Math.min(table.outcomes.length - 1, rolled.value - 1))];
    push(sharedText('rest.table.result', { source: source.name, dice: expression, result: rolled.text, text: outcome }));
  }
}
