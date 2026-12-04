// Task L1: incoming-damage mitigation of automation v2 sources. A v2 source's `damage.before` rules are its mitigation
// options. Damage resolution stays code-owned (damage.ts): it reads each rule's steps as declarations in v1's stages, so
// a converted option resolves through exactly the arithmetic of its v1 original. Contract: "Incoming damage and
// mitigation (L1)" in docs/AUTOMATION_V2_SCHEMA.md.

import { randomId } from '../random-id';
import { formatText } from './texts';
import { sharedText } from './text-catalog';
import type { CharacterSheet, InventoryItem } from './data';
import type { CountedRoll, ListedOption, MitigationWhen } from './damage';
import { armorOverflowHope, noUsesLeftText, syncEffectDependencies, type DiceRoll } from './engine';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import { ruleText, stepText } from '../automation-v2/required-texts';
import { counterUses, fillBoundTexts, isSourcePoolKey, plainRoll, poolDeclarations, resolvePool, ruleBindings, ruleCollect, ruleCondition, ruleReport,
  ruleValue, sourcePoolLabel, type RuntimeContext, type RuntimeSource } from '../automation-v2/runtime';
import type { RuntimeValue } from '../automation-v2/evaluate';
import type { Automation, NumberValue, ResourceRef, Rule, Step } from '../automation-v2/schema';

/** The core tracks a v1 mitigation cost names directly; every other key is a character pool. */
const CORE_COSTS = ['hp', 'stress', 'hope', 'armor'] as const;

/** The damage a mitigation is evaluated against: the `event.damage` scope of a `damage.before` rule. */
export interface DamageEvent { amount: number; severity: number; markedHp: number; type: 'physical' | 'magic';
  /** Task L3: the HP the damage would mark without the option; 0 until the damage is resolved (see `AppliedDamage`). */
  markedHpWithout: number }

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

const eventData = (damage: object) => ({ damage: { ...damage } });
const STATIC = (type: DamageEvent['type'] = 'physical', amount = 0): DamageEvent => ({ amount, severity: 0, markedHp: 0, type, markedHpWithout: 0 });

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
    if (!condition.ok) return [{ source, rule, problem: `${ruleText(rule, 'label')}: ${condition.diagnostic.message}` }];
    return condition.value ? [{ source, rule }] : [];
  });
}

type Results = Readonly<Record<string, RuntimeValue>>;

function number(scope: V2Scope, v2: V2Mitigation, value: NumberValue, index: number, field: string, damage: DamageEvent, results?: Results): number {
  return numberAt(scope, v2, value, `${pointer(v2)}/steps/${index}/${field}`, damage, results);
}

function numberAt(scope: V2Scope, v2: V2Mitigation, value: NumberValue, path: string, damage: object, results?: Results): number {
  if (typeof value === 'number') return value;
  const result = ruleValue(scope.ctx, v2.source!, v2.rule!, value, path, 'number', eventData(damage), results);
  if (!result.ok) throw new Error(result.diagnostic.message);
  return result.value as number;
}

function pointer(v2: V2Mitigation): string {
  const index = v2.source!.automation.rules.indexOf(v2.rule!);
  return index < 0 ? '' : `/rules/${index}`;
}

/** The character-pool ID a resource reference of the rule's source names (a declared shared pool or a binding). */
function resourceKey(scope: V2Scope, source: RuntimeSource, ref: ResourceRef): string {
  if ('track' in ref) return ref.track;
  if ('resource' in ref) {
    const pools = poolDeclarations(source.automation);
    const pool = [...pools.shared, ...pools.bound].find(entry => entry.id === ref.resource)?.pool;
    // A borrowed card's pools are stored under its prefix (the pool scope of the source).
    return pool === undefined ? ref.resource : resolvePool(scope.sources, source, pool).key;
  }
  throw new Error('A mitigation cost needs a core track or a resource of its source, not an expression');
}

type Adjust = Extract<Step, { type: 'adjustDamage' }>;

/**
 * The option in v1's shape for the code-owned arithmetic of `computeDamage`: the stage gates (`damageGate`) and the
 * adjustments (`adjustDamage`) evaluated against `damage`. Costs are left out (see `v2Costs`). Task L2b: the dialog controls
 * (`requestAmount` is v1's `quantity`, `choose` its `recoveryChoice`), the dice flags (`hidden`, `post`), the Fear the host grants
 * (`changeFear`) and the item to consume are read here too; `quantity` is the amount the player chose for a rule that asks for one.
 * Throws an `Error` naming the problem when a value cannot be evaluated or the rule declares an adjustment twice.
 */
export function v2Option(scope: V2Scope, v2: V2Mitigation, damage: DamageEvent, quantity = 1): ListedOption {
  const rule = v2.rule!;
  const trigger = rule.trigger.type === 'event' ? rule.trigger : undefined;
  const option: ListedOption = { id: rule.id, label: ruleText(rule, 'label'),
    ...rule.description !== undefined && { description: rule.description },
    ...rule.texts !== undefined && { texts: rule.texts },
    ...trigger?.activation !== 'optional' && { passive: true },
    ...trigger?.defaultOn && { defaultOn: true } };
  const when: MitigationWhen = {};
  const seen = new Set<string>();
  const results: Record<string, RuntimeValue> = {};
  const once = (what: string) => {
    if (seen.has(what)) throw new Error(`${option.label}: ${what} is declared twice`);
    seen.add(what);
  };
  rule.steps.forEach((step, index) => {
    // Task J2: the companion takes the hit (v1 `companionIntercept`, `companionArmored`); its blockers are the rule's requires.
    if (step.type === 'companionIntercept') {
      once('companionIntercept');
      option.companionIntercept = true;
      // Task TX3c: the confirmation the damage dialog asks, the step's own text.
      option.interceptConfirm = stepText(step, 'confirm');
      if (step.armored) option.companionArmored = true;
      return;
    }
    const unreadable = consequenceProblem(step);
    if (unreadable) throw new Error(`${option.label}: ${unreadable}`);
    if (step.type === 'requestAmount') {
      // Task L2b: v1 `quantity`. The player picks 1 to `max` uses; costs, reductions and dice scale with the amount.
      once('requestAmount');
      if (step.min !== 1 || typeof step.max !== 'number')
        throw new Error(`${option.label}: the damage dialog asks for a quantity from 1 to a fixed maximum`);
      option.quantity = true;
      option.quantityLimit = step.max;
      option.quantityPrompt = step.prompt;
      option.quantityCostSuffix = step.costSuffix ?? '';
      results[step.as] = quantity;
      return;
    }
    if (step.type === 'choose') {
      // Task L2b: v1 `recoveryChoice`. The dialog offers the options and passes the selection (`DamageInput.recovery`) on.
      once('choose');
      if (!step.options?.length || step.min !== 1 || step.max !== 1 || !step.inline)
        throw new Error(`${option.label}: the damage dialog offers an inline choice of explicit options with exactly one selection`);
      let defaultId: string | undefined;
      const fallback = step.inline.default;
      if (typeof fallback === 'string') defaultId = fallback;
      else if (fallback !== undefined) {
        const result = ruleValue(scope.ctx, v2.source!, v2.rule!, fallback, `${pointer(v2)}/steps/${index}/inline/default`, 'string', eventData(damage));
        if (!result.ok) throw new Error(result.diagnostic.message);
        defaultId = result.value as string;
      }
      option.recoveryChoice = true;
      option.choice = { prompt: step.prompt, options: step.options.map(({ id, label }) => ({ id, label })),
        ...step.inline.ariaLabel !== undefined && { ariaLabel: step.inline.ariaLabel }, ...defaultId !== undefined && { defaultId } };
      return;
    }
    if (step.type === 'consumeItem') {
      once('consumeItem');
      if (step.amount !== 1) throw new Error(`${option.label}: the damage resolution consumes one item`);
      option.consumeItem = true;
      return;
    }
    if (step.type === 'changeFear') {
      // The host grants the Fear with the damage (v1 `giveFear`); the browser only declares it.
      once('changeFear');
      const fear = number(scope, v2, step.amount, index, 'amount', damage, results);
      if (step.operation !== 'gain' || !Number.isInteger(fear) || fear < 1)
        throw new Error(`${option.label}: the damage resolution grants a whole number of Fear`);
      option.giveFear = fear;
      return;
    }
    if (step.type === 'damageDice') {
      once('damageDice');
      // Task L2a: v1 `roll`. The resolution rolls the dice at its stage (computeDamage `hits`); the count is read there with the
      // HP that stage counts as `event.damage.markedHp` (v1 `count: "hp"`).
      const count = (markedHp: number) => number(scope, v2, step.dice.count, index, 'dice/count', { ...damage, markedHp }, results);
      count(damage.markedHp);
      const roll: CountedRoll = { sides: number(scope, v2, step.dice.sides, index, 'dice/sides', damage, results), countAt: count,
        ...step.success !== undefined && { success: step.success }, ...step.each !== undefined && { each: step.each } };
      option.roll = roll;
      if (step.hidden) option.hiddenRoll = true;
      if (step.post) option.reportRoll = true;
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
        case 'marksHp': option.marksHp = true; break;
        // Task L2c: the option keeps its effect (v1 `preserveEffect`, `preserveAfterIncomingDamage`).
        case 'preserveOnHp': option.preserveOnHp = true; break;
        case 'preserveOnDamage': option.preserveOnDamage = true; break;
      }
      return;
    }
    if (step.type !== 'adjustDamage' || step.operation === 'armorCost') return;
    const operation: Adjust['operation'] = step.operation;
    once(operation === 'markedHp' ? 'hp' : operation === 'anyArmorSlots' ? 'armorSlots' : operation);
    const amount = () => number(scope, v2, step.amount!, index, 'amount', damage, results);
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
      case 'markStress': option.markStress = amount(); break;
    }
  });
  if (Object.keys(when).length) option.when = when;
  return option;
}

/**
 * The step types the damage resolution reads as declarations at its stages (L1's, L2a's dice and L2b's dialog controls, Fear and
 * item), before the consequences below.
 */
const DECLARATIONS = new Set<Step['type']>(['use', 'require', 'spend', 'damageGate', 'adjustDamage', 'damageDice', 'requestAmount',
  'choose', 'changeFear', 'consumeItem', 'companionIntercept']);

/**
 * Task L2a: why the damage resolution cannot read a step of a `damage.before` rule, or undefined. Besides the declarations, it
 * applies these consequences after the damage, in step order: `applyEffect` and `removeEffect` on the damaged character, `change`
 * (Hope gained, Stress cleared, or a pool the source declares gained or cleared), `roll`, `report`, `branch` and (task L2b) a
 * `forEach` that only collects values. Any other step, or one of these with a target, is listed as the option's problem instead of
 * being skipped.
 */
function consequenceProblem(step: Step): string | undefined {
  if (DECLARATIONS.has(step.type)) {
    if (step.type === 'damageDice' && step.dice.bonus !== undefined) return 'the damage resolution cannot add a bonus to mitigation dice';
    return undefined;
  }
  switch (step.type) {
    case 'applyEffect': return step.target === undefined ? undefined : 'the damage resolution applies effects only to the damaged character';
    case 'removeEffect': return step.target === undefined ? undefined : 'the damage resolution removes effects only from the damaged character';
    case 'change': {
      const track = 'track' in step.resource ? step.resource.track : undefined;
      const ok = step.target === undefined && (track === undefined ? 'resource' in step.resource && step.operation !== 'set' && step.operation !== 'mark'
        : track === 'hope' ? step.operation === 'gain' && step.amount !== 'all'
          : (track === 'stress' || track === 'armor') && step.operation === 'clear');
      return ok ? undefined : 'the damage resolution can only gain Hope or clear Stress or Armor Slots of the character, or gain or clear a pool the source declares';
    }
    case 'roll': case 'report': return undefined;
    case 'forEach': return step.steps.length || step.collect === undefined || step.as === undefined
      ? 'the damage resolution applies only a forEach that collects values and has no steps' : undefined;
    case 'branch': return [...step.then, ...step.else ?? []].map(consequenceProblem).find(problem => problem !== undefined);
    default: return `the damage resolution cannot apply a ${step.type} step`;
  }
}

/** The steps the damage resolution applies after the damage (see `consequenceProblem`). */
export function hasV2Consequences(v2: V2Mitigation): boolean {
  return !!v2.rule?.steps.some(step => !DECLARATIONS.has(step.type));
}

/**
 * Task L2b: whether the option changes something the host settles from the option's fields when it resolves the damage (v1
 * `clearStress`: the host recomputes Stress and Hope), so the dialog commits through the host (see `MitigationRules.legacyOption`).
 */
export function v2ClearsStress(v2: V2Mitigation): boolean {
  return !!v2.rule?.steps.some(step => step.type === 'change' && 'track' in step.resource && step.resource.track === 'stress');
}

/** What a mitigation's consequences see as the damage (`event.damage`) once it is resolved. */
export interface AppliedDamage { amount: number; severity: number; markedHp: number; type: DamageEvent['type'];
  /** The faces the resolution counted for the option's `damageDice`, if it rolled them. */
  faces?: readonly number[];
  /** The amount the player chose for the option's `requestAmount` (1 without one) and the dialog's recovery selection. */
  quantity?: number;
  recovery?: string;
  /** Task L2c: in a `damage.after` rule, the Armor Slots the damage and its costs marked. */
  armorMarked?: number;
  /**
   * Task L3: in a `damage.before` rule, the HP the damage would mark (after replacements) without this option, with the other
   * applied options and the same dice; 0 for a negated damage, and when the rule does not read it.
   */
  markedHpWithout?: number }

/**
 * Task L2a: applies the consequence steps of an applied v2 mitigation to the sheet after the damage, in step order, and returns the
 * report lines (v1 applied `effect`, `storeRoll`, `storeDamage`, `endEffect` and `followUp` at the same point of `applyDamage`).
 * `event.damage` is the resolved damage: `amount` the damage entered, `severity` the final severity (0 when negated), `markedHp` the
 * HP the damage marks (after replacements, as the `damage.after` event reads it; task L2b, v1's `hp`) and `type`. A `damageDice`
 * step's `as` is the dice the resolution counted; a `roll` step rolls with the dialog's dice; `requestAmount` and `choose` bind the
 * dialog's quantity and selection. Throws an `Error` naming the problem when a value cannot be evaluated; `damage.ts` checks that on
 * a copy of the sheet before it applies anything.
 */
export function applyV2Consequences(c: CharacterSheet, v2: V2Mitigation, damage: AppliedDamage, roll: DiceRoll): string[] {
  const rule = v2.rule!;
  const label = ruleText(rule, 'label');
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
  const event = { damage: { amount: damage.amount, severity: damage.severity, markedHp: damage.markedHp, type: damage.type,
    ...damage.armorMarked !== undefined && { armorMarked: damage.armorMarked },
    ...damageBefore(rule) && { markedHpWithout: damage.markedHpWithout ?? 0 } } };
  // Task L2c: the Overflowing lines of Armor clears, after the rule's own lines (v1 reported them after the clear's line).
  const overflow: (string | null)[] = [];
  const problem = (result: { ok: false; diagnostic: { message: string } }) => new Error(`${label}: ${result.diagnostic.message}`);
  const num = (value: NumberValue, path: string): number => numberAt(current(), { source, rule }, value, path, event.damage, results);
  let rolls = 0;
  const run = (steps: readonly Step[], base: string): void => steps.forEach((step, index) => {
    const at = `${base}/${index}`;
    switch (step.type) {
      case 'damageDice':
        if (step.as !== undefined) results[step.as] = plainRoll(`mitigation-${++rolls}`, damage.faces ?? [],
          num(step.dice.sides, `${at}/dice/sides`), source.name);
        return;
      case 'requestAmount':
        results[step.as] = damage.quantity ?? 1;
        return;
      case 'choose':
        results[step.as] = Object.freeze([damage.recovery ?? step.options?.[0]?.id ?? '']);
        return;
      case 'applyEffect': {
        const { bindings: values, duration, ...definition } = structuredClone(step.effect);
        let params: Record<string, unknown> = {};
        if (values !== undefined) {
          const result = ruleBindings(current().ctx, source, rule, values, `${at}/effect/bindings`, event, results);
          if (!result.ok) throw problem(result);
          params = result.value;
          // Task I7 and Z3: its text, name and own rule labels and descriptions are filled from the bindings.
          fillBoundTexts(definition, params);
        }
        // Task J5: locked HP is evaluated as the effect is applied.
        if (definition.lockedHp !== undefined) {
          const locked = num(definition.lockedHp, `${at}/effect/lockedHp`);
          if (!Number.isInteger(locked) || locked < 1 || locked > 1000) throw new Error(`${source.name}: locked HP is a whole number from 1 to 1000`);
          definition.lockedHp = locked;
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
        c.effects.push({ ...definition, id: randomId(), until: duration, source: source.name, sourceKey: source.key,
          params } as unknown as CharacterSheet['effects'][number]);
        syncEffectDependencies(c);
        changed();
        return;
      }
      case 'removeEffect':
        // Task Z3: an effect's own option ends that effect instance itself (an option a held effect offers).
        if (step.self) {
          if (!source.key.startsWith('effect:')) throw new Error(`${source.name}: only an effect's own option can end the effect itself`);
          c.effects = c.effects.filter(effect => isProtected(effect) || `effect:${effect.id}` !== source.key);
          changed();
          return;
        }
        c.effects = c.effects.filter(effect => isProtected(effect) || effectKey(effect) !== step.key
          || step.fromSource && effect.sourceKey !== source.key);
        changed();
        return;
      case 'change': {
        if (step.amount === 'all' && step.operation === 'gain') throw new Error(`${label}: a gain is a number, not "all"`);
        const requested = step.amount === 'all' ? 'all' : num(step.amount, `${at}/amount`);
        if (requested !== 'all' && (!Number.isInteger(requested) || requested < 0))
          throw new Error(`${label}: a change is a whole number that is not negative`);
        let actual: number;
        if ('track' in step.resource) {
          // v1 gained Hope up to the Hope slots and cleared at most the marked Stress.
          if (step.resource.track === 'hope') {
            actual = Math.min(requested as number, Math.max(0, c.hope.slots - c.hope.on));
            c.hope.on += actual;
          } else if (step.resource.track === 'armor') {
            // Task L2c: v1's Armor clear (Valor-Touched): at most the marked slots; the equipped armor's Overflowing (v1
            // `overflowHope`) gains Hope when the clear asks for more, as every v1 Armor clear does.
            actual = requested === 'all' ? c.armorTrack.on : Math.min(requested, c.armorTrack.on);
            c.armorTrack.on -= actual;
            overflow.push(armorOverflowHope(c, requested === 'all' ? actual : requested, actual));
          } else {
            actual = requested === 'all' ? c.stress.on : Math.min(requested, c.stress.on);
            c.stress.on -= actual;
          }
        } else {
          // v1 `storeDamage`/`gainTokens`/`destroyResourceOnMax` changed a character pool the source declares (a bound or
          // source-local resource is not read); a maximum clamps a gain as v1 clamped a gained token.
          const id = (step.resource as { resource: string }).resource;
          // Task Z1: a mirror of the applying character's pool can only be cleared (v1 `destroyResourceOnMax` of a talisman's
          // tokens); the host applies the drop to that character's pool.
          const sourceBound = poolDeclarations(source.automation).bound.find(binding => binding.id === id && binding.actor === 'source'
            && binding.access === 'write');
          if (sourceBound) {
            if (step.operation !== 'clear') throw new Error(`${label}: the damage resolution can only clear the pool of the character that applied the effect`);
            const key = resourceKey(current(), source, step.resource);
            const before = c.resources?.[key] ?? 0;
            const next = requested === 'all' ? 0 : before - Math.min(requested as number, before);
            c.resources = { ...c.resources, [key]: next };
            if (step.as !== undefined) results[step.as] = before - next;
            changed();
            return;
          }
          const declared = source.automation.rules.flatMap((item, ruleIndex) => item.trigger.type === 'passive'
            ? item.steps.map((entry, stepIndex) => ({ item, entry, path: `/rules/${ruleIndex}/steps/${stepIndex}` })) : [])
            .find(({ entry }) => entry.type === 'resource' && entry.id === id);
          const resource = declared?.entry;
          if (resource?.type !== 'resource' || resource.pool === undefined || resource.group !== undefined || resource.while !== undefined)
            throw new Error(`${label}: the damage resolution can only change a character pool the source declares without a group`);
          const key = resourceKey(current(), source, step.resource);
          const before = c.resources?.[key] ?? 0;
          let next: number;
          if (step.operation === 'gain') {
            let limit = Number.POSITIVE_INFINITY;
            if (resource.max !== undefined) {
              const max = ruleValue(current().ctx, source, declared!.item, resource.max, `${declared!.path}/max`, 'number');
              if (!max.ok) throw problem(max);
              limit = Math.max(0, max.value as number);
            }
            next = Math.min(limit, before + (requested as number));
          } else next = requested === 'all' ? 0 : before - Math.min(requested as number, before);
          c.resources = { ...c.resources, [key]: next };
          actual = step.operation === 'gain' ? next - before : before - next;
        }
        if (step.as !== undefined) results[step.as] = actual;
        changed();
        return;
      }
      case 'roll': {
        const count = num(step.dice.count, `${at}/dice/count`);
        const sides = num(step.dice.sides, `${at}/dice/sides`);
        const bonus = step.dice.bonus === undefined ? 0 : num(step.dice.bonus, `${at}/dice/bonus`);
        if (!Number.isInteger(count) || count < 0 || count > 1000 || !Number.isInteger(sides) || sides < 2 || sides > 1000)
          throw new Error(`${label}: a roll needs 0-1000 dice of 2-1000 sides`);
        const faces = Array.from({ length: count }, () => roll(`1d${sides}`));
        results[step.as] = plainRoll(`mitigation-${++rolls}`, faces, sides, source.name, 'plain', 'dice', bonus);
        return;
      }
      case 'forEach': {
        const collected = ruleCollect(current().ctx, source, rule, step, at, event, results);
        if (!collected.ok) throw problem(collected);
        results[step.as!] = Object.freeze([...collected.value]);
        return;
      }
      case 'branch': {
        const condition = ruleValue(current().ctx, source, rule, step.condition, `${at}/condition`, 'boolean', event, results);
        if (!condition.ok) throw problem(condition);
        run(condition.value ? step.then : step.else ?? [], `${at}/${condition.value ? 'then' : 'else'}`);
        return;
      }
      case 'report': {
        const result = ruleReport(current().ctx, source, rule, step, at, event, results);
        if (!result.ok) throw problem(result);
        lines.push(result.value);
        return;
      }
      default:
        return;
    }
  });
  run(rule.steps, `${pointer(v2)}/steps`);
  return [...lines, ...overflow.filter((line): line is string => line !== null)];
}

/**
 * Task L2c: applies the `damage.after` rules of a v2 loadout card after the damage (v1 `conditionalDamageRewards`, applied by
 * `applyDamage` in card order after the costs): each automatic rule whose condition holds against the resolved damage
 * (`event.damage {amount, severity, markedHp, type, armorMarked}`, as the effect lifecycle's damage.after) applies its steps as
 * mitigation consequences do (`applyV2Consequences`). A rule that cannot be applied (a value or condition that cannot be evaluated,
 * a step the resolution cannot apply) changes nothing and adds a line naming the problem, so it is never dropped silently.
 */
export function applyV2DamageRules(c: CharacterSheet, automation: Automation, name: string,
  damage: { amount: number; severity: number; markedHp: number; type: DamageEvent['type']; armorMarked: number }, roll: DiceRoll): string[] {
  const rules = automation.rules.filter(rule => rule.trigger.type === 'event' && rule.trigger.event === 'damage.after');
  if (!rules.length) return [];
  const lines: string[] = [];
  for (const rule of rules) {
    const scope = v2Scope(c);
    const source = scope.byAutomation.get(automation);
    if (!source) {
      lines.push(`${name}: this automation v2 source cannot run, so its damage rules were not applied.`);
      return lines;
    }
    if (source.inactive) return lines;
    const unreadable = rule.trigger.type === 'event' && rule.trigger.activation === 'optional' ? 'an optional damage.after rule is not offered'
      : rule.steps.map(consequenceProblem).find(problem => problem !== undefined);
    const holds = unreadable ? undefined : ruleCondition(scope.ctx, source, rule, { damage: { ...damage } });
    if (unreadable || holds && !holds.ok) {
      lines.push(`${name}: ${ruleText(rule, 'label')} was not applied (${unreadable ?? (holds as { diagnostic: { message: string } }).diagnostic.message}).`);
      continue;
    }
    if (!holds!.value) continue;
    const applied: AppliedDamage = { ...damage };
    try {
      // Applied to a copy first, so a step that fails changes nothing.
      applyV2Consequences(structuredClone(c), { source, rule }, applied, () => 1);
    } catch (error) {
      lines.push(`${name}: ${ruleText(rule, 'label')} was not applied (${(error as Error).message}).`);
      continue;
    }
    lines.push(...applyV2Consequences(c, { source, rule }, applied, roll));
  }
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
      const key = resourceKey(scope, v2.source!, step.resource);
      cost[key] = (cost[key] ?? 0) + number(scope, v2, step.amount, index, 'amount', damage);
    } else if (step.type === 'adjustDamage' && step.operation === 'armorCost' && step.resource) {
      const key = resourceKey(scope, v2.source!, step.resource);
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
export function v2Blocker(scope: V2Scope, v2: V2Mitigation, damage: DamageEvent, item?: Pick<InventoryItem, 'qty'>): string | null {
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
        if (!result.value) return formatText(step.unavailable, { source: v2.source!.name });
      } else if (step.type === 'consumeItem') {
        // Task L2b: v1 blocks the option without an item with quantity ("None left").
        if (!item || item.qty <= 0) return sharedText('blocked.noneLeft');
      } else if (step.type === 'spend') {
        const key = resourceKey(scope, v2.source!, step.resource);
        // Task Z1: a mirror of the applying character's pool is the host's; it may hold nothing yet.
        if (!(CORE_COSTS as readonly string[]).includes(key) && !isSourcePoolKey(key) && !scope.ctx.queries?.hasPool?.(key))
          return `Resource unavailable: ${key}`;
      }
    }
  } catch (error) {
    return (error as Error).message;
  }
  return null;
}

/** The label of a character pool an active v2 source shares (`resource {pool}`), for cost lines and blockers. */
export function v2PoolLabel(scope: V2Scope, pool: string): string | undefined {
  // Task Z1: the holder's mirror of the applying character's pool is named by its binding.
  if (isSourcePoolKey(pool)) return sourcePoolLabel(scope.sources.filter(source => !source.inactive), pool);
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
