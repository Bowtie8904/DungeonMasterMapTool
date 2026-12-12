// Where rules and steps may stand, and how rules are classified: the context messages the validator, the runtime and the host
// share, and the predicates that classify rules (roll rewards, passive roll modifiers) and steps (literal track changes).

import { isObject } from '../../core/util/json';
import { reject } from '../diagnostics';
import { PASSIVE_CONTROL_STEPS, PASSIVE_ONLY_STEPS, READ_ONLY_DECLARATION_STEPS } from '../step-sets';
import { nestedStepLists, walkStepPaths } from '../step-tree';
import { REST_EVENTS, type Rule, type Step, type Trigger } from '../schema';

export const NESTED_OPTION_TABLE = 'A roll option folds its steps before its first table step into the roll and rolls the table after the send, '
  + 'so that table must be a top-level step of the rule, not nested in another step';

/** Path of the first table step nested in `step` (its branches, loop body or table outcomes), if any. */
export function nestedTable(step: Step, at: string): string | undefined {
  for (const nested of nestedStepLists(step))
    for (const [child, path] of walkStepPaths(nested.steps, `${at}${nested.path}`)) if (child.type === 'table') return path;
  return undefined;
}

/** In a before-roll rule (a roll option) the first table step must be top level: no table may sit inside a step before it. */
export function optionTableAtTopLevel(rule: Rule, path: string): void {
  if (rule.trigger.type !== 'roll' || rule.trigger.phase !== 'before') return;
  for (const [j, step] of rule.steps.entries()) {
    if (step.type === 'table') return;
    const nested = nestedTable(step, `${path}/steps/${j}`);
    if (nested) reject(nested, 'context', NESTED_OPTION_TABLE);
  }
}

export const DECLARATIONS = ['resource', 'bindPool', 'counter', 'state'] as const;
export const PASSIVE_ONLY: ReadonlySet<string> = new Set([...PASSIVE_ONLY_STEPS, ...READ_ONLY_DECLARATION_STEPS]);
/** The unarmored base the stat derivation reads from an active loadout card without running the rule. */
export const UNARMORED_CONTEXT = 'unarmoredBase must be directly in an unconditional passive rule of a domain card, not of an effect';
/** The creation wizard, the build and the hands check read these declarations from a source without running the rule. */
export const CREATION_CONTEXT = 'creation and ignoreWeaponBurden must be directly in an unconditional passive rule of a class, subclass, ancestry, community or transformation, not of an effect';
export const CREATION_CATEGORIES: readonly (string | undefined)[] = ['classes', 'ancestries', 'communities', 'transformations'];
/** The damage resolution applies the damage.after rules of the character's active loadout cards. */
export const DAMAGE_AFTER_CONTEXT = 'A damage.after rule runs only from a domain card, not from an effect';
/** The Armor clears of the equipped armor's character run its `armor.cleared` rules, which make literal track changes only. */
export const ARMOR_CLEARED_CONTEXT = 'An armor.cleared rule runs only from armor, not from an effect';
export const ARMOR_CLEARED_STEPS = 'An armor.cleared rule makes only literal changes of the holder\'s HP, Stress or Hope (an Armor change would clear Armor again)';
/** Help an Ally markers the host reads from the source without running a rule. */
export const HELP_MARKER_CONTEXT = 'helpExperiences and helpEvasion must be directly in an unconditional passive rule';
/** Tag Team markers the host reads from the source without running a rule. */
export const TAG_TEAM_CONTEXT = 'tagTeamBonus and tagTeamWay must be directly in an unconditional passive rule';
export const HELP_ALLY_CONTEXT = 'helpAlly must be directly in an action rule, at most once';
/** The context messages of a misplaced form declaration and transformation. */
export const FORM_CONTEXT = 'form and formWaiver must be directly in an unconditional passive rule';
export const TRANSFORM_CONTEXT = 'transform requires an action rule';
export const ENTITY_POOL_CONTEXT = 'entityPool must be directly in an unconditional passive rule';
/** The companion declarations, read by the code-owned companion lifecycle without running the rule. */
export const COMPANION_CONTEXT = 'companion and companionTraining must be directly in an unconditional passive rule';
export const SUMMON_CONTEXT = 'summonEntities requires an action rule';
export const SUMMON_REQUESTED_ROLL = 'summonEntities cannot run in a rule that requests a roll';
export const BORROW_CONTEXT = 'borrowCard must be directly in an action rule';
/** The core-owned ancestry replacement runs from an action rule (a sheet action or a downtime move). */
export const REPLACE_ANCESTRY_CONTEXT = 'replaceAncestry requires an action rule';
/** The host adds a gained item to the inventory from its catalog when an action rule's run commits. */
export const GAIN_ITEM_CONTEXT = 'gainItem requires an action rule';
/** A use refresh runs from an action rule or a rest choice (run by the rest dialog). */
export const REFRESH_USES_CONTEXT = 'refreshUses requires an action rule or a rest choice';
/** A use restore runs from an action rule or an after-roll rule. */
export const RESTORE_USE_CONTEXT = 'restoreUse requires an action rule or an after-roll rule';
/** Where the stacking that replaces the caster's effect on every character may be used. */
export const REPLACE_EVERYWHERE_CONTEXT = 'replaceSourceEverywhere stacking requires an applyEffect step of an action, roll or claim rule';
/** Host-read marker steps: the host reads them from the source without running a rule, so they sit directly in an unconditional passive rule. */
export const HOST_MARKERS = ['tokenLight', 'tokenMovement', 'tokenAppearance'] as const;
export const COUNTER_MAX_CONTEXT = 'counterMax must be directly in an unconditional passive rule';
/** A death-move declaration (`kind`), read by the code-owned death resolution, and a death-move action (`move`). */
export const DEATH_MOVE_CONTEXT = 'A death-move declaration (kind) must be directly in an unconditional passive rule';
export const DEATH_MOVE_ACTION_CONTEXT = 'A death-move action (move) must be directly in an action rule';
export const LIFE_WARD_CONTEXT = 'A lifeWard death move is declared by an effect, every other death-move kind by a source';
/** An itemHolder link names the item its effect follows, and only it does. */
export const LINKED_ITEM_CONTEXT = 'A link to the item holder names its item (item), and only such a link does';
/** A party grant's effect cannot grant another (identical in the host's AutomationValidator). */
export const PARTY_GRANT_NESTED = 'A granted effect cannot grant another';
export const DEATH_MOVE_SHAPE ='deathMove needs a kind (a death-move declaration) or a move (a death-move action)';
export const DEATH_MOVE_FIELDS = 'A death-move action (move) has no kind, moves, bonus, counter or texts';
export const EXPIRY_CONTEXT = 'An effect.expired rule is an effect lifecycle consequence: only change steps with a literal amount on hp, '
  + 'stress, hope, armor or a resource of the source, and report steps without values';
export const CONSEQUENCE_TRACKS = ['hp', 'stress', 'hope', 'armor'];

/**
 * A `change` a host-applied watch rule may make: a core track of the holder (`hp`, `stress` or `armor` marks: `mark`,
 * `clear`, `set`; Hope: `gain`, `clear`, `set`) by a literal whole amount, without `target` or `as`. The host applies it as the
 * effect lifecycle applies an expiry consequence (capped by the track's slots, never below 0), so a reaction to a state the host
 * changes too (Hope spent on the host) is never missed. Also the only steps of an `armor.cleared` rule.
 */
export function isLiteralTrackChange(step: Step | undefined): boolean {
  if (step?.type !== 'change' || step.target !== undefined || step.as !== undefined) return false;
  if (typeof step.amount !== 'number' || !Number.isInteger(step.amount) || step.amount < 0 || step.amount > 2147483647) return false;
  const track = isObject(step.resource) ? (step.resource as { track?: unknown }).track : undefined;
  if (track === 'hope') return ['gain', 'clear', 'set'].includes(step.operation);
  return (track === 'hp' || track === 'stress' || track === 'armor') && ['mark', 'clear', 'set'].includes(step.operation);
}

/**
 * A step the effect lifecycle applies itself when an effect expires (an `effect.expired` rule of the effect's own
 * automation): a `change` without `target` or `as` whose amount is a literal number or "all", on hp, stress, hope, armor or a
 * resource of the source, or a `report` without values.
 */
export function isExpiryConsequence(step: Step): boolean {
  if (step.type === 'report') return step.values === undefined;
  if (step.type !== 'change' || step.target !== undefined || step.as !== undefined) return false;
  if (typeof step.amount !== 'number' && step.amount !== 'all') return false;
  const ref = step.resource as Record<string, unknown>;
  return typeof ref.track === 'string' ? CONSEQUENCE_TRACKS.includes(ref.track) : typeof ref.resource === 'string';
}
export const PASSIVE_STEPS: ReadonlySet<string> = new Set([...PASSIVE_ONLY, ...PASSIVE_CONTROL_STEPS]);
export const CLAIM_SOURCE_TRACKS: readonly string[] = ['hp', 'stress', 'armor', 'hope'];
export const isClaimSourceExpression = (value: unknown): boolean => typeof value === 'object' && value !== null
  && (value as { expr?: unknown }).expr === 'event.claim.source';
/**
 * A claim-rule `change` of the inviting character: it marks hp, stress or armor or gains hope (a cost or a reward, never
 * a clear or a set) of the inviting character, not a sheet or source resource.
 */
export const isClaimSourceTarget = (step: { target?: unknown; resource?: unknown; operation?: unknown }): boolean =>
  isClaimSourceExpression(step.target) && typeof step.resource === 'object' && step.resource !== null && 'track' in step.resource
  && CLAIM_SOURCE_TRACKS.includes((step.resource as { track: string }).track) && (step.operation === 'mark' || step.operation === 'gain');
export const DAMAGE_AMOUNT = new Set<string>(['reduce', 'thresholds', 'severity', 'hp', 'armorSlots', 'armorSeverity', 'saveArmor',
  'markedHp', 'armorCost', 'markStress']);
/**
 * Inline controls are rendered by a code-owned dialog: the roll dialog for a before-roll rule and the incoming-damage
 * dialog for a `damage.before` rule (a quantity and a choice of the option).
 */
export const inlineRule = (trigger: Trigger | undefined) => trigger?.type === 'roll' && trigger.phase === 'before'
  || trigger?.type === 'event' && trigger.event === 'damage.before';
export const INLINE_CONTEXT = 'Inline controls must precede other steps of a before-roll or damage.before rule';

/** A rest report reroll is offered on the report's dice and rerolls only there. */
export const REROLL_REST_DIE_CONTEXT = 'rerollRestDie must be directly in a rest.reported rule';
/** A rest choice or a downtime action rule, the rules that may declare `restConfig` outside a passive rule. */
export const restRule = (trigger: Trigger | undefined): boolean => trigger?.type === 'event'
  && (REST_EVENTS as readonly string[]).includes(trigger.event)
  || trigger?.type === 'action' && (trigger.timing === 'downtime' || trigger.timing === 'rest');
export const REST_CONFIG_CONTEXT = 'restConfig must be directly in a passive rule, a rest choice (an optional rule on a rest event) or a downtime action rule';

/**
 * Whether a rule may be offered as a chat card button, the rules that may declare `presentation.chatButton`: an after-roll
 * rule, an action rule (a chat follow-up or an ally-damage reaction), a claim rule and a `rest.reported` reroll rule.
 */
export const chatButtonRule = (trigger: Trigger): boolean => trigger.type === 'roll' && trigger.phase === 'after'
  || trigger.type === 'action' || trigger.type === 'claim' || trigger.type === 'event' && trigger.event === 'rest.reported';
export const CHAT_BUTTON_CONTEXT = 'chatButton only applies to rules offered as a chat card button: after-roll, action, claim and rest.reported rules';

/**
 * Whether a rule is offered as a sheet button, the rules that may declare `presentation.sheetButton` and `presentation.menu`: an
 * action rule with action timing that is not chat-only.
 */
export const sheetButtonRule = (trigger: Trigger): boolean => trigger.type === 'action' && trigger.visibility !== 'chat'
  && (trigger.timing ?? 'action') === 'action';
export const SHEET_BUTTON_CONTEXT = 'sheetButton and menu only apply to sheet actions: action rules with action timing that are not chat-only';
export const MENU_BUTTON_CONTEXT = "A rule in a menu has no button of its own: the menu's style styles its button";

/**
 * Whether a rule is a roll reward bonus: an automatic after-roll rule for the roller's own roll, with no claims or
 * presentation, whose steps are all `rollReward`. Its amounts are added to the roll's one reward claim (the Hope, and
 * on a critical the Stress, claimed from a successful roll with Hope) when the trigger and condition match the posted roll; it
 * never runs as a trigger. Derived from the trigger, steps and presentation only; `label`, `description` and `texts`
 * are display data and never change the classification.
 */
export function isRollRewardRule(rule: Rule): boolean {
  const trigger = rule.trigger;
  return trigger.type === 'roll' && trigger.phase === 'after' && trigger.activation === 'automatic'
    && (trigger.audience ?? 'self') === 'self' && trigger.repeatable === undefined && trigger.group === undefined
    && trigger.groupScope === undefined
    && rule.presentation === undefined
    && rule.steps.length > 0 && rule.steps.every(step => step.type === 'rollReward' && step.instead === undefined);
}

/**
 * Whether a rule is a passive roll modifier: an automatic before-roll rule without `presentation` whose steps are all
 * `rollModifier`. Such a rule is a roll-scoped modifier: the sheet folds it into the roll's bonus
 * (`collectPassiveRollModifiers`) instead of listing it as an option row. Rules with a `presentation` stay option rows.
 * Derived from the trigger, steps and presentation only; `label`, `description` and `texts` are display data and
 * never change the classification.
 */
export function isPassiveRollModifier(rule: Rule): boolean {
  const trigger = rule.trigger;
  return trigger.type === 'roll' && trigger.phase === 'before' && trigger.activation === 'automatic'
    && rule.presentation === undefined
    && rule.steps.length > 0 && rule.steps.every(step => step.type === 'rollModifier');
}

/**
 * Whether a rule is an alternative roll reward: an optional after-roll rule for the roller's own roll (audience self, not
 * repeatable) with exactly one top-level `rollReward {instead: true}` step (no amounts) and at least one other step, which are the
 * reward. The roll card offers it beside the reward claim button; running it closes the roll's one claim, so the roll pays either
 * the Hope claim or this reward.
 */
export function isInsteadRewardRule(rule: Rule): boolean {
  const trigger = rule.trigger;
  const rewards = rule.steps.filter(step => step.type === 'rollReward');
  return trigger.type === 'roll' && trigger.phase === 'after' && trigger.activation === 'optional'
    && (trigger.audience ?? 'self') === 'self' && trigger.repeatable === undefined
    && rewards.length === 1 && rewards[0].type === 'rollReward' && rewards[0].instead === true
    && rewards[0].hope === undefined && rewards[0].stress === undefined && rule.steps.length > 1;
}

export const INSTEAD_REWARD_CONTEXT = 'rollReward instead requires an optional after-roll rule for the roller (audience self, not repeatable) with one top-level rollReward instead step without amounts and at least one other step';

export const userInvoked = (trigger: Trigger): boolean => trigger.type === 'action' || trigger.type === 'claim'
  || trigger.type === 'roll' && trigger.activation !== 'automatic'
  || trigger.type === 'event' && trigger.activation !== undefined && trigger.activation !== 'automatic';
