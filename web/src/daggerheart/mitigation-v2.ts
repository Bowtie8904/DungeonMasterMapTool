// Task L1: incoming-damage mitigation of automation v2 sources. A v2 source's `damage.before` rules are its mitigation
// options. Damage resolution stays code-owned (damage.ts): it reads each rule's steps as declarations in v1's stages, so
// a converted option resolves through exactly the arithmetic of its v1 original. Contract: "Incoming damage and
// mitigation (L1)" in docs/AUTOMATION_V2_SCHEMA.md.

import type { CharacterSheet } from './data';
import type { MitigationOption, MitigationWhen } from './damage';
import { noUsesLeftText } from './engine';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import { counterUses, poolDeclarations, ruleCondition, ruleValue, type RuntimeContext, type RuntimeSource } from '../automation-v2/runtime';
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
