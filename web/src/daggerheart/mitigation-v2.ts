// Task L1: incoming-damage mitigation of automation v2 sources. A v2 source's `damage.before` rules are its mitigation
// options. Damage resolution stays code-owned (damage.ts): it reads each rule's steps as declarations in v1's stages, so
// a converted option resolves through exactly the arithmetic of its v1 original. Contract: "Incoming damage and
// mitigation (L1)" in docs/AUTOMATION_V2_SCHEMA.md.

import type { CharacterSheet } from './data';
import type { CountedRoll, MitigationOption, MitigationWhen } from './damage';
import { noUsesLeftText, syncEffectDependencies, type DiceRoll } from './engine';
import { formatText } from './texts';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import { counterUses, plainRoll, poolDeclarations, ruleBindings, ruleCondition, ruleReport, ruleValue, type RuntimeContext,
  type RuntimeSource } from '../automation-v2/runtime';
import type { RuntimeValue } from '../automation-v2/evaluate';
import type { Automation, NumberValue, ResourceRef, Rule, Step } from '../automation-v2/schema';

/** The core tracks a v1 mitigation cost names directly; every other key is a character pool. */
const CORE_COSTS = ['hp', 'stress', 'hope', 'armor'] as const;

/** The damage a mitigation is evaluated against: the `event.damage` scope of a `damage.before` rule. */
export interface DamageEvent { amount: number; severity: number; markedHp: number; type: 'physical' | 'magic' }

/** A v2 mitigation option: the source and its `damage.before` rule, or why the source's rules cannot be read. */
export interface V2Mitigation { source?: RuntimeSource; rule?: Rule; problem?: string }

/** The v2 sources of one sheet and a runtime context over them, built once per damage computation. */
export interface V2Scope { ctx: RuntimeContext; sources: RuntimeSource[]; byAutomation: Map<unknown, RuntimeSource> }

export function v2Scope(c: CharacterSheet): V2Scope {
  const { sources } = sheetSources(c);
  return { ctx: sheetContext(c, { sources }), sources, byAutomation: new Map(sources.map(source => [source.automation, source])) };
}

export const isV2Automation = (automation: unknown): automation is Automation =>
  typeof automation === 'object' && automation !== null && Object.hasOwn(automation, 'rules');

const damageBefore = (rule: Rule) => rule.trigger.type === 'event' && rule.trigger.event === 'damage.before';

const eventData = (damage: DamageEvent) => ({ damage: { ...damage } });
const STATIC = (type: DamageEvent['type'] = 'physical', amount = 0): DamageEvent => ({ amount, severity: 0, markedHp: 0, type });

/**
 * The mitigation options of a v2 source: its `damage.before` rules whose condition holds (the condition is read when the dialog
 * opens, before the damage is known). A source the sheet cannot run, or a condition that cannot be evaluated, still lists one
 * option that carries the problem as its blocker, so the dialog shows it instead of silently dropping the mitigation.
 */
export function v2SourceMitigations(scope: V2Scope, automation: Automation, name: string): V2Mitigation[] {
  const rules = Array.isArray(automation.rules) ? automation.rules.filter(rule => rule && typeof rule === 'object' && damageBefore(rule)) : [];
  if (!rules.length) return [];
  const source = scope.byAutomation.get(automation);
  if (!source) return [{ problem: `${name}: this automation v2 source cannot run, so its mitigation is unavailable` }];
  return rules.flatMap(rule => {
    const condition = ruleCondition(scope.ctx, source, rule, eventData(STATIC()));
    if (!condition.ok) return [{ source, rule, problem: `${rule.label ?? rule.id}: ${condition.diagnostic.message}` }];
    return condition.value ? [{ source, rule }] : [];
  });
}

function number(scope: V2Scope, v2: V2Mitigation, value: NumberValue, index: number, field: string, damage: DamageEvent): number {
  if (typeof value === 'number') return value;
  const result = ruleValue(scope.ctx, v2.source!, v2.rule!, value, `${pointer(v2)}/steps/${index}/${field}`, 'number', eventData(damage));
  if (!result.ok) throw new Error(result.diagnostic.message);
  return result.value as number;
}

function pointer(v2: V2Mitigation): string {
  const index = v2.source!.automation.rules.indexOf(v2.rule!);
  return index < 0 ? '' : `/rules/${index}`;
}

/** The character-pool ID a resource reference of the rule's source names (a declared shared pool or a binding). */
function resourceKey(source: RuntimeSource, ref: ResourceRef): string {
  if ('track' in ref) return ref.track;
  if ('resource' in ref) {
    const pools = poolDeclarations(source.automation);
    return [...pools.shared, ...pools.bound].find(entry => entry.id === ref.resource)?.pool ?? ref.resource;
  }
  throw new Error('A mitigation cost needs a core track or a resource of its source, not an expression');
}

type Adjust = Extract<Step, { type: 'adjustDamage' }>;

/**
 * The option in v1's shape for the code-owned arithmetic of `computeDamage`: the stage gates (`damageGate`) and the
 * adjustments (`adjustDamage`) evaluated against `damage`. Costs are left out (see `v2Costs`). Throws an `Error` naming the
 * problem when a value cannot be evaluated or the rule declares an adjustment twice.
 */
export function v2Option(scope: V2Scope, v2: V2Mitigation, damage: DamageEvent): MitigationOption {
  const rule = v2.rule!;
  const trigger = rule.trigger.type === 'event' ? rule.trigger : undefined;
  const option: MitigationOption = { id: rule.id, label: rule.label ?? rule.id,
    ...rule.description !== undefined && { description: rule.description },
    ...rule.texts !== undefined && { texts: rule.texts },
    ...trigger?.activation !== 'optional' && { passive: true },
    ...trigger?.defaultOn && { defaultOn: true } };
  const when: MitigationWhen = {};
  const seen = new Set<string>();
  const once = (what: string) => {
    if (seen.has(what)) throw new Error(`${option.label}: ${what} is declared twice`);
    seen.add(what);
  };
  rule.steps.forEach((step, index) => {
    // Task J2: the companion takes the hit (v1 `companionIntercept`, `companionArmored`); its blockers are the rule's requires.
    if (step.type === 'companionIntercept') {
      once('companionIntercept');
      option.companionIntercept = true;
      if (step.armored) option.companionArmored = true;
      return;
    }
    const unreadable = consequenceProblem(step);
    if (unreadable) throw new Error(`${option.label}: ${unreadable}`);
    if (step.type === 'damageDice') {
      once('damageDice');
      // Task L2a: v1 `roll`. The resolution rolls the dice at its stage (computeDamage `hits`); the count is read there with the
      // HP that stage counts as `event.damage.markedHp` (v1 `count: "hp"`).
      const count = (markedHp: number) => number(scope, v2, step.dice.count, index, 'dice/count', { ...damage, markedHp });
      count(damage.markedHp);
      const roll: CountedRoll = { sides: number(scope, v2, step.dice.sides, index, 'dice/sides', damage), countAt: count,
        ...step.success !== undefined && { success: step.success }, ...step.each !== undefined && { each: step.each } };
      option.roll = roll;
      return;
    }
    if (step.type === 'damageGate') {
      once(`the ${step.gate} gate`);
      switch (step.gate) {
        case 'severity': when.severity = [...step.severity ?? []]; break;
        case 'armorMarked': when.armor = true; break;
        case 'lastArmor': when.lastArmor = true; break;
        case 'lastHp': when.lastHp = true; break;
        case 'markingHp': when.markingHp = true; break;
        case 'minMarkedHp': when.minMarkedHp = step.amount; break;
        case 'avoidsAll': when.avoidsAll = true; break;
        case 'finalSevere': option.finalSevere = true; break;
        case 'noArmorSlot': option.insteadOfArmor = true; break;
      }
      return;
    }
    if (step.type !== 'adjustDamage' || step.operation === 'armorCost') return;
    const operation: Adjust['operation'] = step.operation;
    once(operation === 'markedHp' ? 'hp' : operation === 'anyArmorSlots' ? 'armorSlots' : operation);
    const amount = () => number(scope, v2, step.amount!, index, 'amount', damage);
    switch (operation) {
      case 'reduce': option.reduce = amount(); break;
      case 'halve': option.halve = true; break;
      case 'double': option.double = true; break;
      case 'negate': option.negate = true; break;
      case 'thresholds': option.thresholds = amount(); break;
      case 'severity': option.severity = amount(); break;
      case 'hp': option.hp = amount(); break;
      case 'markedHp': option.hp = amount(); option.markedHpOnly = true; break;
      case 'replaceHp': option.replaceHp = true; break;
      case 'armorSlots': option.armorSlots = amount(); break;
      case 'anyArmorSlots': option.armorSlots = 'any'; break;
      case 'armorSeverity': option.armorSeverity = amount(); break;
      case 'saveArmor': option.saveArmor = amount(); break;
      case 'blockArmor': option.armorBlocked = true; break;
    }
  });
  if (Object.keys(when).length) option.when = when;
  return option;
}

/** The step types the damage resolution reads (L1's declarations and L2a's dice), before the consequences below. */
const DECLARATIONS = new Set<Step['type']>(['use', 'require', 'spend', 'damageGate', 'adjustDamage', 'damageDice', 'companionIntercept']);

/**
 * Task L2a: why the damage resolution cannot read a step of a `damage.before` rule, or undefined. Besides the declarations, it
 * applies these consequences after the damage, in step order: `applyEffect` and `removeEffect` on the damaged character,
 * `change` gaining a pool, `roll` and `report`. Any other step, or one of these with a target, is listed as the option's
 * problem instead of being skipped.
 */
function consequenceProblem(step: Step): string | undefined {
  if (DECLARATIONS.has(step.type)) {
    if (step.type === 'damageDice' && step.dice.bonus !== undefined) return 'the damage resolution cannot add a bonus to mitigation dice';
    return undefined;
  }
  switch (step.type) {
    case 'applyEffect': return step.target === undefined ? undefined : 'the damage resolution applies effects only to the damaged character';
    case 'removeEffect': return step.target === undefined ? undefined : 'the damage resolution removes effects only from the damaged character';
    case 'change': return step.operation === 'gain' && 'resource' in step.resource ? undefined
      : 'the damage resolution can only gain a character pool the source declares';
    case 'roll': case 'report': return undefined;
    default: return `the damage resolution cannot apply a ${step.type} step`;
  }
}

/** The steps the damage resolution applies after the damage (see `consequenceProblem`). */
export function hasV2Consequences(v2: V2Mitigation): boolean {
  return !!v2.rule?.steps.some(step => !DECLARATIONS.has(step.type));
}

/** What a mitigation's consequences see as the damage (`event.damage`) once it is resolved. */
export interface AppliedDamage { amount: number; severity: number; markedHp: number; type: DamageEvent['type'];
  /** The faces the resolution counted for the option's `damageDice`, if it rolled them. */
  faces?: readonly number[] }

/**
 * Task L2a: applies the consequence steps of an applied v2 mitigation to the sheet after the damage, in step order, and returns the
 * report lines (v1 applied `effect`, `storeRoll`, `storeDamage`, `endEffect` and `followUp` at the same point of `applyDamage`).
 * `event.damage` is the resolved damage: `amount` the damage entered, `severity` the final severity (0 when negated), `markedHp` the
 * HP the damage marks before replacements (v1 `@hp`). A `damageDice` step's `as` is the dice the resolution counted; a `roll` step
 * rolls with the dialog's dice. Throws an `Error` naming the problem when a value cannot be evaluated; `damage.ts` checks that on
 * a copy of the sheet before it applies anything.
 */
export function applyV2Consequences(c: CharacterSheet, v2: V2Mitigation, damage: AppliedDamage, roll: DiceRoll): string[] {
  const rule = v2.rule!;
  const lines: string[] = [];
  const results: Record<string, RuntimeValue> = {};
  let scope: V2Scope | undefined;
  let source = v2.source!;
  // Each step reads the sheet as the earlier steps left it (a report of a pool after the pool was gained).
  const current = () => {
    if (!scope) {
      scope = v2Scope(c);
      source = scope.sources.find(item => item.key === v2.source!.key) ?? v2.source!;
    }
    return scope;
  };
  const changed = () => { scope = undefined; };
  const event = { damage: { amount: damage.amount, severity: damage.severity, markedHp: damage.markedHp, type: damage.type } };
  const at = (index: number) => `${pointer(v2)}/steps/${index}`;
  const problem = (result: { ok: false; diagnostic: { message: string } }) => new Error(`${rule.label ?? rule.id}: ${result.diagnostic.message}`);
  let rolls = 0;
  rule.steps.forEach((step, index) => {
    switch (step.type) {
      case 'damageDice':
        if (step.as !== undefined) results[step.as] = plainRoll(`mitigation-${++rolls}`, damage.faces ?? [],
          number(current(), { source, rule }, step.dice.sides, index, 'dice/sides', event.damage), source.name);
        return;
      case 'applyEffect': {
        const { bindings: values, duration, ...definition } = structuredClone(step.effect);
        let params: Record<string, unknown> = {};
        if (values !== undefined) {
          const result = ruleBindings(current().ctx, source, rule, values, `${at(index)}/effect/bindings`, event, results);
          if (!result.ok) throw problem(result);
          params = result.value;
          if (definition.text !== undefined)
            definition.text = formatText(definition.text, Object.fromEntries(Object.entries(params).map(([key, value]) => [key, String(value)])));
        }
        const replaced = (effect: CharacterSheet['effects'][number]) => {
          if (isProtected(effect)) return false;
          if (step.effect.group !== undefined && effect.group === step.effect.group) return true;
          if (step.effect.stacking === 'stack' || effectKey(effect) !== step.effect.key) return false;
          return step.effect.stacking === 'replaceKey' || effect.sourceKey === source.key;
        };
        c.effects = c.effects.filter(effect => !replaced(effect));
        // The instance the host's batch stores for an applied effect (AutomationBatch.apply), without an applying actor ID, as
        // v1 stores a locally added effect.
        c.effects.push({ ...definition, id: globalThis.crypto.randomUUID(), until: duration, source: source.name, sourceKey: source.key,
          params } as unknown as CharacterSheet['effects'][number]);
        syncEffectDependencies(c);
        changed();
        return;
      }
      case 'removeEffect':
        c.effects = c.effects.filter(effect => isProtected(effect) || effectKey(effect) !== step.key
          || step.fromSource && effect.sourceKey !== source.key);
        changed();
        return;
      case 'change': {
        // v1 `storeDamage` added to a character pool without a maximum; a source-local resource or one with a maximum is not read.
        const id = (step.resource as { resource: string }).resource;
        const declared = source.automation.rules.flatMap(r => r.trigger.type === 'passive' ? r.steps : [])
          .find(item => item.type === 'resource' && item.id === id);
        if (declared?.type !== 'resource' || declared.pool === undefined || declared.max !== undefined)
          throw new Error(`${rule.label ?? rule.id}: the damage resolution can only gain a character pool the source declares without a maximum`);
        const key = resourceKey(source, step.resource);
        if (step.amount === 'all') throw new Error(`${rule.label ?? rule.id}: a pool gains a number, not "all"`);
        const amount = number(current(), { source, rule }, step.amount, index, 'amount', event.damage);
        if (amount < 0 || !Number.isInteger(amount)) throw new Error(`${rule.label ?? rule.id}: a pool gains a whole number that is not negative`);
        c.resources = { ...c.resources, [key]: (c.resources?.[key] ?? 0) + amount };
        changed();
        return;
      }
      case 'roll': {
        const count = number(current(), { source, rule }, step.dice.count, index, 'dice/count', event.damage);
        const sides = number(current(), { source, rule }, step.dice.sides, index, 'dice/sides', event.damage);
        const bonus = step.dice.bonus === undefined ? 0 : number(current(), { source, rule }, step.dice.bonus, index, 'dice/bonus', event.damage);
        if (!Number.isInteger(count) || count < 0 || count > 1000 || !Number.isInteger(sides) || sides < 2 || sides > 1000)
          throw new Error(`${rule.label ?? rule.id}: a roll needs 0-1000 dice of 2-1000 sides`);
        const faces = Array.from({ length: count }, () => roll(`1d${sides}`));
        results[step.as] = plainRoll(`mitigation-${++rolls}`, faces, sides, source.name, 'plain', 'dice', bonus);
        return;
      }
      case 'report': {
        const result = ruleReport(current().ctx, source, rule, step, at(index), event, results);
        if (!result.ok) throw problem(result);
        lines.push(result.value);
        return;
      }
      default:
        return;
    }
  });
  return lines;
}

const effectKey = (effect: CharacterSheet['effects'][number]) => {
  const key = (effect as { key?: unknown }).key;
  return typeof key === 'string' && key ? key : effect.name;
};

/** Never replaced or removed by a rule, as in the runtime's effect snapshot (dispatch.ts): DM-managed or permanent. */
const isProtected = (effect: CharacterSheet['effects'][number]) => !!effect.dmManaged || (effect.until as string | undefined) === 'permanent';

/**
 * The option's costs against `damage` (whose `markedHp` is the HP the damage marks before replacements, v1's `@hp`): `cost` from
 * its `spend` steps, `armorCost` (per Armor Slot the damage marks) from its `adjustDamage armorCost` steps, keyed like v1 (a core
 * track or a character pool ID), in step order.
 */
export function v2Costs(scope: V2Scope, v2: V2Mitigation, damage: DamageEvent): { cost: Record<string, number>; armorCost: Record<string, number> } {
  const cost: Record<string, number> = {};
  const armorCost: Record<string, number> = {};
  v2.rule!.steps.forEach((step, index) => {
    if (step.type === 'spend') {
      const key = resourceKey(v2.source!, step.resource);
      cost[key] = (cost[key] ?? 0) + number(scope, v2, step.amount, index, 'amount', damage);
    } else if (step.type === 'adjustDamage' && step.operation === 'armorCost' && step.resource) {
      const key = resourceKey(v2.source!, step.resource);
      armorCost[key] = (armorCost[key] ?? 0) + number(scope, v2, step.amount!, index, 'amount', damage);
    }
  });
  return { cost, armorCost };
}

/** The `use` steps of the option: each counter of its source and its reset period. */
export function v2Uses(scope: V2Scope, v2: V2Mitigation): { key: string; counter: string; max: number; used: number; per: string }[] {
  return v2.rule!.steps.flatMap(step => {
    if (step.type !== 'use') return [];
    const uses = counterUses(scope.ctx, v2.source!, step.counter);
    if (!uses.ok) throw new Error(uses.diagnostic.message);
    return [{ key: `${v2.source!.key}#${step.counter}`, counter: step.counter, max: uses.max, used: uses.used, per: uses.per }];
  });
}

/**
 * Why the option cannot be chosen before the damage is computed (v1 `mitigationBlocker`), reading its steps in order: an
 * exhausted `use`, a false `require` (its `unavailable` message) and a `spend` of a pool no active source defines. Its
 * `require` steps see the damage type and amount entered, with `severity` and `markedHp` 0.
 */
export function v2Blocker(scope: V2Scope, v2: V2Mitigation, damage: DamageEvent): string | null {
  if (v2.problem) return v2.problem;
  try {
    for (const [index, step] of v2.rule!.steps.entries()) {
      if (step.type === 'use') {
        const uses = counterUses(scope.ctx, v2.source!, step.counter);
        if (!uses.ok) return uses.diagnostic.message;
        if (uses.used >= uses.max) return noUsesLeftText(uses.per);
      } else if (step.type === 'require') {
        const result = ruleValue(scope.ctx, v2.source!, v2.rule!, step.when, `${pointer(v2)}/steps/${index}/when`, 'boolean', eventData(damage));
        if (!result.ok) return result.diagnostic.message;
        if (!result.value) return step.unavailable.replaceAll('{source}', v2.source!.name);
      } else if (step.type === 'spend') {
        const key = resourceKey(v2.source!, step.resource);
        if (!(CORE_COSTS as readonly string[]).includes(key) && !scope.ctx.queries?.hasPool?.(key)) return `Resource unavailable: ${key}`;
      }
    }
  } catch (error) {
    return (error as Error).message;
  }
  return null;
}

/** The label of a character pool an active v2 source shares (`resource {pool}`), for cost lines and blockers. */
export function v2PoolLabel(scope: V2Scope, pool: string): string | undefined {
  for (const source of scope.sources) {
    if (source.inactive) continue;
    for (const rule of source.automation.rules)
      for (const step of rule.trigger.type === 'passive' ? rule.steps : [])
        if (step.type === 'resource' && step.pool === pool) return step.label;
  }
  return undefined;
}

/** Spends one use of each counter, writing the source's saved v2 state as the runtime's `use` step does. */
export function spendV2Use(c: CharacterSheet, source: RuntimeSource, counter: string, used: number, per: string): void {
  const state = c.automationState ??= { version: 1, sources: {} };
  const record = state.sources[source.key] ??= { source: { kind: source.kind, name: source.name.slice(0, 1024) } };
  (record.counters ??= {})[counter] = { used: used + 1, per: per as never };
}

export { STATIC as staticDamage };
