// Validators of the declarations the roll, damage, rest and passive pipelines read, and of the declarations only the sheet
// and the host read (companion, unarmored base, creation).

import { pointer } from '../../../core/util/json';
import { reject } from '../../diagnostics';
import { HELP_DICE, TRAITS, UNSPENDABLE_TRACKS, type FormStep, type Step, type Trigger } from '../../schema';
import { UNARMORED_CONTEXT, CREATION_CONTEXT, CREATION_CATEGORIES, HELP_MARKER_CONTEXT, TAG_TEAM_CONTEXT, FORM_CONTEXT, ENTITY_POOL_CONTEXT, COMPANION_CONTEXT, COUNTER_MAX_CONTEXT, DAMAGE_AMOUNT, restRule, REST_CONFIG_CONTEXT, INSTEAD_REWARD_CONTEXT } from '../contexts';
import { declarations, type Context, type StepPlace, scopeFor } from '../scope';
import type { Checker } from '../checker';

export function checkModify(v: Checker, step: Extract<Step, { type: 'modify' }>, at: string, context: Context, _place: StepPlace): void {
  v.value(step.value, `${at}/value`, context, 'number');
}

export function checkGrant(v: Checker, step: Extract<Step, { type: 'grant' }>, at: string, context: Context, _place: StepPlace): void {
  v.value(step.amount, `${at}/amount`, context, 'number');
  // A permanent HP or Stress slot grant records its reversal on a permanent effect of the run.
  if (step.record !== undefined) {
    if (step.lifetime !== 'permanent') reject(`${at}/record`, 'context', 'Only a permanent grant has a reversal record');
    if (step.stat !== 'hp' && step.stat !== 'stress')
      reject(`${at}/stat`, 'value', 'A recorded permanent grant adds HP or Stress slots');
    v.value(step.record, `${at}/record`, context, 'effect');
  }
}

export function checkExperienceCost(_v: Checker, _step: Extract<Step, { type: 'experienceCost' }>, at: string, context: Context, place: StepPlace): void {
  if (!place.topLevel || context.trigger?.type !== 'roll' || context.trigger.phase !== 'before'
      || place.siblings.slice(0, place.index).some(previous => previous.type === 'experienceCost'))
    reject(at, 'context', 'One Experience cost replacement is allowed directly in a before-roll rule');
}

export function checkOutgoingDamage(v: Checker, step: Extract<Step, { type: 'outgoingDamage' }>, at: string, context: Context, place: StepPlace): void {
  if (!place.topLevel || context.trigger?.type !== 'roll' || context.trigger.phase !== 'before'
      || place.siblings.slice(0, place.index).some(previous => previous.type === 'outgoingDamage'))
    reject(at, 'context', 'One outgoingDamage step is allowed directly in a before-roll rule');
  const whole = (key: 'proficiency' | 'damageDie', min: number, max: number) => {
    const value = step[key];
    if (value !== undefined && (!Number.isInteger(value) || value < min || value > max))
      reject(`${at}/${key}`, 'bounds', `${key} must be a whole number from ${min} to ${max}`);
  };
  whole('proficiency', 1, 100);
  whole('damageDie', 2, 1000);
  if (step.multiplier !== undefined && step.multiplier !== 2) reject(`${at}/multiplier`, 'value', 'multiplier must be 2');
  if (step.magic !== undefined && step.magic !== true) reject(`${at}/magic`, 'value', 'magic must be true when present');
  if (step.maximizeDie !== undefined && step.maximizeDie !== true) reject(`${at}/maximizeDie`, 'value', 'maximizeDie must be true when present');
  if (step.combo !== undefined && step.combo !== true) reject(`${at}/combo`, 'value', 'combo must be true when present');
  if (step.matchingDice !== undefined && step.matchingDice !== true) reject(`${at}/matchingDice`, 'value', 'matchingDice must be true when present');
  if (step.linkedDamage !== undefined) v.value(step.linkedDamage, `${at}/linkedDamage`, context, 'number');
  if (step.rerollBelow !== undefined) v.value(step.rerollBelow, `${at}/rerollBelow`, context, 'number');
  if (step.critical !== undefined && (step.critical !== true || step.proficiency === undefined))
    reject(`${at}/critical`, 'value', 'critical must be true and requires proficiency');
  if (step.proficiency === undefined && step.damageDie === undefined && step.multiplier === undefined && step.magic === undefined
      && step.maximizeDie === undefined && step.combo === undefined && step.matchingDice === undefined && step.linkedDamage === undefined
      && step.minimumProficiency === undefined && step.rerollBelow === undefined)
    reject(at, 'value', 'outgoingDamage requires at least one setting');
}

export function checkExperienceRefund(v: Checker, step: Extract<Step, { type: 'experienceRefund' }>, at: string, context: Context, place: StepPlace): void {
  if (!place.topLevel || context.trigger?.type !== 'passive')
    reject(at, 'context', 'An Experience refund must be directly in a passive rule');
  v.dice(step.dice, `${at}/dice`, context);
  {
    const match = /^(\d*)d(\d+)([+-]\d+)?$/i.exec(step.diceText.trim());
    if (!match || typeof step.dice.count !== 'number' || typeof step.dice.sides !== 'number'
        || step.dice.bonus !== undefined && typeof step.dice.bonus !== 'number'
        || Number(match[1] || 1) !== step.dice.count || Number(match[2]) !== step.dice.sides
        || Number(match[3] ?? 0) !== (step.dice.bonus ?? 0))
      reject(`${at}/diceText`, 'value', 'Experience refund dice and label must describe the same literal pool');
  }
}

export function checkRollDifficulty(v: Checker, step: Extract<Step, { type: 'rollDifficulty' }>, at: string, context: Context, _place: StepPlace): void {
  v.value(step.value, `${at}/value`, context, 'number');
}

export function checkRollTrait(v: Checker, step: Extract<Step, { type: 'rollTrait' }>, at: string, context: Context, _place: StepPlace): void {
  v.value(step.trait, `${at}/trait`, context, 'string');
}

export function checkDualityDice(v: Checker, step: Extract<Step, { type: 'dualityDice' }>, at: string, context: Context, _place: StepPlace): void {
  const operation = step.operation;
  const needs = (field: 'die' | 'size' | 'value', required: boolean) => {
    if (required && step[field] === undefined) reject(`${at}/${field}`, 'value', `${operation} requires ${field}`);
    if (!required && step[field] !== undefined) reject(`${at}/${field}`, 'value', `${operation} does not accept ${field}`);
  };
  // After a roll, an extra die has the size of the posted Duality die it competes with.
  const afterRoll = context.trigger?.type === 'roll' && context.trigger.phase === 'after';
  needs('size', ['advantageDie', 'disadvantageDie', 'replaceDie', 'helperDie'].includes(operation) || operation === 'extraDie' && !afterRoll);
  // A helper's advantage die is an advantage die size, which the host pools with the roll's own.
  if (operation === 'helperDie' && !(HELP_DICE as readonly number[]).includes(step.size ?? 0))
    reject(`${at}/size`, 'value', 'A helper die is a d4, d6, d8, d10, d12, d20 or d100');
  needs('value', operation === 'bonus');
  needs('die', ['replaceDie', 'extraDie', 'bonus', 'reroll', 'repeat'].includes(operation));
  if (step.die === 'duality' && operation !== 'reroll' && operation !== 'repeat')
    reject(`${at}/die`, 'value', `${operation} requires the Hope or Fear die`);
  if (operation === 'repeat' && step.die === 'fear')
    reject(`${at}/die`, 'value', 'repeat posts a new Hope die or the whole Duality roll again');
  for (const field of ['withAdvantage', 'withDisadvantage'] as const)
    if (step[field] !== undefined && (operation !== 'repeat' || step.die !== 'duality'))
      reject(`${at}/${field}`, 'value', `${field} only applies to a repeat of the whole Duality roll`);
  if (step.withAdvantage && step.withDisadvantage)
    reject(`${at}/withDisadvantage`, 'value', 'A repeat cannot add both an advantage and a disadvantage die');
  if (step.value !== undefined) v.value(step.value, `${at}/value`, context, 'number');
}

export function checkDamageRules(v: Checker, step: Extract<Step, { type: 'damageRules' }>, at: string, context: Context, _place: StepPlace): void {
  if (step.extraDice === undefined && step.dropLowest === undefined && step.maximumOnes === undefined
      && step.proficiencyOnly === undefined && step.onesAs === undefined && step.onesBonus === undefined
      && step.explode === undefined && step.typeChoice === undefined)
    reject(at, 'value', 'damageRules requires at least one rule');
  if (step.extraDice !== undefined) v.value(step.extraDice, `${at}/extraDice`, context, 'number');
  if (step.dropLowest !== undefined) v.value(step.dropLowest, `${at}/dropLowest`, context, 'number');
}

export function checkAdjustDamage(v: Checker, step: Extract<Step, { type: 'adjustDamage' }>, at: string, context: Context, _place: StepPlace): void {
  if (DAMAGE_AMOUNT.has(step.operation) !== (step.amount !== undefined))
    reject(`${at}/amount`, 'value', DAMAGE_AMOUNT.has(step.operation)
      ? `${step.operation} requires amount` : `${step.operation} does not accept amount`);
  if (step.amount !== undefined) v.value(step.amount, `${at}/amount`, context, 'number');
  // An Armor Slot cost names what it charges; no other adjustment has a resource.
  if ((step.operation === 'armorCost') !== (step.resource !== undefined))
    reject(`${at}/resource`, 'value', step.operation === 'armorCost' ? 'armorCost requires resource' : `${step.operation} does not accept resource`);
  if (step.resource !== undefined) {
    v.resource(step.resource, `${at}/resource`, context);
    if ('track' in step.resource && UNSPENDABLE_TRACKS.includes(step.resource.track))
      reject(`${at}/resource/track`, 'resource', 'Scars and permanently marked HP cannot pay a cost');
  }
}

export function checkDamageGate(_v: Checker, step: Extract<Step, { type: 'damageGate' }>, at: string, _context: Context, _place: StepPlace): void {
  if ((step.gate === 'severity') !== (step.severity !== undefined))
    reject(`${at}/severity`, 'value', step.gate === 'severity' ? 'The severity gate requires severity' : `${step.gate} does not accept severity`);
  if ((step.gate === 'minMarkedHp') !== (step.amount !== undefined))
    reject(`${at}/amount`, 'value', step.gate === 'minMarkedHp' ? 'minMarkedHp requires amount' : `${step.gate} does not accept amount`);
}

export function checkWeaponProfile(v: Checker, step: Extract<Step, { type: 'weaponProfile' }>, at: string, context: Context, _place: StepPlace): void {
  v.dice(step.damage, `${at}/damage`, context);
}

export function checkGeneratedWeapon(v: Checker, step: Extract<Step, { type: 'generatedWeapon' }>, at: string, context: Context, place: StepPlace): void {
  if (!place.topLevel) reject(at, 'context', 'A generated weapon requires an unconditional passive rule');
  if (typeof step.trait === 'object') {
    const type = context.declared.states.get(step.trait.state);
    if (!type) reject(`${at}/trait/state`, 'reference', `Undeclared state "${step.trait.state}"`);
    if (type !== 'string' && (typeof type !== 'object' || !('enum' in type) || !type.enum.every(value => (TRAITS as readonly string[]).includes(value))))
      reject(`${at}/trait/state`, 'state', `The trait state "${step.trait.state}" must be a string state or an enum of trait names`);
  }
  if (step.steps) v.steps(step.steps, `${at}/steps`, context);
}

export function checkRollReward(_v: Checker, step: Extract<Step, { type: 'rollReward' }>, at: string, _context: Context, place: StepPlace): void {
  if (!place.topLevel && step.instead) reject(at, 'context', INSTEAD_REWARD_CONTEXT);
  if (!place.topLevel) reject(at, 'context', 'rollReward requires an automatic after-roll rule for the roller (audience self, no claims or presentation) whose steps are all rollReward');
}

export function checkWeaponRestriction(_v: Checker, step: Extract<Step, { type: 'weaponRestriction' }>, at: string, _context: Context, _place: StepPlace): void {
  if (step.min !== undefined && step.max !== undefined && step.min > step.max)
    reject(`${at}/max`, 'bounds', 'Trait maximum must be at least the minimum');
}

export function checkReloading(v: Checker, step: Extract<Step, { type: 'reloading' }>, at: string, context: Context, _place: StepPlace): void {
  v.dice(step.dice, `${at}/dice`, context);
}

export function checkAttach(v: Checker, step: Extract<Step, { type: 'attach' }>, at: string, _context: Context, _place: StepPlace): void {
  if (!step.trait && !step.feature && !step.automation)
    reject(at, 'value', 'attach requires a trait, feature or automation');
  if (step.automation) v.automation(step.automation, `${at}/automation`, false);
}

export function checkTokenMarker(_v: Checker, _step: Extract<Step, { type: 'tokenLight' | 'tokenMovement' | 'tokenAppearance' }>, at: string, context: Context, place: StepPlace): void {
  if (!place.topLevel || context.trigger?.type !== 'passive')
    reject(at, 'context', 'Token markers must be directly in a passive rule');
}

export function checkCounterMax(_v: Checker, _step: Extract<Step, { type: 'counterMax' }>, at: string, context: Context, place: StepPlace): void {
  if (!place.topLevel || context.trigger?.type !== 'passive') reject(at, 'context', COUNTER_MAX_CONTEXT);
}

export function checkHelpMarker(_v: Checker, _step: Extract<Step, { type: 'helpExperiences' | 'helpEvasion' }>, at: string, context: Context, place: StepPlace): void {
  if (!place.topLevel || context.trigger?.type !== 'passive') reject(at, 'context', HELP_MARKER_CONTEXT);
}

export function checkTagTeamMarker(_v: Checker, _step: Extract<Step, { type: 'tagTeamBonus' | 'tagTeamWay' }>, at: string, context: Context, place: StepPlace): void {
  if (!place.topLevel || context.trigger?.type !== 'passive') reject(at, 'context', TAG_TEAM_CONTEXT);
}

export function checkEntityPool(_v: Checker, _step: Extract<Step, { type: 'entityPool' }>, at: string, context: Context, place: StepPlace): void {
  if (!place.topLevel || context.trigger?.type !== 'passive') reject(at, 'context', ENTITY_POOL_CONTEXT);
}

export function checkCompanion(v: Checker, step: Extract<Step, { type: 'companion' }>, at: string, context: Context, place: StepPlace): void {
  // The companion's rules; each option's automation is its own source while the option is trained.
  if (!place.topLevel || context.trigger?.type !== 'passive') reject(at, 'context', COMPANION_CONTEXT);
  const optionIds = new Set<string>();
  step.options.forEach((option, k) => {
    const optionPath = `${at}/options/${k}`;
    if (optionIds.has(option.id)) reject(`${optionPath}/id`, 'duplicate', `Duplicate companion option "${option.id}"`);
    optionIds.add(option.id);
    if ((option.stat === undefined) !== (option.value === undefined))
      reject(`${optionPath}/${option.stat === undefined ? 'value' : 'stat'}`, 'value', 'A companion option stat and its value go together');
    if (option.automation) v.automation(option.automation, `${optionPath}/automation`, false);
  });
}

export function checkCompanionTraining(_v: Checker, _step: Extract<Step, { type: 'companionTraining' }>, at: string, context: Context, place: StepPlace): void {
  if (!place.topLevel || context.trigger?.type !== 'passive') reject(at, 'context', COMPANION_CONTEXT);
}

export function checkUnarmoredBase(v: Checker, step: Extract<Step, { type: 'unarmoredBase' }>, at: string, context: Context, place: StepPlace): void {
  if (!place.topLevel || context.trigger?.type !== 'passive' || v.category !== 'domain-cards' || v.effectDepth > 0)
    reject(at, 'context', UNARMORED_CONTEXT);
  for (const [tier, pair] of Object.entries(step.thresholdsByTier))
    if (pair[0] > pair[1]) reject(pointer(`${at}/thresholdsByTier`, tier), 'bounds', 'The Major threshold cannot exceed the Severe threshold');
}

export function checkCreationDeclaration(v: Checker, _step: Extract<Step, { type: 'creation' | 'ignoreWeaponBurden' }>, at: string, context: Context, place: StepPlace): void {
  if (!place.topLevel || context.trigger?.type !== 'passive' || !CREATION_CATEGORIES.includes(v.category) || v.effectDepth > 0)
    reject(at, 'context', CREATION_CONTEXT);
}

export function checkCompanionIntercept(_v: Checker, _step: Extract<Step, { type: 'companionIntercept' }>, at: string, _context: Context, place: StepPlace): void {
  if (place.siblings.some((other, k) => k < place.index && other.type === 'companionIntercept'))
    reject(at, 'duplicate', 'A rule declares at most one companionIntercept step');
}

export function checkForm(v: Checker, step: Extract<Step, { type: 'form' }>, at: string, context: Context, place: StepPlace): void {
  if (!place.topLevel || context.trigger?.type !== 'passive') reject(at, 'context', FORM_CONTEXT);
  checkFormDeclaration(v, step, at, context);
}

export function checkFormWaiver(_v: Checker, _step: Extract<Step, { type: 'formWaiver' }>, at: string, context: Context, place: StepPlace): void {
  if (!place.topLevel || context.trigger?.type !== 'passive') reject(at, 'context', FORM_CONTEXT);
}

export function checkRollModifier(v: Checker, step: Extract<Step, { type: 'rollModifier' }>, at: string, context: Context, _place: StepPlace): void {
  if (step.value !== undefined) v.value(step.value, `${at}/value`, context, 'number');
  if (step.dice) v.dice(step.dice, `${at}/dice`, context);
  // Dice of a pool are marked on the roll the rule's options build, so only before a roll and only with dice.
  if (step.diceResource !== undefined && (context.trigger?.type !== 'roll' || context.trigger.phase !== 'before' || !step.dice))
    reject(`${at}/diceResource`, 'context', 'diceResource marks the dice a before-roll rule adds to the roll');
  // Subtracted dice (a penalty die) are part of the roll a before-roll rule builds, never added to a roll in chat.
  if (step.dice?.subtract && (context.trigger?.type !== 'roll' || context.trigger.phase !== 'before'))
    reject(`${at}/dice/subtract`, 'context', 'Only a before-roll rule subtracts dice from the roll');
}

/**
 * Which `restConfig` fields each rule kind may declare (the rest resolution reads them without running the rule): a passive
 * rule `extraMoves` and `longMovesInShort`; a rule on a rest event `rest`, on `rest.started` also `extraMoves` and `reroll` (the
 * rest reads them before the moves) and on `rest.move` also `move` with an optional `bonus`; a downtime action rule `rest`, `additional`, `afterRefresh` and at most one of `table`, `craft`, `forage` and `brew` (a long rest move).
 */
export function checkRestConfig(v: Checker, step: Extract<Step, { type: 'restConfig' }>, path: string, context: Context, place: StepPlace): void {
  const trigger = context.trigger;
  if (!place.topLevel || !trigger || trigger.type !== 'passive' && !restRule(trigger)) reject(path, 'context', REST_CONFIG_CONTEXT);
  const allowed = trigger!.type === 'passive' ? ['extraMoves', 'longMovesInShort']
    : trigger!.type === 'event' ? ['rest', ...trigger!.event === 'rest.started' ? ['extraMoves', 'reroll', 'cast'] : trigger!.event === 'rest.move' ? ['move', 'bonus'] : []]
      : ['rest', 'additional', 'afterRefresh', 'table', 'craft', 'forage', 'brew'];
  for (const field of Object.keys(step)) if (field !== 'type' && !allowed.includes(field))
    reject(`${path}/${field}`, 'context', `A ${trigger!.type === 'passive' ? 'passive rule' : trigger!.type === 'event' ? `${trigger!.event} rule` : 'downtime action'} cannot declare restConfig ${field}`);
  if (step.bonus !== undefined && step.move === undefined) reject(`${path}/bonus`, 'value', 'A rest move bonus requires the move it applies to');
  if ([step.table, step.craft, step.forage, step.brew].filter(value => value !== undefined).length > 1)
    reject(path, 'value', 'A downtime move has at most one of table, craft, forage and brew');
  // Brewing is a Work on a Project move: only in a long rest.
  if (step.brew !== undefined && step.rest !== undefined && step.rest !== 'long') reject(`${path}/rest`, 'value', 'A brewing move is a long rest move');
  // The action rule of the same source the rest dialog runs (and commits) before the rest, while the choice is on.
  if (step.cast !== undefined && context.rules) {
    const target = context.rules.find(item => item.id === step.cast);
    if (!target) reject(`${path}/cast`, 'reference', `Unknown rule "${step.cast}"`);
    if (target.trigger.type !== 'action' || (target.trigger.timing ?? 'action') !== 'action')
      reject(`${path}/cast`, 'reference', `Rule "${step.cast}" must be an action rule with action timing`);
  }
  if (step.table) {
    v.dice(step.table.dice, `${path}/table/dice`, context);
    if (step.table.repeat) v.dice(step.table.repeat, `${path}/table/repeat`, context);
  }
}

/**
 * A form declaration. Its features are nested sources (each validated as its own automation) whose `ends` are end
 * conditions of the composed effect.
 */
export function checkFormDeclaration(v: Checker, step: FormStep, path: string, context: Context): void {
  step.features?.forEach((feature, i) => {
    const at = `${path}/features/${i}`;
    if (feature.automation) v.automation(feature.automation, `${at}/automation`, false);
    feature.ends?.forEach((end, j) => {
      // The composed effect has no options of its own, and only its holder's events end it.
      if (end.unlessOption !== undefined) reject(`${at}/ends/${j}/unlessOption`, 'context', 'A form feature end cannot keep the effect by an option');
      if (end.actor !== undefined && end.actor !== 'holder') reject(`${at}/ends/${j}/actor`, 'context', 'A form feature end runs on the holder');
      if (end.when === undefined) return;
      const trigger: Trigger = { type: 'event', event: end.event };
      v.value(end.when, `${at}/ends/${j}/when`, { ...context, scope: scopeFor(declarations(), {}, trigger), trigger }, 'boolean');
    });
  });
}
