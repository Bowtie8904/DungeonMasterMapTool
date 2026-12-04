// The player-visible texts a rule or step must set explicitly, by what the app shows of it.

import { isObject } from '../../core/util/json';
import { templatePlaceholders } from '../../core/util/text-template';
import { walkSteps } from '../step-tree';
import { REST_EVENTS, COMPANION_TEXTS, DEATH_MOVE_TEXTS, type CompanionText, type DeathMoveText, type Rule, type Step, type Texts } from '../schema';
import { restRule, isRollRewardRule, isPassiveRollModifier } from './contexts';

/** A rule's player-visible text that must be set explicitly: its `label` or one of its `texts` fields. */
export type RequiredText = 'label' | 'button' | 'chatButton' | 'roll' | 'reportTitle' | 'name' | 'option' | 'applied' | 'doubled' | 'combo';

/** Steps whose roll is titled by the rule's `texts.roll`. */
export const ROLL_REQUEST_STEPS: ReadonlySet<string> = new Set(['requestRoll', 'requestChatRoll', 'requestDamage', 'repostRoll']);
/** Before-roll steps whose roll contribution is labelled by the rule's `texts.applied` (breakdown line, damage multiplier). */
export const APPLIED_STEPS: ReadonlySet<string> = new Set(['rollModifier', 'outgoingDamage']);

/**
 * The texts a rule must set, by what the app shows of it (docs/AUTOMATION_V2_SCHEMA.md, "Required texts"). Every text a
 * player sees is explicit data, so a missing one is a validation error (code `texts`), never a default in code:
 * - every rule that runs (all but passive rules, passive roll modifiers and roll reward bonuses): `label` (run notices, commit
 *   label, the `{label}` placeholder);
 * - a passive roll modifier: `applied` (its roll breakdown line);
 * - an action: `button` when the sheet shows it (action timing, not chat-only, not hidden), `chatButton` when the chat offers it
 *   (visibility `chat`/`both`, `offer: "allyDamage"`), `reportTitle` when it reports (action timing, not `noReport`); a downtime
 *   or rest action (a rest choice): `button`;
 * - an action or roll rule that requests, posts or reposts a roll (a Duality `repeat` too): `roll`;
 * - a before-roll rule: `name` and `option` (its option row and run label), `applied` when it adds a roll modifier or outgoing
 *   damage, `doubled` when its outgoing damage doubles the roll (`multiplier: 2`), `combo` when it starts a combo;
 * - an after-roll rule: `chatButton`, and `reportTitle` unless `noReport`;
 * - a claim: `chatButton` and `reportTitle`;
 * - a `damage.before` rule (a mitigation option): `name` and `option`; a rest-event rule (a rest choice): `button`; a
 *   `rest.reported` rule: `reportTitle`;
 * - a watch rule: `reportTitle`.
 */
export function requiredRuleTexts(rule: Rule): RequiredText[] {
  const trigger = rule.trigger;
  if (trigger.type === 'passive' || isRollRewardRule(rule)) return [];
  if (isPassiveRollModifier(rule)) return ['applied'];
  const steps = [...walkSteps(rule.steps)];
  // A Duality repeat posts the roll again, titled like a requested roll.
  const has = (types: ReadonlySet<string>) => steps.some(step => types.has(step.type)
    || types === ROLL_REQUEST_STEPS && step.type === 'dualityDice' && step.operation === 'repeat');
  const reports = rule.presentation?.noReport !== true;
  const out: RequiredText[] = ['label'];
  switch (trigger.type) {
    case 'action':
      if (restRule(trigger)) out.push('button');
      else {
        if (trigger.visibility !== 'chat' && !rule.presentation?.hidden) out.push('button');
        if (trigger.visibility === 'chat' || trigger.visibility === 'both' || trigger.offer === 'allyDamage') out.push('chatButton');
        if (reports) out.push('reportTitle');
      }
      if (has(ROLL_REQUEST_STEPS)) out.push('roll');
      break;
    case 'roll':
      if (trigger.phase === 'before') {
        out.push('name', 'option');
        if (has(APPLIED_STEPS)) out.push('applied');
        // The doubling entry's and the Combo Dice's breakdown labels.
        if (steps.some(step => step.type === 'outgoingDamage' && step.multiplier === 2)) out.push('doubled');
        if (steps.some(step => step.type === 'outgoingDamage' && step.combo === true)) out.push('combo');
      } else {
        out.push('chatButton');
        if (reports) out.push('reportTitle');
      }
      if (has(ROLL_REQUEST_STEPS)) out.push('roll');
      break;
    case 'claim':
      out.push('chatButton', 'reportTitle');
      break;
    case 'event':
      if (trigger.event === 'damage.before') out.push('name', 'option');
      else if ((REST_EVENTS as readonly string[]).includes(trigger.event)) out.push('button');
      else if (trigger.event === 'rest.reported') out.push('reportTitle');
      break;
    case 'watch':
      out.push('reportTitle');
      break;
  }
  return out;
}

/** The required texts (`requiredRuleTexts`) a rule does not set (blank counts as missing). */
export function missingRuleTexts(rule: Rule): RequiredText[] {
  return requiredRuleTexts(rule).filter(field => {
    const value = field === 'label' ? rule.label : rule.texts?.[field];
    return typeof value !== 'string' || !value.trim();
  });
}

/** The message of a rule's missing required text (identical in the host's AutomationValidator). */
export function missingTextMessage(field: RequiredText): string {
  return field === 'label' ? 'This rule requires a label: every player-visible text is set explicitly'
    : `This rule requires texts.${field}: every player-visible text is set explicitly`;
}

/**
 * A step's player-visible text that must be set explicitly, by what the app shows of it (identical in the host's
 * AutomationValidator): the `unavailable` reason of a non-inline `requestAmount`, a `repostRoll`, a `requestChatRoll` with a
 * `minimumCount` and a `summonEntities`; the breakdown `label` of a `damageRules` step that adds damage dice rules (not only the
 * damage type choice); the `label` of a `bindPool` the sheet shows (`display`) or names in costs (`actor: "source"`).
 */
export function requiredStepTexts(step: Step): RequiredStepText[] {
  switch (step.type) {
    case 'requestAmount': return step.inline ? [] : ['unavailable'];
    case 'repostRoll': case 'summonEntities': return ['unavailable'];
    case 'requestChatRoll': return step.minimumCount !== undefined ? ['unavailable'] : [];
    case 'damageRules': return DAMAGE_RULE_FIELDS.some(field => step[field] !== undefined) ? ['label'] : [];
    case 'bindPool': return step.display !== undefined || step.actor === 'source' ? ['label'] : [];
    // A death-move declaration's texts by its kind (`DEATH_MOVE_TEXTS`), in its `texts` object.
    case 'deathMove': return step.move === undefined && step.kind !== undefined && Object.hasOwn(DEATH_MOVE_TEXTS, step.kind)
      ? DEATH_MOVE_TEXTS[step.kind].map(field => `texts.${field}` as const) : [];
    // The companion's attack row and command texts.
    case 'companion': return COMPANION_TEXTS.map(field => `texts.${field}` as const);
    case 'companionIntercept': return ['confirm'];
    default: return [];
  }
}

/** A required step text: a field of the step, or (`texts.<field>`) of its `texts` object. */
export type RequiredStepText = 'unavailable' | 'label' | 'confirm' | `texts.${DeathMoveText | CompanionText}`;

/** A step's value of a required text field (`requiredStepTexts`), read from its `texts` object for `texts.<field>`. */
export function stepTextValue(step: Step, field: RequiredStepText): unknown {
  const record = step as Record<string, unknown>;
  if (!field.startsWith('texts.')) return record[field];
  const texts = record.texts;
  return isObject(texts) ? texts[field.slice('texts.'.length)] : undefined;
}

/** The damage dice rules of a `damageRules` step (every field but the damage type choice and the label). */
export const DAMAGE_RULE_FIELDS = ['extraDice', 'dropLowest', 'maximumOnes', 'proficiencyOnly', 'onesAs', 'onesBonus', 'explode'] as const;

/** The required step texts (`requiredStepTexts`) a step does not set (blank counts as missing). */
export function missingStepTexts(step: Step): RequiredStepText[] {
  return requiredStepTexts(step).filter(field => {
    const value = stepTextValue(step, field);
    return typeof value !== 'string' || !value.trim();
  });
}

/** The message of a step's missing required text (identical in the host's AutomationValidator). */
export function missingStepTextMessage(field: string): string {
  return `This step requires ${field}: every player-visible text is set explicitly`;
}

/** The fields of a rule's `texts` object. */
export const TEXT_FIELDS: ReadonlyArray<keyof Texts> =
  ['button', 'blocked', 'chatButton', 'roll', 'reportTitle', 'report', 'name', 'option', 'optionNote', 'applied', 'doubled', 'combo'];

/** The placeholders a rule's `texts` templates may use. */
export const TEXT_PLACEHOLDERS: readonly string[] = ['actor', 'target', 'source', 'origin', 'label', 'amount', 'dice', 'result',
  'trait', 'traitValue', 'effect', 'item', 'qty', 'uses', 'usesMax', 'effects'];

/** Diagnostics for a texts object: unknown placeholders, wrong types and unknown fields. */
export function validateTexts(texts: unknown, where: string): string[] {
  if (texts === undefined) return [];
  if (!texts || typeof texts !== 'object' || Array.isArray(texts)) return [`${where}: texts must be an object`];
  const problems: string[] = [];
  for (const [field, value] of Object.entries(texts)) {
    if (!(TEXT_FIELDS as readonly string[]).includes(field)) { problems.push(`${where}: unknown texts field "${field}"`); continue; }
    const templates = field === 'report' ? Array.isArray(value) && value.every(v => typeof v === 'string') ? value as string[] : null
      : typeof value === 'string' ? [value] : null;
    if (!templates) { problems.push(`${where}: texts.${field} must be ${field === 'report' ? 'an array of strings' : 'a string'}`); continue; }
    for (const name of templates.flatMap(templatePlaceholders)) {
      if (!TEXT_PLACEHOLDERS.includes(name) || name === 'effects' && field !== 'report') {
        problems.push(`${where}: texts.${field} uses unknown placeholder {${name}}`);
      }
    }
  }
  return problems;
}
