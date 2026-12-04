// Validators of the steps that apply and remove effects and switch modes, and of effect definitions.

import { pointer } from '../../../core/util/json';
import { templatePlaceholders } from '../../../core/util/text-template';
import { reject } from '../../diagnostics';
import { isAssignable, typeName } from '../../expression';
import { BUILT_IN_TOKEN_CONDITIONS, type Effect, type Step, type Trigger, type ValueType } from '../../schema';
import { REPLACE_EVERYWHERE_CONTEXT, LINKED_ITEM_CONTEXT, PARTY_GRANT_NESTED } from '../contexts';
import { type Declarations, declarations, type Context, type StepPlace, SOURCE_DAMAGE_SCOPE, scopeFor } from '../scope';
import type { Checker } from '../checker';

export function checkEffectStep(v: Checker, step: Extract<Step, { type: 'applyEffect' | 'setMode' }>, at: string, context: Context, _place: StepPlace): ValueType | undefined {
  if (step.type === 'applyEffect' && step.target) {
    const target = v.value(step.target, `${at}/target`, context);
    if (!isAssignable(target, 'actor') && !isAssignable(target, 'entity'))
      reject(`${at}/target`, 'type', `Expected actor or entity, got ${typeName(target)}`);
  }
  // The batch of the acting character's run replaces the effect on every character; a mode, a watch, passive or
  // event rule has no such batch.
  if (step.effect.stacking === 'replaceSourceEverywhere' && (step.type !== 'applyEffect'
      || context.trigger !== undefined && !['action', 'roll', 'claim'].includes(context.trigger.type)))
    reject(`${at}/effect/stacking`, 'context', REPLACE_EVERYWHERE_CONTEXT);
  checkEffect(v, step.effect, `${at}/effect`, context);
  if (step.type === 'applyEffect') return 'effect';
  return undefined;
}

export function checkRemoveEffect(v: Checker, step: Extract<Step, { type: 'removeEffect' }>, at: string, context: Context, _place: StepPlace): void {
  if (step.target) v.value(step.target, `${at}/target`, context, 'actor');
}

export function checkClearMode(_v: Checker, step: Extract<Step, { type: 'clearMode' }>, at: string, context: Context, _place: StepPlace): void {
  if (!context.declared.modes.has(step.group))
    reject(`${at}/group`, 'reference', `No setMode step of this source uses the mode group "${step.group}"`);
}

export function checkEffect(v: Checker, effect: Effect, path: string, context: Context): void {
  // Only sheet edit mode removes a permanent effect, so nothing else may end it.
  if (effect.duration === 'permanent' && (effect.ends !== undefined || effect.while !== undefined))
    reject(`${path}/${effect.ends !== undefined ? 'ends' : 'while'}`, 'effect', 'A permanent effect ends only in sheet edit mode; remove its ends and while');
  // HP an effect locks is released by the next rest, so the effect lasts until then.
  if (effect.lockedHp !== undefined) {
    if (effect.duration !== 'rest') reject(`${path}/lockedHp`, 'effect', 'Locked HP is released by the next rest; give the effect duration "rest"');
    v.value(effect.lockedHp, `${path}/lockedHp`, context, 'number');
  }
  const bindings = Object.fromEntries(Object.entries(effect.bindings ?? {})
    .map(([key, value]) => [key, v.value(value, pointer(`${path}/bindings`, key), context)]));
  checkEffectEnds(v, effect, bindings, path, context);
  const condition = effect.onlineCondition;
  const builtIn = condition && Object.hasOwn(BUILT_IN_TOKEN_CONDITIONS, condition.id) ? BUILT_IN_TOKEN_CONDITIONS[condition.id] : undefined;
  if (builtIn && effect.name !== builtIn.name)
    reject(`${path}/name`, 'effect', `An effect showing the "${condition!.id}" token condition must be named "${builtIn.name}"`);
  if (builtIn && condition!.iconId !== undefined && condition!.iconId !== builtIn.iconId)
    reject(`${path}/onlineCondition/iconId`, 'effect', `The "${condition!.id}" token condition uses the icon "${builtIn.iconId}"`);
  v.effectDepth++;
  let declared: Declarations;
  try {
    declared = effect.automation ? v.automation(effect.automation, `${path}/automation`, false, bindings) : declarations();
  } finally {
    v.effectDepth--;
  }
  // Each feature the effect grants is a nested source with its own automation.
  effect.features?.forEach((feature, i) => {
    if (feature.automation) v.automation(feature.automation, `${path}/features/${i}/automation`, false);
  });
  if (effect.while !== undefined)
    v.value(effect.while, `${path}/while`, { ...context, scope: scopeFor(declared, bindings), declared, trigger: undefined }, 'boolean');
  // An effect with bindings fills `{name}` placeholders of its text from them when it is applied.
  // So do its name and the labels and descriptions of its own automation's rules.
  if (effect.bindings !== undefined) {
    const templates: [string, string | undefined][] = [[`${path}/text`, effect.text], [`${path}/name`, effect.name],
      ...(effect.automation?.rules ?? []).flatMap((rule, i): [string, string | undefined][] =>
        [[`${path}/automation/rules/${i}/label`, rule.label], [`${path}/automation/rules/${i}/description`, rule.description]])];
    for (const [at, template] of templates) if (template !== undefined)
      for (const name of templatePlaceholders(template)) {
        if (!Object.hasOwn(bindings, name)) reject(at, 'text', `Missing effect binding "{${name}}"`);
        if (!['number', 'string', 'boolean'].includes(bindings[name] as string))
          reject(pointer(`${path}/bindings`, name), 'type', 'Effect text substitutions must be scalar values');
      }
  }
  // The host gives the linked effect as it is stored (no bindings are evaluated for a recipient), and only one level.
  if (effect.linked) {
    // The item an itemHolder link gives its effect through, and only there.
    if ((effect.linked.to === 'itemHolder') !== (effect.linked.item !== undefined))
      reject(`${path}/linked/${effect.linked.item === undefined ? 'to' : 'item'}`, 'context', LINKED_ITEM_CONTEXT);
    const linked = effect.linked.effect;
    if (linked.linked) reject(`${path}/linked/effect/linked`, 'context', 'A linked effect cannot grant another');
    if (linked.partyGrant) reject(`${path}/linked/effect/partyGrant`, 'context', 'A linked effect cannot grant another');
    if (linked.bindings !== undefined) reject(`${path}/linked/effect/bindings`, 'context', 'The host gives a linked effect without evaluating bindings');
    if (typeof linked.lockedHp === 'object') reject(`${path}/linked/effect/lockedHp`, 'context', 'The host gives a linked effect without evaluating an expression');
    checkEffect(v, linked, `${path}/linked/effect`, context);
  }
  // The host gives a party grant's effect as it is stored (no bindings or expressions), one level only.
  if (effect.partyGrant) {
    const granted = effect.partyGrant.effect;
    for (const field of ['linked', 'partyGrant'] as const)
      if (granted[field]) reject(`${path}/partyGrant/effect/${field}`, 'context', PARTY_GRANT_NESTED);
    if (granted.bindings !== undefined) reject(`${path}/partyGrant/effect/bindings`, 'context', 'The host gives a granted effect without evaluating bindings');
    if (typeof granted.lockedHp === 'object') reject(`${path}/partyGrant/effect/lockedHp`, 'context', 'The host gives a granted effect without evaluating an expression');
    checkEffect(v, granted, `${path}/partyGrant/effect`, context);
  }
}

/** The end conditions of an effect, read in the scope of the event that ends it. */
function checkEffectEnds(v: Checker, effect: Effect, bindings: Record<string, ValueType>, path: string, context: Context): void {
  effect.ends?.forEach((end, i) => {
    // The option that keeps the effect is one of the effect's own before-roll rules; on the damage events of
    // its holder (damage.after, hp.marked) also one of its own damage.before rules (a mitigation option applied with the damage).
    const damageEnd = end.event === 'damage.after' || end.event === 'hp.marked';
    if (end.unlessOption !== undefined && !effect.automation?.rules.some(rule => (rule.trigger.type === 'roll'
        && rule.trigger.phase === 'before' || damageEnd && rule.trigger.type === 'event' && rule.trigger.event === 'damage.before')
        && rule.presentation?.optionId === end.unlessOption))
      reject(`${path}/ends/${i}/unlessOption`, 'reference', `The effect has no before-roll option "${end.unlessOption}"`);
    // The only event of the applying actor is its host damage notification (damage.after of a Severe or worse
    // hit), which carries the severity alone and no roll.
    if (end.actor === 'source' && end.event !== 'damage.after')
      reject(`${path}/ends/${i}/event`, 'context', 'An end on the applying actor (actor "source") runs only on its damage.after');
    if (end.actor === 'source' && end.unlessOption !== undefined)
      reject(`${path}/ends/${i}/unlessOption`, 'context', 'The damage.after of the applying actor has no roll to select an option');
    if (end.when === undefined) return;
    const trigger: Trigger = { type: 'event', event: end.event };
    const scope = scopeFor(declarations(), bindings, trigger);
    if (end.actor === 'source') scope.event = SOURCE_DAMAGE_SCOPE;
    v.value(end.when, `${path}/ends/${i}/when`, { ...context, scope, trigger }, 'boolean');
  });
}
