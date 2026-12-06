// Declarations owned by the roll, damage, rest or passive pipelines: a run emits them with their values evaluated, and the
// pipeline that reads them applies them.

import { EffectRef, toJson } from '../../evaluate';
import { TRAITS, type Dice, type NumberValue, type Step } from '../../schema';
import { MAX_DICE, MAX_SIDES, type Operation, type Frame } from '../context';
import type { Execution } from '../execution';
import { resourceHandle } from './resources';

/** The pipeline declarations by step type; each emits its operation with evaluated values. */
type Declaration<T extends Step['type']> = (ex: Execution, frame: Frame, step: Extract<Step, { type: T }>, path: string) => void;

type PipelineStep = 'modify' | 'grant' | 'experienceCost' | 'outgoingDamage' | 'experienceRefund' | 'rollModifier' | 'rollOutcome'
  | 'rollTrait' | 'rollDifficulty' | 'dualityDice' | 'adjustDamage' | 'damageGate' | 'damageRules' | 'weaponProfile' | 'generatedWeapon'
  | 'rollReward' | 'reloading' | 'weaponRestriction' | 'attach' | 'restConfig' | 'deathMove' | 'tokenLight' | 'tokenMovement' | 'tokenAppearance'
  | 'counterMax' | 'entityPool' | 'helpDie' | 'helpExperiences' | 'helpEvasion' | 'form' | 'formWaiver'
  | 'tagTeamBonus' | 'tagTeamWay';

/** A dice value with its count and sides checked against the runtime's limits. */
function evaluatedDice(ex: Execution, frame: Frame, value: Dice, at: string): { count: number; sides: number; bonus?: number } {
  return { count: ex.integer(frame, value.count, `${at}/count`, 0, MAX_DICE),
    sides: ex.integer(frame, value.sides, `${at}/sides`, 1, MAX_SIDES),
    ...value.bonus !== undefined && { bonus: ex.number(frame, value.bonus, `${at}/bonus`) } };
}

/** `{[field]: value}` with the value evaluated, or nothing when the step leaves the field out. */
function optionalNumber(ex: Execution, frame: Frame, path: string, field: string, value: NumberValue | undefined): Record<string, number> {
  return value === undefined ? {} : { [field]: ex.number(frame, value, `${path}/${field}`) };
}

/** A step the run emits unchanged (with its source), for the pipeline or the host that reads it. */
function copied(ex: Execution, frame: Frame, step: Step): void {
  ex.emit({ ...structuredClone(step) as unknown as Operation, source: frame.source.key });
}

function grant(ex: Execution, frame: Frame, step: Extract<Step, { type: 'grant' }>, path: string): void {
  // A recorded permanent grant names the permanent effect of the actor that records its reversal.
  let record: EffectRef | undefined;
  if (step.record !== undefined) {
    const value = ex.value(frame, step.record, `${path}/record`);
    if (!(value instanceof EffectRef) || value.holder !== ex.ctx.actor)
      ex.fail(frame, `${path}/record`, 'value', 'A permanent grant is recorded on an effect of the acting character');
    record = value;
  }
  const amount = record ? ex.integer(frame, step.amount, `${path}/amount`, 1, 100) : ex.number(frame, step.amount, `${path}/amount`);
  ex.emit({ type: 'grant', source: frame.source.key, stat: step.stat, lifetime: step.lifetime, amount,
    ...record && { holder: record.holder, effect: record.id } });
}

function outgoingDamage(ex: Execution, frame: Frame, step: Extract<Step, { type: 'outgoingDamage' }>, path: string): void {
  const source = frame.source.key;
  if (frame.depth !== 1 || ex.operations.some(operation => operation.type === 'outgoingDamage' && operation.source === source))
    ex.fail(frame, path, 'value', 'One outgoingDamage step is allowed directly in a before-roll rule');
  const { linkedDamage, rerollBelow, ...settings } = step;
  ex.emit({ ...structuredClone(settings) as unknown as Operation, source,
    ...linkedDamage !== undefined && { linkedDamage: ex.number(frame, linkedDamage, `${path}/linkedDamage`) },
    // The damage dice below this value are rerolled once by the host (`damageRules.rerollBelow`).
    ...rerollBelow !== undefined && { rerollBelow: ex.integer(frame, rerollBelow, `${path}/rerollBelow`, 0, MAX_SIDES) } });
}

function experienceRefund(ex: Execution, frame: Frame, step: Extract<Step, { type: 'experienceRefund' }>, path: string): void {
  const pool = evaluatedDice(ex, frame, step.dice, `${path}/dice`);
  const match = typeof step.diceText === 'string' && /^(\d*)d(\d+)([+-]\d+)?$/i.exec(step.diceText.trim());
  if (frame.depth !== 1 || !match || Number(match[1] || 1) !== pool.count || Number(match[2]) !== pool.sides
      || Number(match[3] ?? 0) !== (pool.bonus ?? 0) || !Number.isFinite(step.min))
    ex.fail(frame, path, 'value', 'Experience refund dice and label must describe the same literal pool');
  ex.emit({ type: 'experienceRefund', source: frame.source.key, dice: pool, diceText: step.diceText, min: step.min });
}

function rollModifier(ex: Execution, frame: Frame, step: Extract<Step, { type: 'rollModifier' }>, path: string): void {
  // A before-roll modifier reads the roll's pre-payment snapshot, so its own option's costs do not change its value.
  ex.evaluationState = frame.trigger?.type === 'roll' && frame.trigger.phase === 'before' ? ex.ctx.rollSnapshot : undefined;
  try {
    ex.emit({ type: 'rollModifier', source: frame.source.key, ...optionalNumber(ex, frame, path, 'value', step.value),
      // Subtracted dice (a penalty die) stay marked, so the roll owner writes them as a negative dice term.
      ...step.dice && { dice: { ...evaluatedDice(ex, frame, step.dice, `${path}/dice`), ...step.dice.subtract && { subtract: true } } },
      // The roll owner marks the contribution's dice as dice of this pool.
      ...step.diceResource !== undefined && { diceResource: step.diceResource } });
  } finally { ex.evaluationState = undefined; }
}

function rollTrait(ex: Execution, frame: Frame, step: Extract<Step, { type: 'rollTrait' }>, path: string): void {
  const trait = ex.value(frame, step.trait, `${path}/trait`);
  if (typeof trait !== 'string' || !(TRAITS as readonly string[]).includes(trait))
    ex.fail(frame, `${path}/trait`, 'value', 'rollTrait must evaluate to a trait name');
  ex.emit({ type: 'rollTrait', source: frame.source.key, trait });
}

function dualityDice(ex: Execution, frame: Frame, step: Extract<Step, { type: 'dualityDice' }>, path: string): void {
  // After a roll, swap/bonus/reroll change the posted Duality dice, which the host applies; a roll without Duality dice fails here.
  if (frame.trigger?.type === 'roll' && frame.trigger.phase === 'after' && step.operation !== 'repeat' && !ex.eventRoll(frame)?.data.hasDuality)
    ex.fail(frame, path, 'dice', `${step.operation} changes the Duality dice, and this roll has none`);
  if (step.operation === 'repeat' && step.die === 'duality' && frame.trigger?.type === 'roll' && !ex.eventRoll(frame)?.data.hasDuality)
    ex.fail(frame, path, 'dice', 'Only a Duality roll can be repeated');
  const value = step.value === undefined ? undefined : ex.number(frame, step.value, `${path}/value`);
  if (step.operation === 'bonus' && frame.trigger?.type === 'roll' && frame.trigger.phase === 'after'
      && (!Number.isInteger(value) || value! < 1 || value! > 100))
    ex.fail(frame, `${path}/value`, 'range', 'A Duality die bonus after the roll must be a whole number from 1 to 100');
  ex.emit({ ...structuredClone(step) as unknown as Operation, source: frame.source.key, ...value !== undefined && { value } });
}

function generatedWeapon(ex: Execution, frame: Frame, step: Extract<Step, { type: 'generatedWeapon' }>, path: string): void {
  const { steps, ...weapon } = step;
  ex.emit({ ...structuredClone(weapon) as unknown as Operation, source: frame.source.key });
  // Its own modifiers apply while it is the character's active weapon.
  if (steps && ex.ctx.generatedWeapon === step.name)
    for (const [i, modify] of steps.entries()) {
      if (modify.type !== 'modify') ex.fail(frame, `${path}/steps/${i}`, 'context', 'A generated weapon applies only modify steps');
      emitDeclaration(ex, frame, modify, `${path}/steps/${i}`);
    }
}

const DECLARATIONS: { readonly [T in PipelineStep]: Declaration<T> } = {
  modify: (ex, frame, step, path) =>
    ex.emit({ type: 'modify', source: frame.source.key, stat: step.stat, value: ex.number(frame, step.value, `${path}/value`) }),
  grant,
  experienceCost: (ex, frame, step, path) => {
    if (frame.depth !== 1 || step.resource !== 'stress' || !Number.isFinite(step.multiplier)
        || ex.operations.some(operation => operation.type === 'experienceCost'))
      ex.fail(frame, path, 'value', 'One Experience replacement needs Stress and a finite multiplier');
    ex.emit({ type: 'experienceCost', source: frame.source.key, resource: step.resource, multiplier: step.multiplier });
  },
  outgoingDamage,
  experienceRefund,
  rollModifier,
  rollOutcome: (ex, frame, step) => ex.emit({ type: 'rollOutcome', source: frame.source.key, outcome: step.outcome }),
  rollTrait,
  rollDifficulty: (ex, frame, step, path) =>
    ex.emit({ type: 'rollDifficulty', source: frame.source.key, value: ex.number(frame, step.value, `${path}/value`) }),
  dualityDice,
  adjustDamage: (ex, frame, step, path) => ex.emit({ type: 'adjustDamage', source: frame.source.key, operation: step.operation,
    ...optionalNumber(ex, frame, path, 'amount', step.amount),
    ...step.resource !== undefined && { resource: toJson(resourceHandle(ex, frame, step.resource, `${path}/resource`)) } }),
  damageRules: (ex, frame, step, path) => ex.emit({ ...structuredClone(step) as unknown as Operation, source: frame.source.key,
    ...optionalNumber(ex, frame, path, 'extraDice', step.extraDice), ...optionalNumber(ex, frame, path, 'dropLowest', step.dropLowest) }),
  weaponProfile: (ex, frame, step, path) => ex.emit({ ...structuredClone(step) as unknown as Operation, source: frame.source.key,
    damage: evaluatedDice(ex, frame, step.damage, `${path}/damage`) }),
  generatedWeapon,
  rollReward: (ex, frame, step) => ex.emit({ type: 'rollReward', source: frame.source.key, ...step.hope !== undefined && { hope: step.hope },
    ...step.stress !== undefined && { stress: step.stress }, ...step.instead && { instead: true } }),
  reloading: (ex, frame, step, path) => ex.emit({ ...structuredClone(step) as unknown as Operation, source: frame.source.key,
    dice: evaluatedDice(ex, frame, step.dice, `${path}/dice`) }),
  // Read by `transform` steps from the declaring source, never folded.
  form: (ex, frame, step) => ex.emit({ type: 'form', source: frame.source.key, group: step.group, name: step.name }),
  formWaiver: (ex, frame, step) => ex.emit({ type: 'formWaiver', source: frame.source.key, group: step.group, forms: [...step.forms] }),
  damageGate: copied, weaponRestriction: copied, attach: copied, restConfig: copied, deathMove: copied, tokenLight: copied,
  tokenMovement: copied, tokenAppearance: copied, counterMax: copied, entityPool: copied, helpDie: copied, helpExperiences: copied, helpEvasion: copied,
  tagTeamBonus: copied, tagTeamWay: copied,
};

/** Emits a step whose effect is owned by the roll, damage, rest or passive pipeline, with its values evaluated. */
export function emitDeclaration(ex: Execution, frame: Frame, step: Step, path: string): undefined {
  const declaration = Object.hasOwn(DECLARATIONS, step.type) ? DECLARATIONS[step.type as PipelineStep] as Declaration<PipelineStep> : undefined;
  if (!declaration) return unsupportedStep(ex, frame, step, path);
  declaration(ex, frame, step as Extract<Step, { type: PipelineStep }>, path);
  return undefined;
}

/** A step no run supports: a declaration only the sheet or the host reads, or an unknown type. */
export function unsupportedStep(ex: Execution, frame: Frame, step: Step, path: string): never {
  return ex.fail(frame, path, 'unsupported', `Unsupported step type "${(step as { type: unknown }).type}"`);
}

/** Read by the rest resolution without running the rule; a passive run emits it like the other declarations. */
export function restConfigStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'restConfig' }>, path: string): undefined {
  if (frame.trigger?.type !== 'event' && frame.trigger?.type !== 'action') return emitDeclaration(ex, frame, step, path);
  return undefined;
}
