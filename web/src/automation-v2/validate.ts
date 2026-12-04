import { templatePlaceholders } from '../core/util/text-template';
import { isObject, pointer } from '../core/util/json';
import Ajv2020, { type ErrorObject } from 'ajv/dist/2020.js';
import sharedSchema from '../../../src/main/resources/daggerheart/automation-v2.schema.json';
import { validateTexts } from '../daggerheart/texts';
import { assertJson, CatalogValidationError, reject, type Diagnostic } from './diagnostics';
import { ExpressionError, expressionType, isAssignable, parseExpression, ROLL_CONTEXT, ROLL_DIE, typeName } from './expression';
import { REST_EVENTS, BUILT_IN_TOKEN_CONDITIONS, COMPANION_TEXTS, CURRENT_TRACKS, DEATH_MOVE_TEXTS, HELP_DICE, MOVED_CARD, TRAITS, UNSPENDABLE_TRACKS, type Automation, type Catalog, type CatalogIds, type CatalogSource, type Category, type CompanionText, type DeathMoveText, type DefinitionKind,
  type Dice, type Effect, type FormStep, type ResourceRef, type Rule, type Signature, type StateType, type Step, type Template, type TemplateLibrary,
  type Trigger, type ValidationOptions, type Value, type ValueType } from './schema';

export const NESTED_OPTION_TABLE = 'A roll option folds its steps before its first table step into the roll and rolls the table after the send, '
  + 'so that table must be a top-level step of the rule, not nested in another step';

/** Path of the first table step nested in `step` (its branches or loop body), if any. */
function nestedTable(step: Step, at: string): string | undefined {
  const fields: Array<[string, Step[] | undefined]> = step.type === 'branch' ? [['then', step.then], ['else', step.else]]
    : step.type === 'forEach' ? [['steps', step.steps]] : [];
  for (const [field, children] of fields)
    for (const [k, child] of (Array.isArray(children) ? children : []).entries()) {
      const path = `${at}/${field}/${k}`;
      if (child.type === 'table') return path;
      const deeper = nestedTable(child, path);
      if (deeper) return deeper;
    }
  return undefined;
}

/** In a before-roll rule (a roll option) the first table step must be top level: no table may sit inside a step before it. */
function optionTableAtTopLevel(rule: Rule, path: string): void {
  if (rule.trigger.type !== 'roll' || rule.trigger.phase !== 'before') return;
  for (const [j, step] of rule.steps.entries()) {
    if (step.type === 'table') return;
    const nested = nestedTable(step, `${path}/steps/${j}`);
    if (nested) reject(nested, 'context', NESTED_OPTION_TABLE);
  }
}

const ajv = new Ajv2020({ strict: true, strictRequired: false, allErrors: true, allowUnionTypes: true });
const catalogShape = ajv.compile<Catalog>(sharedSchema);
const signatureShape = ajv.compile<Signature>({ $ref: `${sharedSchema.$id}#/$defs/signature` });
const libraryShape = ajv.compile<TemplateLibrary>({ $ref: `${sharedSchema.$id}#/$defs/templateLibrary` });
const templateShape = ajv.compile<Template>({ $ref: `${sharedSchema.$id}#/$defs/template` });
const definitionShapes = {
  effect: ajv.compile<Effect>({ $ref: `${sharedSchema.$id}#/$defs/effect` }),
  rule: ajv.compile<Rule>({ $ref: `${sharedSchema.$id}#/$defs/rule` }),
};
export const MAX_EXPANDED_STEPS = 10000;
export const MAX_WORKFLOW_DEPTH = 32;

function shapeDiagnostics(errors: readonly ErrorObject[], prefix = ''): Diagnostic[] {
  return errors.filter(error => !['if', 'anyOf', 'oneOf'].includes(error.keyword)).slice(0, 25).map(error => {
    let path = prefix + error.instancePath;
    let message = error.message ?? 'Invalid value';
    if (error.keyword === 'additionalProperties') {
      path = pointer(path, String(error.params.additionalProperty));
      message = 'Unknown field';
    } else if (error.keyword === 'required') {
      path = pointer(path, String(error.params.missingProperty));
      message = 'Required field is missing';
    } else if (error.keyword === 'enum') message = `Expected one of ${JSON.stringify(error.params.allowedValues)}`;
    else if (error.keyword === 'const') message = `Expected ${JSON.stringify(error.params.allowedValue)}`;
    return { path, code: 'schema', message };
  });
}

interface Declarations {
  /** Local resource IDs: declared resources and pool bindings. */
  resources: Set<string>;
  /** Pool bindings by local ID. */
  bindings: Map<string, { pool: string; access: 'read' | 'write' }>;
  /** Pools this source shares through its own resources. */
  pools: Set<string>;
  counters: Set<string>;
  states: Map<string, ValueType>;
  entities: Map<string, Set<string>>;
  modes: Set<string>;
}

function declarations(): Declarations {
  return { resources: new Set(), bindings: new Map(), pools: new Set(), counters: new Set(), states: new Map(), entities: new Map(), modes: new Set() };
}

interface Context {
  scope: Record<string, ValueType>;
  declared: Declarations;
  trigger?: Trigger;
  inventory?: boolean;
  /** Stat names every createEntity step of the source declares; unknown inside templates. */
  stats?: ReadonlySet<string>;
  /** The source's rules, for references to another rule of the same source; unknown inside templates. */
  rules?: readonly Rule[];
}

const DECLARATIONS = ['resource', 'bindPool', 'counter', 'state'] as const;
const PASSIVE_ONLY = new Set<string>(['resource', 'bindPool', 'counter', 'state', 'modify', 'experienceRefund', 'damageRules', 'weaponProfile',
  'generatedWeapon', 'weaponRestriction', 'reloading', 'attach', 'restConfig', 'deathMove', 'tokenLight', 'tokenMovement', 'counterMax',
  'entityPool', 'companion', 'companionTraining', 'helpDie', 'helpExperiences', 'helpEvasion', 'form', 'formWaiver', 'unarmoredBase', 'creation', 'ignoreWeaponBurden']);
/** Task L2c: the unarmored base the stat derivation reads from an active loadout card without running the rule. */
export const UNARMORED_CONTEXT = 'unarmoredBase must be directly in an unconditional passive rule of a domain card, not of an effect';
/** Task RD5: the creation wizard, the build and the hands check read these declarations from a source without running the rule. */
export const CREATION_CONTEXT = 'creation and ignoreWeaponBurden must be directly in an unconditional passive rule of a class, subclass, ancestry, community or transformation, not of an effect';
const CREATION_CATEGORIES: readonly (string | undefined)[] = ['classes', 'ancestries', 'communities', 'transformations'];
/** Task L2c: the damage resolution applies the damage.after rules of the character's active loadout cards. */
export const DAMAGE_AFTER_CONTEXT = 'A damage.after rule runs only from a domain card, not from an effect';
/** Task Z4: the Armor clears of the equipped armor's character run its `armor.cleared` rules, which make literal track changes only. */
export const ARMOR_CLEARED_CONTEXT = 'An armor.cleared rule runs only from armor, not from an effect';
export const ARMOR_CLEARED_STEPS = 'An armor.cleared rule makes only literal changes of the holder\'s HP, Stress or Hope (an Armor change would clear Armor again)';
/** Task K1: Help an Ally markers the host reads from the source without running a rule. */
export const HELP_MARKER_CONTEXT = 'helpExperiences and helpEvasion must be directly in an unconditional passive rule';
export const HELP_ALLY_CONTEXT = 'helpAlly must be directly in an action rule, at most once';
/** Task J1: the context messages of a misplaced form declaration and transformation. */
export const FORM_CONTEXT = 'form and formWaiver must be directly in an unconditional passive rule';
export const TRANSFORM_CONTEXT = 'transform requires an action rule';
export const ENTITY_POOL_CONTEXT = 'entityPool must be directly in an unconditional passive rule';
/** Task J2: the companion declarations, read by the code-owned companion lifecycle without running the rule. */
export const COMPANION_CONTEXT = 'companion and companionTraining must be directly in an unconditional passive rule';
export const SUMMON_CONTEXT = 'summonEntities requires an action rule';
export const SUMMON_REQUESTED_ROLL = 'summonEntities cannot run in a rule that requests a roll';
export const BORROW_CONTEXT = 'borrowCard must be directly in an action rule';
/** Task I6: the core-owned ancestry replacement runs from an action rule (a sheet action or a downtime move). */
export const REPLACE_ANCESTRY_CONTEXT = 'replaceAncestry requires an action rule';
/** Task Z2: a use refresh (v1 `refreshUses`) runs from an action rule or a rest choice (run by the rest dialog). */
export const REFRESH_USES_CONTEXT = 'refreshUses requires an action rule or a rest choice';
/** Task Z5: a use restore (v1 Invigoration) runs from an action rule or an after-roll rule. */
export const RESTORE_USE_CONTEXT = 'restoreUse requires an action rule or an after-roll rule';
/** Task K8: where the stacking that replaces the caster's effect on every character may be used. */
export const REPLACE_EVERYWHERE_CONTEXT = 'replaceSourceEverywhere stacking requires an applyEffect step of an action, roll or claim rule';
/** Host-read marker steps (task G3f): the host reads them from the source without running a rule, so they sit directly in an unconditional passive rule. */
const HOST_MARKERS = ['tokenLight', 'tokenMovement'] as const;
export const COUNTER_MAX_CONTEXT = 'counterMax must be directly in an unconditional passive rule';
/** Task RD4: a death-move declaration (`kind`), read by the code-owned death resolution, and a death-move action (`move`). */
export const DEATH_MOVE_CONTEXT = 'A death-move declaration (kind) must be directly in an unconditional passive rule';
export const DEATH_MOVE_ACTION_CONTEXT = 'A death-move action (move) must be directly in an action rule';
export const LIFE_WARD_CONTEXT = 'A lifeWard death move is declared by an effect, every other death-move kind by a source';
/** Task Z1: an itemHolder link names the item its effect follows, and only it does. */
export const LINKED_ITEM_CONTEXT = 'A link to the item holder names its item (item), and only such a link does';
/** Task TX3c: a party grant's effect cannot grant another (identical in the host's AutomationValidator). */
export const PARTY_GRANT_NESTED = 'A granted effect cannot grant another';
export const DEATH_MOVE_SHAPE ='deathMove needs a kind (a death-move declaration) or a move (a death-move action)';
export const DEATH_MOVE_FIELDS = 'A death-move action (move) has no kind, moves, bonus, counter or texts';
export const EXPIRY_CONTEXT = 'An effect.expired rule is an effect lifecycle consequence: only change steps with a literal amount on hp, '
  + 'stress, hope, armor or a resource of the source, and report steps without values';
const CONSEQUENCE_TRACKS = ['hp', 'stress', 'hope', 'armor'];

/**
 * Task G3h: a step the effect lifecycle applies itself when an effect expires (an `effect.expired` rule of the effect's own
 * automation): a `change` without `target` or `as` whose amount is a literal number or "all", on hp, stress, hope, armor or a
 * resource of the source, or a `report` without values.
 */
/**
 * Task K9: a `change` a host-applied watch rule may make: a core track of the holder (`hp`, `stress` or `armor` marks: `mark`,
 * `clear`, `set`; Hope: `gain`, `clear`, `set`) by a literal whole amount, without `target` or `as`. The host applies it as the
 * effect lifecycle applies an expiry consequence (capped by the track's slots, never below 0), so a reaction to a state the host
 * changes too (Hope spent on the host) is never missed. Task Z4: also the only steps of an `armor.cleared` rule.
 */
export function isLiteralTrackChange(step: Step | undefined): boolean {
  if (step?.type !== 'change' || step.target !== undefined || step.as !== undefined) return false;
  if (typeof step.amount !== 'number' || !Number.isInteger(step.amount) || step.amount < 0 || step.amount > 2147483647) return false;
  const track = isObject(step.resource) ? (step.resource as { track?: unknown }).track : undefined;
  if (track === 'hope') return ['gain', 'clear', 'set'].includes(step.operation);
  return (track === 'hp' || track === 'stress' || track === 'armor') && ['mark', 'clear', 'set'].includes(step.operation);
}

export function isExpiryConsequence(step: Step): boolean {
  if (step.type === 'report') return step.values === undefined;
  if (step.type !== 'change' || step.target !== undefined || step.as !== undefined) return false;
  if (typeof step.amount !== 'number' && step.amount !== 'all') return false;
  const ref = step.resource as Record<string, unknown>;
  return typeof ref.track === 'string' ? CONSEQUENCE_TRACKS.includes(ref.track) : typeof ref.resource === 'string';
}
const PASSIVE_STEPS = new Set<string>([...PASSIVE_ONLY, 'grant', 'let', 'branch', 'forEach', 'call']);
/**
 * Steps a claim rule (task G3b2) may run: the claimant's sheet runs a rule of another character's source, so it changes only the
 * claimant's own tracks and effects, never the source's state, pools or the posted roll.
 */
export const CLAIM_SOURCE_TRACKS: readonly string[] = ['hp', 'stress', 'armor', 'hope'];
const isClaimSourceExpression = (value: unknown): boolean => typeof value === 'object' && value !== null
  && (value as { expr?: unknown }).expr === 'event.claim.source';
/**
 * A claim-rule `change` of the inviting character (task G3c): it marks hp, stress or armor or gains hope (a cost or a reward, never
 * a clear or a set) of the inviting character, not a sheet or source resource.
 */
export const isClaimSourceTarget = (step: { target?: unknown; resource?: unknown; operation?: unknown }): boolean =>
  isClaimSourceExpression(step.target) && typeof step.resource === 'object' && step.resource !== null && 'track' in step.resource
  && CLAIM_SOURCE_TRACKS.includes((step.resource as { track: string }).track) && (step.operation === 'mark' || step.operation === 'gain');
export const CLAIM_STEPS = new Set<string>(['spend', 'change', 'applyEffect', 'removeEffect', 'report', 'roll', 'let', 'branch',
  'forEach', 'call', 'require', 'requestAmount', 'choose']);
/** `extraDie` is in neither set: before a roll it adds a die of `size`, after a roll (task G2e) the host rolls an extra Hope or Fear die. */
const BEFORE_ROLL_DICE = new Set<string>(['advantage', 'disadvantage', 'ignoreDisadvantage', 'advantageDie',
  'disadvantageDie', 'replaceDie', 'helperDie']);
const AFTER_ROLL_DICE = new Set<string>(['bonus', 'swap', 'reroll', 'repeat']);
const DAMAGE_AMOUNT = new Set<string>(['reduce', 'thresholds', 'severity', 'hp', 'armorSlots', 'armorSeverity', 'saveArmor',
  'markedHp', 'armorCost', 'markStress']);
/**
 * Inline controls are rendered by a code-owned dialog: the roll dialog for a before-roll rule and, since task L2b, the incoming-damage
 * dialog for a `damage.before` rule (a quantity and a choice of the option).
 */
const inlineRule = (trigger: Trigger | undefined) => trigger?.type === 'roll' && trigger.phase === 'before'
  || trigger?.type === 'event' && trigger.event === 'damage.before';
const INLINE_CONTEXT = 'Inline controls must precede other steps of a before-roll or damage.before rule';
const DAMAGE_SCOPE: ValueType = { object: { amount: 'number', severity: 'number', markedHp: 'number', type: 'string' } };
/** Task K2: the event scope of an `actor: "source"` end: the applying actor's host damage notification carries the severity only. */
const SOURCE_DAMAGE_SCOPE: ValueType = { object: { damage: { object: { severity: 'number' } } } };

/**
 * Task RD1: the marked HP, Stress and Armor Slots and the Hope of the character as the rest started (after the previous rest's
 * locks were released), read by every rest event (`event.rest.start`).
 */
const REST_START: ValueType = { object: { hp: 'number', stress: 'number', armor: 'number', hope: 'number' } };
const REST_DIE: ValueType = { object: { index: 'number', expression: 'string', value: 'number' } };
/** Task Z2: a rest report reroll is offered on the report's dice and rerolls only there. */
export const REROLL_REST_DIE_CONTEXT = 'rerollRestDie must be directly in a rest.reported rule';
/** Task RD1: a rest choice or a downtime action rule, the rules that may declare `restConfig` outside a passive rule. */
export const restRule = (trigger: Trigger | undefined): boolean => trigger?.type === 'event'
  && (REST_EVENTS as readonly string[]).includes(trigger.event)
  || trigger?.type === 'action' && (trigger.timing === 'downtime' || trigger.timing === 'rest');
export const REST_CONFIG_CONTEXT = 'restConfig must be directly in a passive rule, a rest choice (an optional rule on a rest event) or a downtime action rule';

export function eventScope(event: string): ValueType | undefined {
  switch (event) {
    case 'rest.started': case 'rest.completed': case 'rest.ended':
      return { object: { rest: { object: { kind: 'string', start: REST_START } } } };
    case 'rest.move': return { object: { rest: { object: { kind: 'string', move: 'string', ally: 'boolean', start: REST_START } } } };
    // Task Z2: a die of a posted rest report (its position on the report, dice text and value).
    case 'rest.reported': return { object: { rest: { object: { kind: 'string', die: REST_DIE } } } };
    // Task L3: a mitigation's consequences also read the HP the damage would have marked without the option (v1
    // `endEffectIfNoHp`); 0 before the damage is resolved and for a negated damage.
    case 'damage.before': return { object: { damage: { object: { ...(DAMAGE_SCOPE as { object: Record<string, ValueType> }).object, markedHpWithout: 'number' } } } };
    // Task L2c: after the damage, also the Armor Slots the damage and its costs marked (v1 `noArmorMarked`).
    case 'damage.after': return { object: { damage: { object: { ...(DAMAGE_SCOPE as { object: Record<string, ValueType> }).object, armorMarked: 'number' } } } };
    case 'damage.dealt': return { object: { damage: { object: { amount: 'number', type: 'string' } } } };
    // Task G3a: `damage` tells HP marked by damage application from HP marked by any other saved sheet change, which also
    // reports the Stress that change marked.
    case 'hp.marked': return { object: { marked: { object: { count: 'number', damage: 'boolean', stress: 'number' } } } };
    case 'action.used': return { object: { action: { object: { source: 'string' } } } };
    case 'attack.made': return { object: { roll: 'roll' } };
    case 'effect.applied': case 'effect.removed':
      return { object: { effect: { object: { key: 'string', kind: 'string' } } } };
    // Task G3h: why the effect expired: "duration" (a rest, scene or session ended it) or "lifecycle" (an end or while).
    case 'effect.expired': return { object: { effect: { object: { key: 'string', kind: 'string', cause: 'string' } } } };
    // Task J0: entities a summonEntities step added to one of the source's entity pools (its local resource ID and how many).
    case 'entities.summoned': return { object: { entities: { object: { resource: 'string', count: 'number' } } } };
    // Task Z4: the Armor Slots an Armor clear asked for and the ones it cleared (at most the marked ones).
    case 'armor.cleared': return { object: { armor: { object: { requested: 'number', cleared: 'number' } } } };
    default: return undefined;
  }
}

function scopeFor(declared: Declarations, parameters: Record<string, ValueType>, trigger?: Trigger): Record<string, ValueType> {
  const scope: Record<string, ValueType> = {
    actor: 'actor', source: { object: { id: 'string', name: 'string', category: 'string' } },
    gm: { object: { fear: 'number' } },
    resources: { object: Object.fromEntries([...declared.resources].map(id => [id, 'number' as const])) },
    state: { object: Object.fromEntries(declared.states) },
    entities: { object: Object.fromEntries([...declared.entities.keys()].map(kind => [kind, { array: 'entity' as const, maxItems: 1000 }])) },
    modes: { object: Object.fromEntries([...declared.modes].map(group => [group, 'string' as const])) },
    character: { object: { class: 'string', subclass: 'string', ancestries: { array: 'string', maxItems: 2 }, community: 'string', ancestry: 'string', ancestryFeature: { optional: 'string' } } },
    params: { object: parameters }, results: { object: {} }, locals: { object: {} },
  };
  if (trigger?.type === 'roll') scope.event = { object: { roll: trigger.phase === 'before' ? ROLL_CONTEXT : 'roll' } };
  // Task G3c: a claim rule reads the inviting character as `event.claim.source`.
  if (trigger?.type === 'claim') scope.event = { object: { claim: { object: { source: 'actor' } } } };
  if (trigger?.type === 'event') {
    const event = eventScope(trigger.event);
    if (event) scope.event = event;
  }
  return scope;
}

function fork(context: Context): Context {
  return { ...context, scope: structuredClone(context.scope) };
}

function storable(type: StateType): ValueType {
  return typeof type === 'object' && 'array' in type ? { array: type.array, maxItems: type.maxItems } : type;
}

function nested(step: Step): Step[][] {
  switch (step.type) {
    case 'branch': return [step.then, step.else ?? []];
    case 'forEach': return [step.steps];
    case 'table': return step.outcomes.map(outcome => outcome.steps ?? []);
    default: return [];
  }
}

/** Nested step lists with their JSON Pointer suffix below the step. */
function nestedPaths(step: Step): [Step[], string][] {
  switch (step.type) {
    case 'branch': return [[step.then, '/then'], [step.else ?? [], '/else']];
    case 'forEach': return [[step.steps, '/steps']];
    case 'table': return step.outcomes.map((outcome, i) => [outcome.steps ?? [], `/outcomes/${i}/steps`]);
    default: return [];
  }
}

function walk(steps: Step[], visit: (step: Step) => void): void {
  for (const step of steps) {
    visit(step);
    nested(step).forEach(children => walk(children, visit));
  }
}

function checkType(type: ValueType, path: string, definitions: boolean, inOptional = false): void {
  if (typeof type === 'string') return;
  if ('definition' in type) {
    if (!definitions) reject(path, 'type', 'Effect and rule definitions are only available to registered handlers');
    return;
  }
  if ('optional' in type) {
    if (inOptional) reject(path, 'type', 'Optional types cannot be nested');
    checkType(type.optional, `${path}/optional`, definitions, true);
  } else if ('array' in type) checkType(type.array, `${path}/array`, definitions);
  else if ('object' in type)
    for (const [key, child] of Object.entries(type.object)) checkType(child, pointer(`${path}/object`, key), definitions);
}

function isOptional(type: ValueType): boolean {
  return typeof type === 'object' && 'optional' in type;
}

function definitionKind(type: ValueType): DefinitionKind | undefined {
  const inner = typeof type === 'object' && 'optional' in type ? type.optional : type;
  return typeof inner === 'object' && 'definition' in inner ? inner.definition : undefined;
}

/**
 * Task F4: whether a rule is a roll reward bonus: an automatic after-roll rule for the roller's own roll, with no claims, chat
 * section or presentation, whose steps are all `rollReward`. Its amounts are added to the roll's one reward claim (the Hope, and
 * on a critical the Stress, claimed from a successful roll with Hope) when the trigger and condition match the posted roll; it
 * never runs as a trigger. Task TX2a: derived from the trigger, steps and presentation only; `label`, `description` and `texts`
 * are display data and never change the classification (it used to require their absence).
 */
export function isRollRewardRule(rule: Rule): boolean {
  const trigger = rule.trigger;
  return trigger.type === 'roll' && trigger.phase === 'after' && trigger.activation === 'automatic'
    && (trigger.audience ?? 'self') === 'self' && trigger.repeatable === undefined && trigger.group === undefined
    && trigger.groupScope === undefined && trigger.section === undefined
    && rule.presentation === undefined
    && rule.steps.length > 0 && rule.steps.every(step => step.type === 'rollReward' && step.instead === undefined);
}

/**
 * Whether a rule is a passive roll modifier: an automatic before-roll rule without `presentation` whose steps are all
 * `rollModifier`. Such a rule is the v2 form of a v1 roll-scoped `modifier`: the sheet folds it into the roll's bonus
 * (`collectPassiveRollModifiers`) instead of listing it as an option row. Rules with a `presentation` stay option rows.
 * Task TX2a: derived from the trigger, steps and presentation only; `label`, `description` and `texts` are display data and
 * never change the classification (it used to require their absence).
 */
export function isPassiveRollModifier(rule: Rule): boolean {
  const trigger = rule.trigger;
  return trigger.type === 'roll' && trigger.phase === 'before' && trigger.activation === 'automatic'
    && rule.presentation === undefined
    && rule.steps.length > 0 && rule.steps.every(step => step.type === 'rollModifier');
}

/** A rule's player-visible text that must be set explicitly (task TX2b): its `label` or one of its `texts` fields. */
export type RequiredText = 'label' | 'button' | 'chatButton' | 'roll' | 'reportTitle' | 'name' | 'option' | 'applied' | 'doubled' | 'combo';

/** Steps whose roll is titled by the rule's `texts.roll`. */
const ROLL_REQUEST_STEPS: ReadonlySet<string> = new Set(['requestRoll', 'requestChatRoll', 'requestDamage', 'repostRoll']);
/** Before-roll steps whose roll contribution is labelled by the rule's `texts.applied` (breakdown line, damage multiplier). */
const APPLIED_STEPS: ReadonlySet<string> = new Set(['rollModifier', 'outgoingDamage']);

/**
 * Task TX2b: the texts a rule must set, by what the app shows of it (docs/AUTOMATION_V2_SCHEMA.md, "Required texts"). Every text a
 * player sees is explicit data, so a missing one is a validation error (code `texts`), never a default in code:
 * - every rule that runs (all but passive rules, passive roll modifiers and roll reward bonuses): `label` (run notices, commit
 *   label, the `{label}` placeholder);
 * - a passive roll modifier: `applied` (its roll breakdown line);
 * - an action: `button` when the sheet shows it (action timing, not chat-only, not hidden), `chatButton` when the chat offers it
 *   (visibility `chat`/`both`, `offer: "allyDamage"`), `reportTitle` when it reports (action timing, not `noReport`); a downtime
 *   or rest action (a rest choice): `button`;
 * - an action or roll rule that requests, posts or reposts a roll (a Duality `repeat` too): `roll`;
 * - a before-roll rule: `name` and `option` (its option row and run label), `applied` when it adds a roll modifier or outgoing
 *   damage, `doubled` when its outgoing damage doubles the roll (`multiplier: 2`, task TX3b), `combo` when it starts a combo;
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
  const steps: Step[] = [];
  walk(rule.steps, step => steps.push(step));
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
        // Task TX3b: the doubling entry's and the Combo Dice's breakdown labels.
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

/** Task TX2b: the message of a rule's missing required text (identical in the host's AutomationValidator). */
export function missingTextMessage(field: RequiredText): string {
  return field === 'label' ? 'This rule requires a label: every player-visible text is set explicitly'
    : `This rule requires texts.${field}: every player-visible text is set explicitly`;
}

/**
 * Task TX3b: a step's player-visible text that must be set explicitly, by what the app shows of it (identical in the host's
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
    // Task TX3c: a death-move declaration's texts by its kind (`DEATH_MOVE_TEXTS`), in its `texts` object.
    case 'deathMove': return step.move === undefined && step.kind !== undefined && Object.hasOwn(DEATH_MOVE_TEXTS, step.kind)
      ? DEATH_MOVE_TEXTS[step.kind].map(field => `texts.${field}` as const) : [];
    // Task TX3c: the companion's attack row and command texts.
    case 'companion': return COMPANION_TEXTS.map(field => `texts.${field}` as const);
    case 'companionIntercept': return ['confirm'];
    default: return [];
  }
}

/** Task TX3b/TX3c: a required step text: a field of the step, or (`texts.<field>`) of its `texts` object. */
export type RequiredStepText = 'unavailable' | 'label' | 'confirm' | `texts.${DeathMoveText | CompanionText}`;

/** Task TX3c: a step's value of a required text field (`requiredStepTexts`), read from its `texts` object for `texts.<field>`. */
export function stepTextValue(step: Step, field: RequiredStepText): unknown {
  const record = step as Record<string, unknown>;
  if (!field.startsWith('texts.')) return record[field];
  const texts = record.texts;
  return isObject(texts) ? texts[field.slice('texts.'.length)] : undefined;
}

/** The damage dice rules of a `damageRules` step (every field but the damage type choice and the label). */
const DAMAGE_RULE_FIELDS = ['extraDice', 'dropLowest', 'maximumOnes', 'proficiencyOnly', 'onesAs', 'onesBonus', 'explode'] as const;

/** Task TX3b: the required step texts (`requiredStepTexts`) a step does not set (blank counts as missing). */
export function missingStepTexts(step: Step): RequiredStepText[] {
  return requiredStepTexts(step).filter(field => {
    const value = stepTextValue(step, field);
    return typeof value !== 'string' || !value.trim();
  });
}

/** Task TX3b: the message of a step's missing required text (identical in the host's AutomationValidator). */
export function missingStepTextMessage(field: string): string {
  return `This step requires ${field}: every player-visible text is set explicitly`;
}

/**
 * Task I8: whether a rule is an alternative roll reward: an optional after-roll rule for the roller's own roll (audience self, not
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

const INSTEAD_REWARD_CONTEXT = 'rollReward instead requires an optional after-roll rule for the roller (audience self, not repeatable) with one top-level rollReward instead step without amounts and at least one other step';

const userInvoked = (trigger: Trigger): boolean => trigger.type === 'action' || trigger.type === 'claim'
  || trigger.type === 'roll' && trigger.activation !== 'automatic'
  || trigger.type === 'event' && trigger.activation !== undefined && trigger.activation !== 'automatic';

class Validator {
  private readonly templates = new Map<string, { value: Template; path: string }>();
  private readonly own: string[] = [];
  private readonly sizes = new Map<string, { count: number; depth: number }>();
  private readonly templateContexts = new Set<string>();
  private readonly handlers: Readonly<Record<string, Signature>>;
  /** Task L2c: the depth of effect automation being validated (an effect's damage.after rules and unarmored base never run). */
  private effectDepth = 0;
  private readonly catalogs?: CatalogIds;
  /** Task L3: the typed saved bindings of the effect instance being validated (`ValidationOptions.params`). */
  private readonly params: Record<string, ValueType>;

  constructor(private readonly category: Category | undefined, templates: readonly Template[] | undefined,
    options: ValidationOptions) {
    this.handlers = options.handlers ?? {};
    this.catalogs = options.catalogs;
    this.params = { ...options.params ?? {} };
    for (const [i, template] of (options.templates ?? []).entries()) {
      if (this.templates.has(template.id)) reject(`/options/templates/${i}/id`, 'duplicate', `Duplicate template "${template.id}"`);
      this.templates.set(template.id, { value: template, path: `/options/templates/${i}` });
    }
    for (const [i, template] of (templates ?? []).entries()) {
      const path = `/templates/${i}`;
      if (this.templates.has(template.id)) reject(`${path}/id`, 'duplicate', `Duplicate template "${template.id}"`);
      this.templates.set(template.id, { value: template, path });
      this.own.push(template.id);
    }
  }

  validateTemplates(): void {
    for (const id of this.own) this.templateSize(id, `${this.templates.get(id)!.path}/id`, []);
    for (const id of this.own) {
      const { value, path } = this.templates.get(id)!;
      for (const [name, type] of Object.entries(value.parameters)) checkType(type, pointer(`${path}/parameters`, name), false);
      if (value.returns) checkType(value.returns.type, `${path}/returns/type`, false);
      const context: Context = { scope: scopeFor(declarations(), value.parameters), declared: declarations() };
      this.steps(value.steps, `${path}/steps`, context);
      if (value.returns) this.value(value.returns.value, `${path}/returns/value`, context, value.returns.type);
    }
  }

  validateEntries(entries: Catalog['entries']): void {
    const ids = new Set<string>();
    for (const [i, entry] of entries.entries()) {
      if (ids.has(entry.id)) reject(`/entries/${i}/id`, 'duplicate', `Duplicate entry ID "${entry.id}"`);
      ids.add(entry.id);
      this.source(entry, `/entries/${i}`);
    }
  }

  private source(source: CatalogSource, path: string): void {
    if (source.automation) this.automation(source.automation, `${path}/automation`, undefined, this.params);
    for (const key of ['features', 'spells'] as const)
      source[key]?.forEach((child, i) => this.source(child, `${path}/${key}/${i}`));
  }

  private automation(automation: Automation, path: string,
    inventory = this.category === 'items' || this.category === 'consumables',
    parameters: Record<string, ValueType> = {}, singleRulePath?: string): Declarations {
    const declared = declarations();
    const ids = new Set<string>();
    let generatedWeapon = false;
    /** Task J2: at most one companion and one companionTraining declaration per source. */
    const companionSteps = new Set<string>();
    /** Task J0: entity pools by resource, checked against the resource declarations once every rule was read. */
    const entityPools: { resource: string; path: string }[] = [];
    /** Task J1: the forms this source declares, as `<group>/<name>`. */
    const forms = new Set<string>();
    /** Task RD4: a source declares at most one death move. */
    let deathMoveDeclared = false;
    for (const [i, rule] of automation.rules.entries()) {
      // Task F4: a generated weapon is source configuration the sheet reads without running the rule.
      for (const [j, step] of rule.steps.entries()) {
        if (step.type !== 'generatedWeapon') continue;
        const at = `${singleRulePath ?? `${path}/rules/${i}`}/steps/${j}`;
        if (rule.trigger.type !== 'passive' || rule.condition !== undefined)
          reject(at, 'context', 'A generated weapon requires an unconditional passive rule');
        if (generatedWeapon) reject(at, 'duplicate', 'A source grants at most one generated weapon');
        generatedWeapon = true;
      }
      if (ids.has(rule.id)) reject(`${path}/rules/${i}/id`, 'duplicate', `Duplicate rule "${rule.id}"`);
      // Task N2: state field edits run as a one-step rule with this ID (surfaces.ts stateFieldEdit).
      if (rule.id === 'state-field') reject(`${path}/rules/${i}/id`, 'reserved', 'The rule ID "state-field" is reserved for state field edits');
      ids.add(rule.id);
      for (const [j, step] of rule.steps.entries()) {
        if ((HOST_MARKERS as readonly string[]).includes(step.type) && rule.condition !== undefined)
          reject(`${singleRulePath ?? `${path}/rules/${i}`}/steps/${j}`, 'context', 'Token light and movement markers require an unconditional passive rule');
        if (step.type === 'counterMax' && rule.condition !== undefined)
          reject(`${singleRulePath ?? `${path}/rules/${i}`}/steps/${j}`, 'context', COUNTER_MAX_CONTEXT);
        if (step.type === 'companion' || step.type === 'companionTraining' || step.type === 'unarmoredBase'
          || step.type === 'creation' || step.type === 'ignoreWeaponBurden') {
          const at = `${singleRulePath ?? `${path}/rules/${i}`}/steps/${j}`;
          const message = step.type === 'unarmoredBase' ? UNARMORED_CONTEXT : step.type === 'creation' || step.type === 'ignoreWeaponBurden' ? CREATION_CONTEXT : COMPANION_CONTEXT;
          if (rule.trigger.type !== 'passive' || rule.condition !== undefined) reject(at, 'context', message);
          if (companionSteps.has(step.type)) reject(at, 'duplicate', `A source declares at most one ${step.type} step`);
          companionSteps.add(step.type);
        }
        if ((step.type === 'helpExperiences' || step.type === 'helpEvasion') && rule.condition !== undefined)
          reject(`${singleRulePath ?? `${path}/rules/${i}`}/steps/${j}`, 'context', HELP_MARKER_CONTEXT);
        if (step.type === 'helpAlly' && (rule.trigger.type !== 'action' || rule.steps.filter(item => item.type === 'helpAlly').length > 1))
          reject(`${singleRulePath ?? `${path}/rules/${i}`}/steps/${j}`, 'context', HELP_ALLY_CONTEXT);
        if (step.type === 'helpEvasion') {
          // The host spends a use of this counter when it gives the Evasion, so its maximum must be a number it can read.
          const counter = automation.rules.flatMap(item => item.steps)
            .find((item): item is Extract<Step, { type: 'counter' }> => item.type === 'counter' && item.id === step.counter);
          if (!counter) reject(`${singleRulePath ?? `${path}/rules/${i}`}/steps/${j}/counter`, 'reference', `Undeclared counter "${step.counter}"`);
          if (typeof counter.max !== 'number')
            reject(`${singleRulePath ?? `${path}/rules/${i}`}/steps/${j}/counter`, 'value', 'The counter of helpEvasion needs a literal maximum');
        }
        if (step.type === 'deathMove') {
          // Task RD4: a death-move action opens the core dialog; a declaration is read by the code-owned death resolution.
          const at = `${singleRulePath ?? `${path}/rules/${i}`}/steps/${j}`;
          if (step.move !== undefined) {
            if (step.kind !== undefined || step.moves !== undefined || step.bonus !== undefined || step.counter !== undefined
              || step.texts !== undefined)
              reject(at, 'value', DEATH_MOVE_FIELDS);
            if (rule.trigger.type !== 'action' || (rule.trigger.timing ?? 'action') !== 'action')
              reject(at, 'context', DEATH_MOVE_ACTION_CONTEXT);
          } else {
            if (step.kind === undefined) reject(at, 'value', DEATH_MOVE_SHAPE);
            if (rule.trigger.type !== 'passive' || rule.condition !== undefined) reject(at, 'context', DEATH_MOVE_CONTEXT);
            if ((step.kind === 'lifeWard') !== (this.effectDepth > 0)) reject(at, 'context', LIFE_WARD_CONTEXT);
            if (deathMoveDeclared) reject(at, 'duplicate', 'A source declares at most one death move');
            deathMoveDeclared = true;
            if (step.counter !== undefined) {
              if (step.kind === 'hopeBonus' || step.kind === 'undying' || step.kind === 'lifeWard')
                reject(`${at}/counter`, 'value', `A ${step.kind} death move spends no use; remove counter`);
              const counter = automation.rules.flatMap(item => item.steps)
                .find((item): item is Extract<Step, { type: 'counter' }> => item.type === 'counter' && item.id === step.counter);
              if (!counter) reject(`${at}/counter`, 'reference', `Undeclared counter "${step.counter}"`);
              if (typeof counter.max !== 'number') reject(`${at}/counter`, 'value', 'The counter of a death move needs a literal maximum');
            }
          }
        }
        if (step.type === 'entityPool') {
          const at = `${singleRulePath ?? `${path}/rules/${i}`}/steps/${j}`;
          if (rule.trigger.type !== 'passive' || rule.condition !== undefined) reject(at, 'context', ENTITY_POOL_CONTEXT);
          if (entityPools.some(pool => pool.resource === step.resource))
            reject(`${at}/resource`, 'duplicate', `Resource "${step.resource}" already counts entities of this source`);
          entityPools.push({ resource: step.resource, path: `${at}/resource` });
        }
        if (step.type === 'form' || step.type === 'formWaiver') {
          const at = `${singleRulePath ?? `${path}/rules/${i}`}/steps/${j}`;
          if (rule.trigger.type !== 'passive' || rule.condition !== undefined) reject(at, 'context', FORM_CONTEXT);
          // Task J1: a form is found by its name within its family, so a source declares each name once.
          if (step.type === 'form') {
            const key = `${step.group}/${step.name}`;
            if (forms.has(key)) reject(`${at}/name`, 'duplicate', `Form "${step.name}" of "${step.group}" is already declared by this source`);
            forms.add(key);
          }
        }
        if (!(DECLARATIONS as readonly string[]).includes(step.type)) continue;
        const declarationPath = `${singleRulePath ?? `${path}/rules/${i}`}/steps/${j}`;
        if (rule.trigger.type !== 'passive' || rule.condition !== undefined)
          reject(declarationPath, 'declaration', 'Resources, counters and state require an unconditional passive rule');
        const declaration = step as Extract<Step, { type: typeof DECLARATIONS[number] }>;
        const local = declaration.type === 'resource' || declaration.type === 'bindPool';
        const duplicate = local ? declared.resources.has(declaration.id)
          : declaration.type === 'counter' ? declared.counters.has(declaration.id) : declared.states.has(declaration.id);
        if (duplicate) reject(`${declarationPath}/id`, 'duplicate', `Duplicate ${local ? 'resource' : declaration.type} "${declaration.id}"`);
        if (declaration.type === 'resource' && declaration.pool !== undefined) {
          if (declared.pools.has(declaration.pool)) reject(`${declarationPath}/pool`, 'duplicate', `Duplicate pool "${declaration.pool}"`);
          if ([...declared.bindings.values()].some(binding => binding.pool === declaration.pool))
            reject(`${declarationPath}/pool`, 'reference', `This source shares pool "${declaration.pool}"; it cannot also bind it`);
          declared.pools.add(declaration.pool);
        }
        if (declaration.type === 'bindPool') {
          if (declared.pools.has(declaration.pool))
            reject(`${declarationPath}/pool`, 'reference', `This source shares pool "${declaration.pool}"; it cannot also bind it`);
          if ([...declared.bindings.values()].some(binding => binding.pool === declaration.pool))
            reject(`${declarationPath}/pool`, 'duplicate', `Pool "${declaration.pool}" is already bound`);
          declared.bindings.set(declaration.id, { pool: declaration.pool, access: declaration.access });
        }
        if (local) declared.resources.add(declaration.id);
        else if (declaration.type === 'counter') declared.counters.add(declaration.id);
        else declared.states.set(declaration.id, declaration.optional ? { optional: storable(declaration.valueType) } : storable(declaration.valueType));
      }
      walk(rule.steps, step => {
        if (step.type === 'createEntity') {
          const stats = declared.entities.get(step.kind) ?? new Set<string>();
          Object.keys(step.stats).forEach(stat => stats.add(stat));
          declared.entities.set(step.kind, stats);
        } else if (step.type === 'setMode') declared.modes.add(step.group);
      });
    }
    // Task J0: an entity pool counts entities in a local resource the source can change: its own resource, or a pool binding with
    // write access.
    for (const pool of entityPools) {
      if (!declared.resources.has(pool.resource)) reject(pool.path, 'reference', `Undeclared resource "${pool.resource}"`);
      if (declared.bindings.get(pool.resource)?.access === 'read')
        reject(pool.path, 'reference', `The pool binding "${pool.resource}" is read-only; entities need a resource the source can change`);
    }
    this.texts(automation.texts, `${path}/texts`);
    // Task N2: an editable state field names a declared number state (optional or not), once. Task I3: or an enum state (a
    // choice field); `once` (an optional state only) makes the field read-only once it holds a value.
    const fields = new Set<string>();
    // Task RD3: the counter the card's Spellcast roll spends is declared by the source.
    const spellcastCounter: unknown = automation.presentation?.spellcastCounter;
    if (typeof spellcastCounter === 'string' && !declared.counters.has(spellcastCounter))
      reject(`${path}/presentation/spellcastCounter`, 'reference', `Undeclared counter "${spellcastCounter}"`);
    automation.presentation?.stateFields?.forEach((field, i) => {
      const at = `${path}/presentation/stateFields/${i}/state`;
      const type = declared.states.get(field.state);
      if (!type) reject(at, 'reference', `Undeclared state "${field.state}"`);
      const optional = typeof type === 'object' && 'optional' in type;
      const inner = optional ? type.optional : type;
      if (inner !== 'number' && !(typeof inner === 'object' && 'enum' in inner))
        reject(at, 'state', `State field "${field.state}" must be a number or enum state`);
      if (field.once && !optional)
        reject(`${path}/presentation/stateFields/${i}/once`, 'state', `State field "${field.state}" can only be set once when its state is optional`);
      if (fields.has(field.state)) reject(at, 'duplicate', `Duplicate state field "${field.state}"`);
      fields.add(field.state);
    });
    const stats = new Set([...declared.entities.values()].flatMap(set => [...set]));
    automation.rules.forEach((rule, i) => {
      const rulePath = singleRulePath ?? `${path}/rules/${i}`;
      this.measure(rule.steps, `${rulePath}/steps`, []);
      const context: Context = { scope: scopeFor(declared, parameters, rule.trigger), declared, trigger: rule.trigger, inventory, stats,
        rules: automation.rules };
      this.rule(rule, rulePath, context);
    });
    return declared;
  }

  private rule(rule: Rule, path: string, context: Context): void {
    if (userInvoked(rule.trigger) && !rule.label)
      reject(`${path}/label`, 'label', 'User-invoked rules require a label');
    if (rule.trigger.type === 'roll') {
      if (rule.trigger.defaultOn !== undefined && (rule.trigger.phase !== 'before' || rule.trigger.activation !== 'optional'))
        reject(`${path}/trigger/defaultOn`, 'trigger', 'defaultOn is only valid for optional before-roll choices');
      if (rule.trigger.activation === 'required' && rule.trigger.phase !== 'before')
        reject(`${path}/trigger/activation`, 'trigger', 'Required selection only applies before a roll');
      if (rule.trigger.section !== undefined && rule.trigger.phase !== 'after')
        reject(`${path}/trigger/section`, 'trigger', 'Chat sections only apply after a roll');
      for (const field of ['repeatable', 'group'] as const)
        if (rule.trigger[field] !== undefined && rule.trigger.phase !== 'after')
          reject(`${path}/trigger/${field}`, 'trigger', 'Roll claims only apply after a roll');
      if (rule.trigger.groupScope !== undefined && rule.trigger.group === undefined)
        reject(`${path}/trigger/groupScope`, 'trigger', 'groupScope requires a claim group');
    }
    if (rule.trigger.type === 'event') {
      const { activation, defaultOn, event } = rule.trigger;
      if ((activation !== undefined || defaultOn !== undefined) && event !== 'damage.before' && event !== 'rest.reported'
          && !(REST_EVENTS as readonly string[]).includes(event))
        reject(`${path}/trigger/${activation !== undefined ? 'activation' : 'defaultOn'}`, 'trigger',
          'Activation only applies to damage.before and rest choices');
      // Task Z2: a rest report's die is rerolled by a button of the report.
      if (event === 'rest.reported' && (activation !== 'optional' || defaultOn !== undefined))
        reject(`${path}/trigger/activation`, 'trigger', 'A rest.reported rule is optional, without defaultOn');
      if (event === 'damage.after' && (this.category !== 'domain-cards' || this.effectDepth > 0)) reject(`${path}/trigger/event`, 'context', DAMAGE_AFTER_CONTEXT);
      // Task RD1: the rest dialog offers a rest choice as a switch, so it is optional (or automatic: always on).
      if ((REST_EVENTS as readonly string[]).includes(event) && activation === 'required')
        reject(`${path}/trigger/activation`, 'trigger', 'A rest choice is optional or automatic');
      if (defaultOn !== undefined && activation !== 'optional')
        reject(`${path}/trigger/defaultOn`, 'trigger', 'defaultOn is only valid for optional choices');
    }
    // Task RD1: the rest reads one restConfig of a rest choice or downtime action rule.
    if (restRule(rule.trigger) && rule.steps.filter(step => step?.type === 'restConfig').length > 1) {
      const second = rule.steps.findIndex((step, j) => step?.type === 'restConfig' && rule.steps.slice(0, j).some(prior => prior?.type === 'restConfig'));
      reject(`${path}/steps/${second}`, 'duplicate', 'A rest choice or downtime action declares one restConfig');
    }
    if (rule.trigger.type === 'watch') {
      this.value(rule.trigger.condition, `${path}/trigger/condition`, context, 'boolean');
      if (rule.trigger.given !== undefined) this.value(rule.trigger.given, `${path}/trigger/given`, context, 'boolean');
    }
    // Task G3h: the effect lifecycle applies an effect.expired rule's steps itself, browser and host alike.
    if (rule.trigger.type === 'event' && rule.trigger.event === 'effect.expired')
      rule.steps.forEach((step, j) => { if (!isExpiryConsequence(step)) reject(`${path}/steps/${j}`, 'context', EXPIRY_CONTEXT); });
    // Task Z4: every Armor clear applies the equipped armor's armor.cleared rules itself (browser, runtime and host alike).
    if (rule.trigger.type === 'event' && rule.trigger.event === 'armor.cleared') {
      if (this.category !== 'armor' || this.effectDepth > 0) reject(`${path}/trigger/event`, 'context', ARMOR_CLEARED_CONTEXT);
      rule.steps.forEach((step, j) => {
        if (!isLiteralTrackChange(step) || (step as { resource?: { track?: unknown } }).resource?.track === 'armor')
          reject(`${path}/steps/${j}`, 'context', ARMOR_CLEARED_STEPS);
      });
    }
    if (rule.presentation?.confirm !== undefined && !userInvoked(rule.trigger))
      reject(`${path}/presentation/confirm`, 'presentation', 'Confirmation text only applies to user-invoked rules');
    // An after-roll rule reports too (task G2c: one whose own roll is its record does not).
    if (rule.presentation?.noReport !== undefined && (rule.presentation.noReport !== true
        || rule.trigger.type !== 'action' && !(rule.trigger.type === 'roll' && rule.trigger.phase === 'after')))
      reject(`${path}/presentation/noReport`, 'presentation', 'noReport must be true and only applies to action and after-roll rules');
    // Task Z5: an after-roll rule may report only its own lines too (Zone of Protection's activation).
    if (rule.presentation?.explicitReport !== undefined && (rule.presentation.explicitReport !== true
        || rule.trigger.type !== 'action' && !(rule.trigger.type === 'roll' && rule.trigger.phase === 'after')))
      reject(`${path}/presentation/explicitReport`, 'presentation', 'explicitReport must be true and only applies to action and after-roll rules');
    // Task L2c: a damage.before rule (a mitigation option) may carry `optionId` only: the option that keeps its effect (`unlessOption`).
    const damageOption = rule.trigger.type === 'event' && rule.trigger.event === 'damage.before';
    if ((rule.presentation?.selectionGroup !== undefined || rule.presentation?.optionValue !== undefined
        || rule.presentation?.optionDice !== undefined || rule.presentation?.mergeRollModifier !== undefined
        || rule.presentation?.optionId !== undefined && !damageOption || rule.presentation?.optionOwnUses !== undefined)
      && (rule.trigger.type !== 'roll' || rule.trigger.phase !== 'before'))
      reject(`${path}/presentation/selectionGroup`, 'presentation', 'Selection groups apply only to before-roll options');
    if (rule.presentation?.optionOwnUses && !rule.presentation.optionId)
      reject(`${path}/presentation/optionOwnUses`, 'presentation', 'Option-specific uses require an option ID');
    if (rule.presentation?.optionValue !== undefined)
      this.value(rule.presentation.optionValue, `${path}/presentation/optionValue`, context, 'number');
    if (rule.presentation?.optionDice !== undefined)
      this.dice(rule.presentation.optionDice, `${path}/presentation/optionDice`, context);
    this.texts(rule.texts, `${path}/texts`);
    if (rule.followUp !== undefined) this.followUp(rule, path, context);
    if (rule.invite !== undefined) this.invite(rule, path, context);
    if (rule.trigger.type === 'claim' && rule.trigger.opens !== undefined) this.opens(rule, rule.trigger.opens, path);
    if (rule.condition !== undefined) this.value(rule.condition, `${path}/condition`, context, 'boolean');
    // Task F4: roll reward bonuses fold into the roll's one reward claim, so their rule is never run as a trigger.
    const reward = rule.steps.findIndex(step => step.type === 'rollReward');
    const insteadReward = reward >= 0 && (rule.steps[reward] as { instead?: true }).instead === true;
    if (insteadReward && !isInsteadRewardRule(rule)) reject(`${path}/steps/${reward}`, 'context', INSTEAD_REWARD_CONTEXT);
    if (reward >= 0 && !insteadReward && !isRollRewardRule(rule))
      reject(`${path}/steps/${reward}`, 'context', 'rollReward requires an automatic after-roll rule for the roller (audience self, no claims, section or presentation) whose steps are all rollReward');
    optionTableAtTopLevel(rule, path);
    // Task J0: a summon commits as runs of several sources, which a requested roll's paid prefix cannot split.
    const found: string[] = [];
    let requests = false;
    const visit = (steps: Step[], at: string) => steps.forEach((step, j) => {
      if (step.type === 'summonEntities') found.push(`${at}/${j}`);
      if (step.type === 'requestRoll') requests = true;
      nestedPaths(step).forEach(([children, sub]) => visit(children, `${at}/${j}${sub}`));
    });
    visit(rule.steps, `${path}/steps`);
    if (found.length && requests) reject(found[0], 'context', SUMMON_REQUESTED_ROLL);
    this.steps(rule.steps, `${path}/steps`, context, true);
    // Task K9: an expression-valued claim limit is evaluated when the run completes, so it reads the run's results.
    if (rule.invite !== undefined && typeof rule.invite.maxClaims === 'object')
      this.value(rule.invite.maxClaims, `${path}/invite/maxClaims`, context, 'number');
    // Task TX2b: every player-visible text of the rule is explicit (checked last, so a rule's other problems are named first).
    const missing = missingRuleTexts(rule)[0];
    if (missing) reject(missing === 'label' ? `${path}/label` : `${path}/texts/${missing}`, 'texts', missingTextMessage(missing));
  }

  /**
   * A chat follow-up (task G2e): a rule that posts a chat report (an action or an after-roll rule, with a report) names another
   * action rule of the same source that is offered in the chat (`visibility` `chat` or `both`). A template rule has no source rules.
   */
  private followUp(rule: Rule, path: string, context: Context): void {
    const at = `${path}/followUp`;
    if (rule.trigger.type !== 'action' && !(rule.trigger.type === 'roll' && rule.trigger.phase === 'after'))
      reject(at, 'context', 'A chat follow-up belongs to the chat report of an action or an after-roll rule');
    if (rule.presentation?.noReport) reject(at, 'context', 'A rule without a report has no chat report to carry its follow-up');
    // Rules are validated within their automation, so the source's rules are always known here.
    const target = (context.rules ?? []).find(item => item.id === rule.followUp);
    if (!target) reject(at, 'reference', `Unknown rule "${rule.followUp}"`);
    if (target.id === rule.id) reject(at, 'reference', 'A rule cannot be its own follow-up');
    if (target.trigger.type !== 'action' || (target.trigger.visibility ?? 'sheet') === 'sheet')
      reject(at, 'reference', `Rule "${rule.followUp}" must be an action rule offered in the chat (visibility "chat" or "both")`);
  }

  /**
   * Chat claims (task G3b2): a rule that posts a chat report (an action or an after-roll rule, with a report) invites claim rules
   * of the same source, which other characters claim from that report.
   */
  private invite(rule: Rule, path: string, context: Context): void {
    const at = `${path}/invite`;
    if (rule.trigger.type !== 'action' && !(rule.trigger.type === 'roll' && rule.trigger.phase === 'after'))
      reject(at, 'context', 'An invitation belongs to the chat report of an action or an after-roll rule');
    if (rule.presentation?.noReport) reject(at, 'context', 'A rule without a report has no chat report to carry its invitation');
    rule.invite!.rules.forEach((id, i) => {
      const target = (context.rules ?? []).find(item => item.id === id);
      if (!target) reject(`${at}/rules/${i}`, 'reference', `Unknown rule "${id}"`);
      if (target.trigger.type !== 'claim') reject(`${at}/rules/${i}`, 'reference', `Rule "${id}" must be a claim rule`);
    });
  }

  /**
   * The action a claim opens (task G3x, `trigger.opens`): an action rule, offered on the sheet, of a feature the claim rule's own
   * `applyEffect` grants, so the claimant's sheet can run it once the claim was applied.
   */
  private opens(rule: Rule, opens: { effect: string; feature: number; rule: string }, path: string): void {
    const at = `${path}/trigger/opens`;
    let applied: { features?: { automation?: { rules: Rule[] } }[] } | undefined;
    const visit = (steps: Step[]) => steps.forEach(step => {
      if (step.type === 'applyEffect' && applied === undefined && step.effect.key === opens.effect) applied = step.effect;
      nestedPaths(step).forEach(([children]) => visit(children));
    });
    visit(rule.steps);
    if (applied === undefined) reject(`${at}/effect`, 'reference', `The claim applies no effect "${opens.effect}"`);
    const feature = (applied as { features?: { automation?: { rules: Rule[] } }[] }).features?.[opens.feature];
    if (!feature) reject(`${at}/feature`, 'reference', `Effect "${opens.effect}" has no feature ${opens.feature}`);
    const target = feature.automation?.rules.find(item => item.id === opens.rule);
    if (!target || target.trigger.type !== 'action' || target.trigger.visibility === 'chat')
      reject(`${at}/rule`, 'reference', `Rule "${opens.rule}" must be an action rule of the feature that is offered on the sheet`);
  }

  private texts(texts: Automation['texts'], path: string): void {
    if (!texts) return;
    const issues = validateTexts(texts, path);
    if (issues.length) reject(path, 'text', issues[0]);
  }

  private literal(value: string, expected: ValueType | undefined, path: string): ValueType {
    if (typeof expected === 'object' && 'enum' in expected) {
      if (!expected.enum.includes(value)) reject(path, 'enum', `Expected one of ${JSON.stringify(expected.enum)}`);
      return expected;
    }
    if (typeof expected === 'object' && 'catalog' in expected) {
      const ids = this.catalogs?.[expected.catalog];
      if (ids && !ids.includes(value)) reject(path, 'catalog', `Unknown ${expected.catalog} ID "${value}"`);
      return expected;
    }
    return 'string';
  }

  private definition(value: Value, kind: DefinitionKind, path: string, context: Context): ValueType {
    const shape = definitionShapes[kind] as (value: unknown) => boolean;
    if (!shape(value)) throw new CatalogValidationError(shapeDiagnostics(definitionShapes[kind].errors ?? [], path));
    if (kind === 'effect') this.effect(value as unknown as Effect, path, context);
    else this.automation({ rules: [value as unknown as Rule] }, path, false, {}, path);
    return { definition: kind };
  }

  /**
   * Explicit text substitutions (`report.values`, and task I5's `requestChatRoll.values` and `startCountdown.values`): scalar values
   * or bounded arrays of scalars, one for every placeholder of `text`.
   */
  private substitutions(values: Record<string, Value>, text: string, textPath: string, at: string, context: Context,
    builtin: readonly string[] = []): void {
    for (const [key, value] of Object.entries(values)) {
      const type = this.value(value, pointer(`${at}/values`, key), context);
      const scalar = (item: unknown) => ['number', 'string', 'boolean'].some(name => name === item);
      // A bounded array of scalars is listed as its items joined by ", " (task F2: the faces of a roll).
      if (!scalar(type) && !(typeof type === 'object' && 'array' in type && scalar(type.array)))
        reject(pointer(`${at}/values`, key), 'type', 'Report substitutions must be scalar values or arrays of scalar values');
    }
    for (const name of templatePlaceholders(text))
      if (!Object.hasOwn(values, name) && !builtin.includes(name)) reject(textPath, 'text', `Missing report value "{${name}}"`);
  }

  /**
   * Task J1: a form declaration. Its features are nested sources (each validated as its own automation) whose `ends` are end
   * conditions of the composed effect.
   */
  private form(step: FormStep, path: string, context: Context): void {
    step.features?.forEach((feature, i) => {
      const at = `${path}/features/${i}`;
      if (feature.automation) this.automation(feature.automation, `${at}/automation`, false);
      feature.ends?.forEach((end, j) => {
        // The composed effect has no options of its own, and only its holder's events end it.
        if (end.unlessOption !== undefined) reject(`${at}/ends/${j}/unlessOption`, 'context', 'A form feature end cannot keep the effect by an option');
        if (end.actor !== undefined && end.actor !== 'holder') reject(`${at}/ends/${j}/actor`, 'context', 'A form feature end runs on the holder');
        if (end.when === undefined) return;
        const trigger: Trigger = { type: 'event', event: end.event };
        this.value(end.when, `${at}/ends/${j}/when`, { ...context, scope: scopeFor(declarations(), {}, trigger), trigger }, 'boolean');
      });
    });
  }

  private effect(effect: Effect, path: string, context: Context): void {
    // Task I5: only sheet edit mode removes a permanent effect, so nothing else may end it.
    if (effect.duration === 'permanent' && (effect.ends !== undefined || effect.while !== undefined))
      reject(`${path}/${effect.ends !== undefined ? 'ends' : 'while'}`, 'effect', 'A permanent effect ends only in sheet edit mode; remove its ends and while');
    // Task J5: HP an effect locks is released by the next rest, so the effect lasts until then.
    if (effect.lockedHp !== undefined) {
      if (effect.duration !== 'rest') reject(`${path}/lockedHp`, 'effect', 'Locked HP is released by the next rest; give the effect duration "rest"');
      this.value(effect.lockedHp, `${path}/lockedHp`, context, 'number');
    }
    const bindings = Object.fromEntries(Object.entries(effect.bindings ?? {})
      .map(([key, value]) => [key, this.value(value, pointer(`${path}/bindings`, key), context)]));
    effect.ends?.forEach((end, i) => {
      // Task G3a: the option that keeps the effect is one of the effect's own before-roll rules; task L2c: on the damage events of
      // its holder (damage.after, hp.marked) also one of its own damage.before rules (a mitigation option applied with the damage).
      const damageEnd = end.event === 'damage.after' || end.event === 'hp.marked';
      if (end.unlessOption !== undefined && !effect.automation?.rules.some(rule => (rule.trigger.type === 'roll'
          && rule.trigger.phase === 'before' || damageEnd && rule.trigger.type === 'event' && rule.trigger.event === 'damage.before')
          && rule.presentation?.optionId === end.unlessOption))
        reject(`${path}/ends/${i}/unlessOption`, 'reference', `The effect has no before-roll option "${end.unlessOption}"`);
      // Task K2: the only event of the applying actor is its host damage notification (damage.after of a Severe or worse
      // hit), which carries the severity alone and no roll.
      if (end.actor === 'source' && end.event !== 'damage.after')
        reject(`${path}/ends/${i}/event`, 'context', 'An end on the applying actor (actor "source") runs only on its damage.after');
      if (end.actor === 'source' && end.unlessOption !== undefined)
        reject(`${path}/ends/${i}/unlessOption`, 'context', 'The damage.after of the applying actor has no roll to select an option');
      if (end.when === undefined) return;
      const trigger: Trigger = { type: 'event', event: end.event };
      const scope = scopeFor(declarations(), bindings, trigger);
      if (end.actor === 'source') scope.event = SOURCE_DAMAGE_SCOPE;
      this.value(end.when, `${path}/ends/${i}/when`, { ...context, scope, trigger }, 'boolean');
    });
    const condition = effect.onlineCondition;
    const builtIn = condition && Object.hasOwn(BUILT_IN_TOKEN_CONDITIONS, condition.id) ? BUILT_IN_TOKEN_CONDITIONS[condition.id] : undefined;
    if (builtIn && effect.name !== builtIn.name)
      reject(`${path}/name`, 'effect', `An effect showing the "${condition!.id}" token condition must be named "${builtIn.name}"`);
    if (builtIn && condition!.iconId !== undefined && condition!.iconId !== builtIn.iconId)
      reject(`${path}/onlineCondition/iconId`, 'effect', `The "${condition!.id}" token condition uses the icon "${builtIn.iconId}"`);
    this.effectDepth++;
    let declared: Declarations;
    try {
      declared = effect.automation ? this.automation(effect.automation, `${path}/automation`, false, bindings) : declarations();
    } finally {
      this.effectDepth--;
    }
    // Task J1: each feature the effect grants is a nested source with its own automation.
    effect.features?.forEach((feature, i) => {
      if (feature.automation) this.automation(feature.automation, `${path}/features/${i}/automation`, false);
    });
    if (effect.while !== undefined)
      this.value(effect.while, `${path}/while`, { ...context, scope: scopeFor(declared, bindings), declared, trigger: undefined }, 'boolean');
    // Task I7: an effect with bindings fills `{name}` placeholders of its text from them when it is applied.
    // Task Z3: so do its name and the labels and descriptions of its own automation's rules.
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
    // Task K2: the host gives the linked effect as it is stored (no bindings are evaluated for a recipient), and only one level.
    if (effect.linked) {
      // Task Z1: the item an itemHolder link gives its effect through, and only there.
      if ((effect.linked.to === 'itemHolder') !== (effect.linked.item !== undefined))
        reject(`${path}/linked/${effect.linked.item === undefined ? 'to' : 'item'}`, 'context', LINKED_ITEM_CONTEXT);
      const linked = effect.linked.effect;
      if (linked.linked) reject(`${path}/linked/effect/linked`, 'context', 'A linked effect cannot grant another');
      if (linked.partyGrant) reject(`${path}/linked/effect/partyGrant`, 'context', 'A linked effect cannot grant another');
      if (linked.bindings !== undefined) reject(`${path}/linked/effect/bindings`, 'context', 'The host gives a linked effect without evaluating bindings');
      if (typeof linked.lockedHp === 'object') reject(`${path}/linked/effect/lockedHp`, 'context', 'The host gives a linked effect without evaluating an expression');
      this.effect(linked, `${path}/linked/effect`, context);
    }
    // Task TX3c: the host gives a party grant's effect as it is stored (no bindings or expressions), one level only.
    if (effect.partyGrant) {
      const granted = effect.partyGrant.effect;
      for (const field of ['linked', 'partyGrant'] as const)
        if (granted[field]) reject(`${path}/partyGrant/effect/${field}`, 'context', PARTY_GRANT_NESTED);
      if (granted.bindings !== undefined) reject(`${path}/partyGrant/effect/bindings`, 'context', 'The host gives a granted effect without evaluating bindings');
      if (typeof granted.lockedHp === 'object') reject(`${path}/partyGrant/effect/lockedHp`, 'context', 'The host gives a granted effect without evaluating an expression');
      this.effect(granted, `${path}/partyGrant/effect`, context);
    }
  }

  private value(value: Value, path: string, context: Context, expected?: ValueType): ValueType {
    const target = typeof expected === 'object' && 'optional' in expected ? expected.optional : expected;
    if (typeof target === 'object' && 'definition' in target) return this.definition(value, target.definition, path, context);
    let actual: ValueType;
    if (typeof value === 'number') actual = 'number';
    else if (typeof value === 'boolean') actual = 'boolean';
    else if (typeof value === 'string') actual = this.literal(value, target, path);
    else if (Array.isArray(value)) {
      const itemType = typeof target === 'object' && 'array' in target ? target.array : undefined;
      const types = value.map((item, i) => this.value(item, pointer(path, i), context, itemType));
      let element = types[0] ?? itemType ?? 'number';
      for (const type of types) {
        if (isAssignable(element, type)) element = type;
        else if (!isAssignable(type, element)) reject(path, 'type', 'Collections must contain one consistent type');
      }
      actual = { array: element, maxItems: value.length };
    } else if (Object.hasOwn(value, 'expr')) {
      if (typeof value.expr !== 'string') reject(`${path}/expr`, 'expression', 'Expected an expression string');
      try {
        actual = expressionType(parseExpression(value.expr), context.scope, { stats: context.stats, catalogs: this.catalogs });
      } catch (error) {
        if (!(error instanceof ExpressionError)) throw error;
        reject(`${path}/expr`, 'expression', error.message);
      }
    } else {
      const fields = typeof target === 'object' && 'object' in target ? target.object : {};
      actual = { object: Object.fromEntries(Object.entries(value)
        .map(([key, child]) => [key, this.value(child, pointer(path, key), context, fields[key])])) };
    }
    if (expected && !isAssignable(actual, expected))
      reject(path, 'type', `Expected ${typeName(expected)}, got ${typeName(actual)}`);
    return actual;
  }

  /** A resource reference of a step that writes it (`spend`/`change`). */
  private resource(ref: ResourceRef, path: string, context: Context): void {
    if ('expr' in ref) this.value(ref, path, context, 'resource');
    else if ('resource' in ref && !context.declared.resources.has(ref.resource))
      reject(`${path}/resource`, 'reference', `Undeclared source resource "${ref.resource}"; cross-source resources require an explicit binding`);
    else if ('resource' in ref && context.declared.bindings.get(ref.resource)?.access === 'read')
      reject(`${path}/resource`, 'resource', `Pool binding "${ref.resource}" is read-only; bind it with access "write" to spend or change it`);
  }

  private dice(dice: Dice, path: string, context: Context): void {
    this.value(dice.count, `${path}/count`, context, 'number');
    this.value(dice.sides, `${path}/sides`, context, 'number');
    if (dice.bonus !== undefined) this.value(dice.bonus, `${path}/bonus`, context, 'number');
  }

  /**
   * Task RD1: which `restConfig` fields each rule kind may declare (the rest resolution reads them without running the rule): a passive
   * rule `extraMoves` and `longMovesInShort`; a rule on a rest event `rest`, on `rest.started` also `extraMoves` and `reroll` (the
   * rest reads them before the moves) and on `rest.move` also `move` with an optional `bonus`; a downtime action rule `rest`, `additional`, `afterRefresh` and at most one of `table`, `craft` and `forage`.
   */
  private restConfig(step: Extract<Step, { type: 'restConfig' }>, path: string, context: Context, topLevel: boolean): void {
    const trigger = context.trigger;
    if (!topLevel || !trigger || trigger.type !== 'passive' && !restRule(trigger)) reject(path, 'context', REST_CONFIG_CONTEXT);
    const allowed = trigger!.type === 'passive' ? ['extraMoves', 'longMovesInShort']
      : trigger!.type === 'event' ? ['rest', ...trigger!.event === 'rest.started' ? ['extraMoves', 'reroll', 'cast'] : trigger!.event === 'rest.move' ? ['move', 'bonus'] : []]
        : ['rest', 'additional', 'afterRefresh', 'table', 'craft', 'forage'];
    for (const field of Object.keys(step)) if (field !== 'type' && !allowed.includes(field))
      reject(`${path}/${field}`, 'context', `A ${trigger!.type === 'passive' ? 'passive rule' : trigger!.type === 'event' ? `${trigger!.event} rule` : 'downtime action'} cannot declare restConfig ${field}`);
    if (step.bonus !== undefined && step.move === undefined) reject(`${path}/bonus`, 'value', 'A rest move bonus requires the move it applies to');
    if ([step.table, step.craft, step.forage].filter(value => value !== undefined).length > 1)
      reject(path, 'value', 'A downtime move has at most one of table, craft and forage');
    // Task Z2: the action rule of the same source the rest dialog runs (and commits) before the rest, while the choice is on.
    if (step.cast !== undefined && context.rules) {
      const target = context.rules.find(item => item.id === step.cast);
      if (!target) reject(`${path}/cast`, 'reference', `Unknown rule "${step.cast}"`);
      if (target.trigger.type !== 'action' || (target.trigger.timing ?? 'action') !== 'action')
        reject(`${path}/cast`, 'reference', `Rule "${step.cast}" must be an action rule with action timing`);
    }
    if (step.table) {
      this.dice(step.table.dice, `${path}/table/dice`, context);
      if (step.table.repeat) this.dice(step.table.repeat, `${path}/table/repeat`, context);
    }
  }

  private binding(name: string, type: ValueType, path: string, context: Context, root = 'results'): void {
    const values = context.scope[root];
    if (typeof values === 'string' || !('object' in values)) reject(path, 'scope', `Invalid ${root} scope`);
    if (Object.hasOwn(values.object, name)) reject(path, 'duplicate', `Binding "${root}.${name}" already exists`);
    values.object[name] = type;
  }

  private arguments(args: Record<string, Value>, parameters: Record<string, ValueType>, path: string, context: Context): void {
    for (const [key, type] of Object.entries(parameters))
      if (!Object.hasOwn(args, key) && !isOptional(type)) reject(pointer(path, key), 'argument', `Missing argument "${key}"`);
    for (const [key, value] of Object.entries(args)) {
      if (!Object.hasOwn(parameters, key)) reject(pointer(path, key), 'argument', `Unknown argument "${key}"`);
      this.value(value, pointer(path, key), context, parameters[key]);
    }
  }

  /** Validates min/max selection bounds; an expression-valued maximum must declare the largest value it can take. */
  private bounds(step: { min: Value; max: Value; maxLimit?: number }, path: string, context: Context,
    limit: number | undefined, message: string): number {
    this.value(step.min as Value, `${path}/min`, context, 'number');
    this.value(step.max as Value, `${path}/max`, context, 'number');
    let bound: number;
    if (typeof step.max === 'number') {
      if (step.maxLimit !== undefined) reject(`${path}/maxLimit`, 'bounds', 'maxLimit only applies to an expression-valued maximum');
      bound = step.max;
    } else {
      if (step.maxLimit === undefined) reject(`${path}/maxLimit`, 'bounds', 'An expression-valued maximum requires maxLimit');
      bound = step.maxLimit;
    }
    if (typeof step.min === 'number' && step.min > bound) reject(`${path}/max`, 'bounds', message);
    if (limit !== undefined && bound > limit) reject(`${path}/${typeof step.max === 'number' ? 'max' : 'maxLimit'}`, 'bounds', message);
    return bound;
  }

  private allowed(step: Step, trigger: Trigger | undefined, path: string, inventory?: boolean): void {
    if (step.type === 'consumeItem' && inventory === false)
      reject(path, 'context', 'consumeItem requires an inventory source, not a feature or effect');
    if (!trigger) return;
    if (trigger.type === 'claim') {
      // Task G3b2: the claimant runs the rule, so it may change only the claimant's own tracks and effects.
      if (!CLAIM_STEPS.has(step.type)) reject(path, 'context', `${step.type} cannot run in a claim rule`);
      if ((step.type === 'spend' || step.type === 'change') && !(typeof step.resource === 'object' && 'track' in step.resource))
        reject(`${path}/resource`, 'context', 'A claim rule changes only the claimant\'s core tracks');
      // Task G3c: a `change` of a core track may name the inviting character (`event.claim.source`) as its target.
      if (step.type === 'change' && step.target !== undefined && !isClaimSourceTarget(step)) {
        if (!isClaimSourceExpression(step.target)) reject(`${path}/target`, 'context', 'A claim rule changes only the claimant or the inviting character');
        reject(`${path}/resource`, 'context', 'A claim rule marks hp, stress or armor and gains hope of the inviting character only');
      }
      if ((step.type === 'applyEffect' || step.type === 'removeEffect') && step.target !== undefined)
        reject(`${path}/target`, 'context', 'A claim rule changes only the claimant');
    }
    const passive = trigger.type === 'passive';
    // Task RD1: a rest choice and a downtime action declare how they change the rest with `restConfig` too.
    // Task RD4: a death-move action (`move`) is a step of an action rule.
    if (PASSIVE_ONLY.has(step.type) && !passive && !(step.type === 'restConfig' && restRule(trigger))
        && !(step.type === 'deathMove' && step.move !== undefined))
      reject(path, 'context', `${step.type} requires a passive rule`);
    if (step.type === 'grant' && (step.lifetime === 'source') !== passive)
      reject(`${path}/lifetime`, 'context', 'Source-lifetime grants require a passive rule; permanent grants require an event or action');
    if (passive && !PASSIVE_STEPS.has(step.type))
      reject(path, 'context', `${step.type} cannot run in a passive rule`);
    if (step.type === 'rollModifier' && trigger.type !== 'roll')
      reject(path, 'context', 'rollModifier requires a roll trigger');
    if (step.type === 'rollOutcome' && (trigger.type !== 'roll' || trigger.phase !== 'after'))
      reject(path, 'context', 'rollOutcome requires an after-roll trigger');
    if (step.type === 'repostRoll' && (trigger.type !== 'roll' || trigger.phase !== 'after'))
      reject(path, 'context', 'repostRoll requires an after-roll trigger');
    if (step.type === 'summonEntities' && trigger.type !== 'action') reject(path, 'context', SUMMON_CONTEXT);
    if (step.type === 'borrowCard' && trigger.type !== 'action') reject(path, 'context', BORROW_CONTEXT);
    if (step.type === 'replaceAncestry' && trigger.type !== 'action') reject(path, 'context', REPLACE_ANCESTRY_CONTEXT);
    if (step.type === 'refreshUses' && trigger.type !== 'action' && !restRule(trigger)) reject(path, 'context', REFRESH_USES_CONTEXT);
    if (step.type === 'restoreUse' && trigger.type !== 'action' && !(trigger.type === 'roll' && trigger.phase === 'after'))
      reject(path, 'context', RESTORE_USE_CONTEXT);
    if (step.type === 'rerollRestDie' && (trigger.type !== 'event' || trigger.event !== 'rest.reported'))
      reject(path, 'context', REROLL_REST_DIE_CONTEXT);
    if (step.type === 'helpAlly' && trigger.type !== 'action') reject(path, 'context', HELP_ALLY_CONTEXT);
    if (step.type === 'transform' && trigger.type !== 'action') reject(path, 'context', TRANSFORM_CONTEXT);
    if (step.type === 'rollDifficulty' && (trigger.type !== 'roll' || trigger.phase !== 'before'))
      reject(path, 'context', 'rollDifficulty requires a before-roll trigger');
    if (step.type === 'rollTrait' && (trigger.type !== 'roll' || trigger.phase !== 'before'))
      reject(path, 'context', 'rollTrait requires a before-roll trigger');
    if (step.type === 'dualityDice') {
      if (trigger.type !== 'roll') reject(path, 'context', 'dualityDice requires a roll trigger');
      if (BEFORE_ROLL_DICE.has(step.operation) && trigger.phase !== 'before')
        reject(`${path}/operation`, 'context', `${step.operation} requires a before-roll trigger`);
      if (AFTER_ROLL_DICE.has(step.operation) && trigger.phase !== 'after')
        reject(`${path}/operation`, 'context', `${step.operation} requires an after-roll trigger`);
    }
    if ((step.type === 'adjustDamage' || step.type === 'damageGate' || step.type === 'damageDice' || step.type === 'companionIntercept')
        && (trigger.type !== 'event' || trigger.event !== 'damage.before'))
      reject(path, 'context', `${step.type} requires the damage.before event`);
  }

  private templateContext(id: string, trigger: Trigger | undefined, path: string, inventory?: boolean): void {
    const key = `${id}:${trigger?.type ?? 'template'}:${trigger?.type === 'roll' ? trigger.phase : ''}:${trigger?.type === 'event' ? trigger.event : ''}:${inventory}`;
    if (this.templateContexts.has(key)) return;
    this.templateContexts.add(key);
    const visit = (steps: Step[]) => {
      for (const step of steps) {
        this.allowed(step, trigger, path, inventory);
        if (trigger?.type === 'roll' && trigger.phase === 'after' && (step.type === 'rollOutcome' || step.type === 'rollModifier'
            || step.type === 'dualityDice' && step.operation !== 'repeat'))
          reject(path, 'context', `${step.type} changes the roll in chat, which the host applies only from a rule's own steps, not from a template`);
        if (trigger?.type === 'roll' && trigger.phase === 'after' && step.type === 'repostRoll')
          reject(path, 'context', 'repostRoll posts the roll in chat again, which the host does only from a rule\'s own steps, not from a template');
        if (trigger?.type === 'roll' && trigger.phase === 'after' && step.type === 'editDice' && /\bparams\b/.test(step.roll.expr))
          reject(path, 'context', 'editDice of a roll passed into a template can change the roll in chat, which the host applies only from a rule\'s own steps');
        if (step.type === 'call') this.templateContext(step.template, trigger, path, inventory);
        nested(step).forEach(visit);
      }
    };
    const template = this.templates.get(id);
    if (template) visit(template.value.steps);
  }

  private steps(steps: Step[], path: string, context: Context, topLevel = false): void {
    steps.forEach((step, i) => {
      const at = pointer(path, i);
      this.allowed(step, context.trigger, at, context.inventory);
      let output: ValueType | undefined;
      switch (step.type) {
        case 'resource':
        case 'bindPool':
        case 'counter':
        case 'state':
          if (!topLevel || !context.trigger)
            reject(at, 'declaration', 'Declare resources, counters and state directly in an unconditional passive rule, not a workflow or template');
          if (step.type === 'bindPool' && step.display !== undefined) this.value(step.display, `${at}/display`, context, 'number');
          if (step.type === 'resource') {
            const initial = { ...context, scope: { ...context.scope, resources: { object: {} } } };
            this.value(step.initial, `${at}/initial`, initial, 'number');
            if (step.max !== undefined) this.value(step.max, `${at}/max`, context, 'number');
            if (typeof step.initial === 'number' && typeof step.max === 'number' && step.initial > step.max)
              reject(`${at}/initial`, 'bounds', 'Initial value exceeds the resource maximum');
            if (step.reset?.to !== undefined) this.value(step.reset.to, `${at}/reset/to`, context, 'number');
            if (step.loss !== undefined) this.value(step.loss, `${at}/loss`, context, 'number');
            if (step.display !== undefined) this.value(step.display, `${at}/display`, context, 'number');
            if (step.groupMax !== undefined) {
              if (step.group === undefined) reject(`${at}/groupMax`, 'resource', 'groupMax requires group');
              this.value(step.groupMax, `${at}/groupMax`, context, 'number');
            }
            if (step.while !== undefined) {
              // Task G3a: the lifecycle zeroes the shared pool, the only place a while-bound resource is stored.
              if (step.pool === undefined) reject(`${at}/while`, 'resource', 'A resource with a while condition must share a pool');
              this.value(step.while, `${at}/while`, context, 'boolean');
            }
          } else if (step.type === 'counter') this.value(step.max, `${at}/max`, context, 'number');
          else if (step.type === 'state') {
            const initial = { ...context, scope: { ...context.scope, state: { object: {} } } };
            if (step.initial !== undefined) this.value(step.initial, `${at}/initial`, initial, storable(step.valueType));
            if (step.max !== undefined) {
              if (step.valueType !== 'number') reject(`${at}/max`, 'state', 'Only a number state can have a maximum');
              this.value(step.max, `${at}/max`, context, 'number');
              if (typeof step.max === 'number' && step.max < 0) reject(`${at}/max`, 'bounds', 'The state maximum cannot be negative');
            }
          }
          break;
        case 'setState': {
          const type = context.declared.states.get(step.state);
          if (!type) reject(`${at}/state`, 'reference', `Undeclared state "${step.state}"`);
          const optional = typeof type === 'object' && 'optional' in type;
          // Task N2: only an optional state can be cleared; a set always stores a value of the state's own type.
          if (step.clear) {
            if (!optional) reject(`${at}/clear`, 'state', `Only an optional state can be cleared; "${step.state}" is not optional`);
          } else this.value(step.value!, `${at}/value`, context, optional ? type.optional : type);
          break;
        }
        case 'changeFear': this.value(step.amount, `${at}/amount`, context, 'number'); break;
        case 'modify': this.value(step.value, `${at}/value`, context, 'number'); break;
        case 'grant':
          this.value(step.amount, `${at}/amount`, context, 'number');
          // Task I5: a permanent HP or Stress slot grant records its reversal on a permanent effect of the run.
          if (step.record !== undefined) {
            if (step.lifetime !== 'permanent') reject(`${at}/record`, 'context', 'Only a permanent grant has a reversal record');
            if (step.stat !== 'hp' && step.stat !== 'stress')
              reject(`${at}/stat`, 'value', 'A recorded permanent grant adds HP or Stress slots');
            this.value(step.record, `${at}/record`, context, 'effect');
          }
          break;
        case 'startCountdown':
          // Task I5: a GM countdown the host starts; its name is formatted like a report.
          this.value(step.start, `${at}/start`, context, 'number');
          this.substitutions(step.values ?? {}, step.name, `${at}/name`, at, context);
          break;
        case 'spend':
        case 'change':
          this.resource(step.resource, `${at}/resource`, context);
          if (step.type === 'spend' && 'track' in step.resource && UNSPENDABLE_TRACKS.includes(step.resource.track))
            reject(`${at}/resource/track`, 'resource', 'Scars and permanently marked HP cannot pay a cost');
          if (step.type === 'change' && 'track' in step.resource && step.resource.track === 'permanentHp' && step.operation !== 'mark')
            reject(`${at}/operation`, 'resource', 'Permanently marked HP can only be marked');
          if (step.type === 'change' && 'track' in step.resource
              && (step.operation === 'gain') !== CURRENT_TRACKS.includes(step.resource.track) && step.operation !== 'clear' && step.operation !== 'set')
            reject(`${at}/operation`, 'resource', 'Gain Hope; mark HP, Stress or Armor. Use clear or set explicitly for other changes');
          if (step.type === 'spend' && step.preview !== undefined) {
            if (!topLevel || context.trigger?.type !== 'roll' || context.trigger.phase !== 'before')
              reject(`${at}/preview`, 'preview', 'spend.preview is only honored on top-level spends of a before-roll option rule (it changes the roll row cost text)');
            this.value(step.preview, `${at}/preview`, context, 'number');
          }
          if (step.amount !== 'all') this.value(step.amount, `${at}/amount`, context, 'number');
          else if (step.type === 'change' && !['clear', 'mark'].includes(step.operation))
            reject(`${at}/amount`, 'amount', '"all" is only defined for clear or mark');
          if (step.type === 'change' && step.target) {
            this.value(step.target, `${at}/target`, context, 'actor');
            if (!('track' in step.resource))
              reject(`${at}/resource`, 'resource', 'Cross-actor changes require an explicit core track, not a source-local resource');
          }
          if (step.type === 'change') output = 'number';
          break;
        case 'use':
          if (!context.declared.counters.has(step.counter)) reject(`${at}/counter`, 'reference', `Undeclared counter "${step.counter}"`);
          break;
        case 'consumeItem':
          this.value(step.amount, `${at}/amount`, context, 'number');
          break;
        case 'roll': this.dice(step.dice, `${at}/dice`, context); output = 'roll'; break;
        case 'chatRoll': this.dice(step.dice, `${at}/dice`, context); output = 'number'; break;
        case 'requestChatRoll':
          if (context.trigger?.type === 'roll' && context.trigger.phase === 'before')
            reject(at, 'context', 'requestChatRoll cannot run in a before-roll rule');
          this.value(step.count, `${at}/count`, context, 'number');
          if (step.base) this.value(step.base.value, `${at}/base/value`, context, 'number');
          if (step.sides !== undefined && (!Number.isInteger(step.sides) || step.sides < 2 || step.sides > 1000))
            reject(`${at}/sides`, 'bounds', 'sides must be a whole number from 2 to 1000');
          if (step.keep !== undefined && (step.sides === undefined || !Number.isInteger(step.keep) || step.keep < 1 || step.keep > 1000))
            reject(`${at}/keep`, 'bounds', 'keep requires sides and must be a whole number from 1 to 1000');
          if (step.minimumCount !== undefined && (!Number.isInteger(step.minimumCount) || step.minimumCount < 0 || step.minimumCount > 1000))
            reject(`${at}/minimumCount`, 'bounds', 'minimumCount must be a whole number from 0 to 1000');
          if (step.damage !== undefined && step.damage !== 'magic' && step.damage !== 'physical')
            reject(`${at}/damage`, 'value', 'damage must be magic or physical');
          if (step.bonus !== undefined) this.value(step.bonus, `${at}/bonus`, context, 'number');
          if (step.spent !== undefined && (typeof step.spent !== 'string' || !step.spent.trim()))
            reject(`${at}/spent`, 'value', 'spent must be a nonblank label');
          if (step.spentOne !== undefined && step.spent === undefined)
            reject(`${at}/spentOne`, 'value', 'spentOne requires spent');
          // A resource (`spent`) or damage roll is a plain pool of dice plus an optional flat bonus (task G2c: damage alone is a
          // damage roll the host's feature roll posted in v1).
          if ((step.spent !== undefined || step.damage !== undefined) && step.sides === undefined)
            reject(`${at}/sides`, 'value', 'A spent or damage roll requires sides');
          if ((step.spent !== undefined || step.damage !== undefined) && (step.keep !== undefined || step.base !== undefined))
            reject(`${at}/${step.keep !== undefined ? 'keep' : 'base'}`, 'value', 'A spent or damage roll cannot keep dice or add a base');
          if (step.spent === undefined && step.damage === undefined && step.bonus !== undefined)
            reject(`${at}/bonus`, 'value', 'bonus requires spent or damage');
          if (typeof step.bonus === 'number' && step.bonus < 0)
            reject(`${at}/bonus`, 'bounds', 'bonus cannot be negative');
          // Task I5: a host-posted roll is rolled and posted by the host with an action's commit.
          if (step.host) {
            if (context.trigger?.type !== 'action') reject(`${at}/host`, 'context', 'A host-posted chat roll runs only in an action rule');
            const extra = (['spent', 'base', 'keep', 'minimumCount', 'action'] as const).find(field => step[field] !== undefined);
            if (extra) reject(`${at}/${extra}`, 'value', 'A host-posted chat roll takes only a label, dice, a bonus, a damage type and a consequence');
            if (step.sides === undefined) reject(`${at}/sides`, 'value', 'A host-posted chat roll requires sides');
          }
          // Task I5: `values` fill the consequence's other placeholders when the step runs; `{result}` is the host's roll total (and, for
          // a host-posted roll, `{fear}` the GM's Fear after the commit).
          if (step.values !== undefined && Object.hasOwn(step.values, 'result'))
            reject(pointer(`${at}/values`, 'result'), 'value', 'The consequence placeholder {result} is the roll total; it cannot be a value');
          if (step.host && step.values !== undefined && Object.hasOwn(step.values, 'fear'))
            reject(pointer(`${at}/values`, 'fear'), 'value', 'The consequence placeholder {fear} is the GM\'s Fear after the commit; it cannot be a value');
          if (step.values !== undefined && step.consequence === undefined)
            reject(`${at}/values`, 'value', 'values fill the placeholders of a consequence');
          {
            const hostText = step.consequence === undefined ? '' : step.consequence.replaceAll('{result}', '');
            const own = step.host ? hostText.replaceAll('{fear}', '') : hostText;
            if (step.consequence !== undefined && step.values === undefined && /[{}]/.test(own))
              reject(`${at}/consequence`, 'value', step.host ? 'A host-posted consequence can only contain the {result} and {fear} placeholders'
                : 'A consequence can only contain the {result} placeholder');
            if (step.consequence !== undefined && step.values !== undefined) this.substitutions(step.values, own, `${at}/consequence`, at, context);
          }
          break;
        case 'require':
          this.value(step.when, `${at}/when`, context, 'boolean');
          if (typeof step.unavailable !== 'string' || !step.unavailable.trim())
            reject(`${at}/unavailable`, 'value', 'unavailable must be a nonblank message');
          break;
        case 'requestDamage': {
          if (context.trigger?.type === 'roll' && context.trigger.phase === 'before')
            reject(at, 'context', 'requestDamage cannot run in a before-roll rule');
          if (step.critical !== undefined) this.value(step.critical, `${at}/critical`, context, 'boolean');
          // The weapon form (task G2c) rolls the damage of the weapon of the roll an after-roll rule reacts to.
          if (step.weapon !== undefined) {
            if (context.trigger?.type !== 'roll' || context.trigger.phase !== 'after')
              reject(`${at}/weapon`, 'context', 'The weapon of the event roll is only known in an after-roll rule');
            const field = (['dice', 'damageType', 'fixed', 'extraDice', 'spellcastCount', 'spell'] as const).find(key => step[key] !== undefined);
            if (field) reject(`${at}/${field}`, 'value', `The weapon's own damage replaces ${field}; remove it`);
            break;
          }
          if (step.halfProficiency !== undefined) reject(`${at}/halfProficiency`, 'value', 'halfProficiency requires weapon');
          if (step.dice === undefined) reject(`${at}/dice`, 'value', 'requestDamage requires dice or weapon');
          const { count, sides, bonus } = step.dice;
          // The dice count may be an expression (a source resource v1 substituted); the sides and bonus are literal.
          if (typeof count === 'number' ? !Number.isInteger(count) || count < 0 || count > 1000 : false)
            reject(`${at}/dice`, 'bounds', 'requestDamage dice must be literal whole numbers: 0-1000 dice, 2-1000 sides and a bonus within 1000');
          if (typeof count !== 'number') this.value(count, `${at}/dice/count`, context, 'number');
          if (typeof sides !== 'number' || !Number.isInteger(sides) || sides < 2 || sides > 1000
              || bonus !== undefined && (typeof bonus !== 'number' || !Number.isInteger(bonus) || Math.abs(bonus) > 1000))
            reject(`${at}/dice`, 'bounds', 'requestDamage dice must be literal whole numbers: 0-1000 dice, 2-1000 sides and a bonus within 1000');
          break;
        }
        case 'table': {
          this.dice(step.dice, `${at}/dice`, context);
          const ranges: { min: number; max: number }[] = [];
          step.outcomes.forEach((outcome, j) => {
            const max = outcome.max ?? outcome.min;
            if (max < outcome.min) reject(`${at}/outcomes/${j}/max`, 'bounds', 'Outcome maximum must be at least its minimum');
            if (ranges.some(range => outcome.min <= range.max && max >= range.min))
              reject(`${at}/outcomes/${j}/min`, 'bounds', 'Table outcome ranges must not overlap');
            ranges.push({ min: outcome.min, max });
            this.steps(outcome.steps ?? [], `${at}/outcomes/${j}/steps`, fork(context));
          });
          output = 'number';
          break;
        }
        case 'requestRoll':
          // A requested roll is paid before it is posted (the commit prefix of a sheet action); roll options and after-roll
          // triggers commit with or after another roll, and v1 never requested a roll from them.
          if (context.trigger && context.trigger.type !== 'action')
            reject(at, 'context', 'requestRoll can only run in an action rule');
          if (typeof step.trait === 'object') this.value(step.trait, `${at}/trait`, context, 'string');
          if (step.difficulty !== undefined) this.value(step.difficulty, `${at}/difficulty`, context, 'number');
          // Task Z4: the numbers the posted roll carries for after-roll rules (`rollRecord`).
          for (const [name, value] of Object.entries(step.record ?? {})) this.value(value, `${pointer(`${at}/record`, name)}`, context, 'number');
          if (step.weaponEffect !== undefined && step.weapon === undefined)
            reject(`${at}/weaponEffect`, 'value', 'weaponEffect requires weapon');
          if (step.weapon !== undefined) {
            // The weapon is the damage of another action rule of the same source (task G2c), or (task G2e, `weaponEffect`) of an
            // action rule of the effect a top-level applyEffect step of this rule applies; a template has no source rules.
            if (!context.rules) reject(`${at}/weapon`, 'context', 'A requested roll in a template cannot name a weapon rule of its source');
            let rules: readonly Rule[] = context.rules;
            if (step.weaponEffect !== undefined) {
              const owner = context.rules.find(rule => rule.steps.includes(step));
              const applied = owner?.steps.find((item): item is Extract<Step, { type: 'applyEffect' }> =>
                item.type === 'applyEffect' && item.effect.key === step.weaponEffect);
              if (!applied) reject(`${at}/weaponEffect`, 'reference', `No top-level applyEffect step of this rule applies the effect "${step.weaponEffect}"`);
              rules = applied.effect.automation?.rules ?? [];
            }
            const target = rules.find(rule => rule.id === step.weapon);
            if (!target) reject(`${at}/weapon`, 'reference', `Unknown rule "${step.weapon}"`);
            if (target.trigger.type !== 'action'
                || !target.steps.some(item => item.type === 'requestDamage' && typeof item.dice?.count === 'number'))
              reject(`${at}/weapon`, 'reference', `Rule "${step.weapon}" must be an action rule with a top-level requestDamage of literal dice`);
          }
          output = 'roll';
          break;
        case 'requestAmount':
          if (step.inline && (!topLevel || !inlineRule(context.trigger)
              || steps.slice(0, i).some(previous => !((previous.type === 'requestAmount' || previous.type === 'choose') && previous.inline))))
            reject(`${at}/inline`, 'presentation', INLINE_CONTEXT);
          if (!step.inline && (step.costSuffix !== undefined || step.bonusSuffix !== undefined
              || step.default !== undefined || step.initialFrom !== undefined))
            reject(at, 'presentation', 'Amount preview and default settings require an inline control');
          if (step.submit !== undefined && (typeof step.submit !== 'string' || !step.submit.trim()))
            reject(`${at}/submit`, 'value', 'submit must be a nonblank label');
          this.bounds(step, at, context, undefined, 'Require min <= max');
          output = 'number';
          break;
        case 'experienceCost':
          if (!topLevel || context.trigger?.type !== 'roll' || context.trigger.phase !== 'before'
              || steps.slice(0, i).some(previous => previous.type === 'experienceCost'))
            reject(at, 'context', 'One Experience cost replacement is allowed directly in a before-roll rule');
          break;
        case 'outgoingDamage': {
          if (!topLevel || context.trigger?.type !== 'roll' || context.trigger.phase !== 'before'
              || steps.slice(0, i).some(previous => previous.type === 'outgoingDamage'))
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
          if (step.linkedDamage !== undefined) this.value(step.linkedDamage, `${at}/linkedDamage`, context, 'number');
          if (step.rerollBelow !== undefined) this.value(step.rerollBelow, `${at}/rerollBelow`, context, 'number');
          if (step.critical !== undefined && (step.critical !== true || step.proficiency === undefined))
            reject(`${at}/critical`, 'value', 'critical must be true and requires proficiency');
          if (step.proficiency === undefined && step.damageDie === undefined && step.multiplier === undefined && step.magic === undefined
              && step.maximizeDie === undefined && step.combo === undefined && step.matchingDice === undefined && step.linkedDamage === undefined
              && step.minimumProficiency === undefined && step.rerollBelow === undefined)
            reject(at, 'value', 'outgoingDamage requires at least one setting');
          break;
        }
        case 'experienceRefund':
          if (!topLevel || context.trigger?.type !== 'passive')
            reject(at, 'context', 'An Experience refund must be directly in a passive rule');
          this.dice(step.dice, `${at}/dice`, context);
          {
            const match = /^(\d*)d(\d+)([+-]\d+)?$/i.exec(step.diceText.trim());
            if (!match || typeof step.dice.count !== 'number' || typeof step.dice.sides !== 'number'
                || step.dice.bonus !== undefined && typeof step.dice.bonus !== 'number'
                || Number(match[1] || 1) !== step.dice.count || Number(match[2]) !== step.dice.sides
                || Number(match[3] ?? 0) !== (step.dice.bonus ?? 0))
              reject(`${at}/diceText`, 'value', 'Experience refund dice and label must describe the same literal pool');
          }
          break;
        case 'rollDifficulty': this.value(step.value, `${at}/value`, context, 'number'); break;
        case 'rollTrait': this.value(step.trait, `${at}/trait`, context, 'string'); break;
        case 'dualityDice': {
          const operation = step.operation;
          const needs = (field: 'die' | 'size' | 'value', required: boolean) => {
            if (required && step[field] === undefined) reject(`${at}/${field}`, 'value', `${operation} requires ${field}`);
            if (!required && step[field] !== undefined) reject(`${at}/${field}`, 'value', `${operation} does not accept ${field}`);
          };
          // After a roll, an extra die has the size of the posted Duality die it competes with (task G2e).
          const afterRoll = context.trigger?.type === 'roll' && context.trigger.phase === 'after';
          needs('size', ['advantageDie', 'disadvantageDie', 'replaceDie', 'helperDie'].includes(operation) || operation === 'extraDie' && !afterRoll);
          // Task K1: a helper's advantage die is an advantage die size, which the host pools with the roll's own.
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
          if (step.value !== undefined) this.value(step.value, `${at}/value`, context, 'number');
          break;
        }
        case 'damageRoll':
          this.dice(step.dice, `${at}/dice`, context);
          output = 'roll';
          break;
        case 'damageRules':
          if (step.extraDice === undefined && step.dropLowest === undefined && step.maximumOnes === undefined
              && step.proficiencyOnly === undefined && step.onesAs === undefined && step.onesBonus === undefined
              && step.explode === undefined && step.typeChoice === undefined)
            reject(at, 'value', 'damageRules requires at least one rule');
          if (step.extraDice !== undefined) this.value(step.extraDice, `${at}/extraDice`, context, 'number');
          if (step.dropLowest !== undefined) this.value(step.dropLowest, `${at}/dropLowest`, context, 'number');
          break;
        case 'adjustDamage':
          if (DAMAGE_AMOUNT.has(step.operation) !== (step.amount !== undefined))
            reject(`${at}/amount`, 'value', DAMAGE_AMOUNT.has(step.operation)
              ? `${step.operation} requires amount` : `${step.operation} does not accept amount`);
          if (step.amount !== undefined) this.value(step.amount, `${at}/amount`, context, 'number');
          // Task L1: an Armor Slot cost names what it charges; no other adjustment has a resource.
          if ((step.operation === 'armorCost') !== (step.resource !== undefined))
            reject(`${at}/resource`, 'value', step.operation === 'armorCost' ? 'armorCost requires resource' : `${step.operation} does not accept resource`);
          if (step.resource !== undefined) {
            this.resource(step.resource, `${at}/resource`, context);
            if ('track' in step.resource && UNSPENDABLE_TRACKS.includes(step.resource.track))
              reject(`${at}/resource/track`, 'resource', 'Scars and permanently marked HP cannot pay a cost');
          }
          break;
        case 'damageGate':
          if ((step.gate === 'severity') !== (step.severity !== undefined))
            reject(`${at}/severity`, 'value', step.gate === 'severity' ? 'The severity gate requires severity' : `${step.gate} does not accept severity`);
          if ((step.gate === 'minMarkedHp') !== (step.amount !== undefined))
            reject(`${at}/amount`, 'value', step.gate === 'minMarkedHp' ? 'minMarkedHp requires amount' : `${step.gate} does not accept amount`);
          break;
        case 'damageDice':
          // Task L2a: `each` counts every hit, so it needs the success face that makes a die a hit.
          if (step.each !== undefined && step.success === undefined) reject(`${at}/each`, 'value', 'each requires success');
          this.dice(step.dice, `${at}/dice`, context);
          output = 'roll';
          break;
        case 'weaponProfile': this.dice(step.damage, `${at}/damage`, context); break;
        case 'generatedWeapon':
          if (!topLevel) reject(at, 'context', 'A generated weapon requires an unconditional passive rule');
          if (typeof step.trait === 'object') {
            const type = context.declared.states.get(step.trait.state);
            if (!type) reject(`${at}/trait/state`, 'reference', `Undeclared state "${step.trait.state}"`);
            if (type !== 'string' && (typeof type !== 'object' || !('enum' in type) || !type.enum.every(value => (TRAITS as readonly string[]).includes(value))))
              reject(`${at}/trait/state`, 'state', `The trait state "${step.trait.state}" must be a string state or an enum of trait names`);
          }
          if (step.steps) this.steps(step.steps, `${at}/steps`, context);
          break;
        case 'rollReward':
          if (!topLevel && step.instead) reject(at, 'context', INSTEAD_REWARD_CONTEXT);
          if (!topLevel) reject(at, 'context', 'rollReward requires an automatic after-roll rule for the roller (audience self, no claims, section or presentation) whose steps are all rollReward');
          break;
        case 'weaponRestriction':
          if (step.min !== undefined && step.max !== undefined && step.min > step.max)
            reject(`${at}/max`, 'bounds', 'Trait maximum must be at least the minimum');
          break;
        case 'reloading': this.dice(step.dice, `${at}/dice`, context); break;
        case 'attach':
          if (!step.trait && !step.feature && !step.automation)
            reject(at, 'value', 'attach requires a trait, feature or automation');
          if (step.automation) this.automation(step.automation, `${at}/automation`, false);
          break;
        case 'restConfig': this.restConfig(step, at, context, topLevel); break;
        case 'deathMove':
          if (!topLevel) reject(at, 'context', step.move !== undefined ? DEATH_MOVE_ACTION_CONTEXT : DEATH_MOVE_CONTEXT);
          break;
        case 'tokenLight':
        case 'tokenMovement':
          if (!topLevel || context.trigger?.type !== 'passive')
            reject(at, 'context', 'Token light and movement markers must be directly in a passive rule');
          break;
        case 'counterMax':
          if (!topLevel || context.trigger?.type !== 'passive') reject(at, 'context', COUNTER_MAX_CONTEXT);
          break;
        // Task K1: Help an Ally. The help itself is a step of an action rule the core Help an Ally dialog runs; the markers are read by
        // the host without running a rule; `helpDie` is a passive declaration whose rule condition gates it.
        case 'helpAlly':
          if (!topLevel || context.trigger?.type !== 'action') reject(at, 'context', HELP_ALLY_CONTEXT);
          break;
        case 'helpExperiences':
        case 'helpEvasion':
          if (!topLevel || context.trigger?.type !== 'passive') reject(at, 'context', HELP_MARKER_CONTEXT);
          break;
        case 'helpDie': break;
        case 'entityPool':
          if (!topLevel || context.trigger?.type !== 'passive') reject(at, 'context', ENTITY_POOL_CONTEXT);
          break;
        case 'companion': {
          // Task J2: the companion's rules; each option's automation is its own source while the option is trained.
          if (!topLevel || context.trigger?.type !== 'passive') reject(at, 'context', COMPANION_CONTEXT);
          const optionIds = new Set<string>();
          step.options.forEach((option, k) => {
            const optionPath = `${at}/options/${k}`;
            if (optionIds.has(option.id)) reject(`${optionPath}/id`, 'duplicate', `Duplicate companion option "${option.id}"`);
            optionIds.add(option.id);
            if ((option.stat === undefined) !== (option.value === undefined))
              reject(`${optionPath}/${option.stat === undefined ? 'value' : 'stat'}`, 'value', 'A companion option stat and its value go together');
            if (option.automation) this.automation(option.automation, `${optionPath}/automation`, false);
          });
          break;
        }
        case 'companionTraining':
          if (!topLevel || context.trigger?.type !== 'passive') reject(at, 'context', COMPANION_CONTEXT);
          break;
        case 'unarmoredBase':
          if (!topLevel || context.trigger?.type !== 'passive' || this.category !== 'domain-cards' || this.effectDepth > 0)
            reject(at, 'context', UNARMORED_CONTEXT);
          for (const [tier, pair] of Object.entries(step.thresholdsByTier))
            if (pair[0] > pair[1]) reject(pointer(`${at}/thresholdsByTier`, tier), 'bounds', 'The Major threshold cannot exceed the Severe threshold');
          break;
        case 'creation': case 'ignoreWeaponBurden':
          if (!topLevel || context.trigger?.type !== 'passive' || !CREATION_CATEGORIES.includes(this.category) || this.effectDepth > 0)
            reject(at, 'context', CREATION_CONTEXT);
          break;
        case 'companionIntercept':
          if (steps.some((other, k) => k < i && other.type === 'companionIntercept'))
            reject(at, 'duplicate', 'A rule declares at most one companionIntercept step');
          break;
        case 'summonEntities':
          this.value(step.count, `${at}/count`, context, 'number');
          break;
        case 'borrowCard':
          // Task J3: a top-level step of an action rule; the chosen card is `{name, level, from}`.
          if (!topLevel) reject(at, 'context', BORROW_CONTEXT);
          output = { object: { name: 'string', level: 'number', from: 'string' } };
          break;
        case 'form':
          if (!topLevel || context.trigger?.type !== 'passive') reject(at, 'context', FORM_CONTEXT);
          this.form(step, at, context);
          break;
        case 'formWaiver':
          if (!topLevel || context.trigger?.type !== 'passive') reject(at, 'context', FORM_CONTEXT);
          break;
        case 'transform':
          // Task J1: a catalog form is always named (v1 assumeBeastform); evolution raises a trait of a form the player picks.
          if (step.catalog && step.form === undefined) reject(`${at}/catalog`, 'value', 'A catalog transformation names its form');
          if (step.evolution && step.form !== undefined) reject(`${at}/evolution`, 'value', 'Evolution raises a trait of a form the player picks; remove form or evolution');
          break;
        case 'rollModifier':
          if (step.value !== undefined) this.value(step.value, `${at}/value`, context, 'number');
          if (step.dice) this.dice(step.dice, `${at}/dice`, context);
          // Task I4b: dice of a pool are marked on the roll the rule's options build, so only before a roll and only with dice.
          if (step.diceResource !== undefined && (context.trigger?.type !== 'roll' || context.trigger.phase !== 'before' || !step.dice))
            reject(`${at}/diceResource`, 'context', 'diceResource marks the dice a before-roll rule adds to the roll');
          // Task M3b: subtracted dice (a penalty die) are part of the roll a before-roll rule builds, never added to a roll in chat.
          if (step.dice?.subtract && (context.trigger?.type !== 'roll' || context.trigger.phase !== 'before'))
            reject(`${at}/dice/subtract`, 'context', 'Only a before-roll rule subtracts dice from the roll');
          break;
        case 'rollOutcome': break;
        case 'selectDice': {
          this.value(step.roll, `${at}/roll`, context, 'roll');
          if (step.where !== undefined) this.value(step.where, `${at}/where`, { ...context, scope: { ...context.scope, die: ROLL_DIE } }, 'boolean');
          output = { array: 'number', maxItems: this.bounds(step, at, context, 1000, 'Dice maximum must be at least the minimum') };
          break;
        }
        case 'editDice':
          this.value(step.roll, `${at}/roll`, context, 'roll');
          this.value(step.where, `${at}/where`, { ...context, scope: { ...context.scope, die: ROLL_DIE } }, 'boolean');
          if (step.operation === 'set') {
            if (step.value === undefined) reject(`${at}/value`, 'value', 'Setting a die requires a value');
            this.value(step.value, `${at}/value`, { ...context, scope: { ...context.scope, die: ROLL_DIE } }, 'number');
          } else if (step.value !== undefined) reject(`${at}/value`, 'value', 'Only set accepts an explicit die value');
          output = 'roll';
          break;
        case 'repostRoll':
          // Task H1: the dice of the posted roll the player may remove; the rule's own steps only (see templateContext).
          this.value(step.where, `${at}/where`, { ...context, scope: { ...context.scope, die: ROLL_DIE } }, 'boolean');
          if (step.consequence !== undefined && /[{}]/.test(step.consequence.replaceAll('{result}', '')))
            reject(`${at}/consequence`, 'value', 'A consequence can only contain the {result} placeholder');
          output = 'number';
          break;
        case 'choose': {
          let limit: number;
          if (step.inline && (!topLevel || !inlineRule(context.trigger)
              || steps.slice(0, i).some(previous => !((previous.type === 'requestAmount' || previous.type === 'choose') && previous.inline))))
            reject(`${at}/inline`, 'presentation', INLINE_CONTEXT);
          if (step.inline && (!step.options || step.min !== 1 || step.max !== 1
              || step.options.some(option => option.condition !== undefined)))
            reject(`${at}/inline`, 'presentation', 'An inline choice needs unconditional explicit options and exactly one selection');
          if (step.inline?.default !== undefined) {
            if (typeof step.inline.default === 'object') this.value(step.inline.default, `${at}/inline/default`, context, 'string');
            else if (!step.options?.some(option => option.id === step.inline?.default))
              reject(`${at}/inline/default`, 'choice', 'The default must be an available option ID');
          }
          if (step.options) {
            limit = step.options.length;
            const ids = new Set<string>();
            step.options.forEach((option, j) => {
              if (ids.has(option.id)) reject(`${at}/options/${j}/id`, 'duplicate', `Duplicate choice "${option.id}"`);
              ids.add(option.id);
              if (option.condition !== undefined) this.value(option.condition, `${at}/options/${j}/condition`, context, 'boolean');
              if (option.detail !== undefined) {
                if (!step.inline) reject(`${at}/options/${j}/detail`, 'presentation', 'Choice details require an inline control');
                this.value(option.detail, `${at}/options/${j}/detail`, context, 'number');
              }
            });
            if (step.optionsFrom) reject(`${at}/optionsFrom`, 'choice', 'Use either options or optionsFrom, not both');
          } else {
            const from = step.optionsFrom;
            if (!from) reject(at, 'choice', 'A choice requires options or optionsFrom');
            const type = this.value(from.collection, `${at}/optionsFrom/collection`, context);
            if (typeof type === 'string' || !('array' in type))
              reject(`${at}/optionsFrom/collection`, 'type', 'Data-driven options require a bounded collection');
            limit = type.maxItems;
            const child = fork(context);
            this.binding(from.item, type.array, `${at}/optionsFrom/item`, child, 'locals');
            this.value(from.id, `${at}/optionsFrom/id`, child, 'string');
            this.value(from.label, `${at}/optionsFrom/label`, child, 'string');
            if (from.condition !== undefined) this.value(from.condition, `${at}/optionsFrom/condition`, child, 'boolean');
          }
          output = { array: 'string', maxItems: this.bounds(step, at, context, limit, 'Require min <= max <= number of distinct options') };
          break;
        }
        case 'selectTargets': {
          const bound = this.bounds(step, at, context, undefined, 'Target maximum must be at least the minimum');
          if (step.filter !== undefined)
            this.value(step.filter, `${at}/filter`, { ...context, scope: { ...context.scope, candidate: 'actor' } }, 'boolean');
          output = { array: 'actor', maxItems: bound };
          break;
        }
        case 'selectEntities': {
          if (!context.declared.entities.has(step.kind))
            reject(`${at}/kind`, 'reference', `No createEntity step of this source creates "${step.kind}" entities`);
          const bound = this.bounds(step, at, context, undefined, 'Entity maximum must be at least the minimum');
          if (step.filter !== undefined)
            this.value(step.filter, `${at}/filter`, { ...context, scope: { ...context.scope, candidate: 'entity' } }, 'boolean');
          output = { array: 'entity', maxItems: bound };
          break;
        }
        case 'let': output = this.value(step.value, `${at}/value`, context); break;
        case 'branch':
          this.value(step.condition, `${at}/condition`, context, 'boolean');
          this.steps(step.then, `${at}/then`, fork(context));
          this.steps(step.else ?? [], `${at}/else`, fork(context));
          break;
        case 'forEach': {
          const type = this.value(step.collection, `${at}/collection`, context);
          if (typeof type === 'string' || !('array' in type)) reject(`${at}/collection`, 'type', 'Iteration requires a bounded collection');
          if ((step.collect === undefined) !== (step.as === undefined))
            reject(`${at}/${step.collect === undefined ? 'collect' : 'as'}`, 'collect', 'collect and as must be used together');
          const child = fork(context);
          this.binding(step.item, type.array, `${at}/item`, child, 'locals');
          // Task Z3: the item's zero-based position.
          if (step.index !== undefined) this.binding(step.index, 'number', `${at}/index`, child, 'locals');
          this.steps(step.steps, `${at}/steps`, child);
          if (step.collect !== undefined)
            output = { array: this.value(step.collect, `${at}/collect`, child), maxItems: step.maxIterations };
          break;
        }
        case 'call': {
          const template = this.templates.get(step.template);
          if (!template) reject(`${at}/template`, 'reference', `Unknown template "${step.template}"`);
          this.arguments(step.args, template.value.parameters, `${at}/args`, context);
          this.templateContext(step.template, context.trigger, `${at}/template`, context.inventory);
          output = template.value.returns?.type;
          break;
        }
        case 'handler': {
          if (!Object.hasOwn(this.handlers, step.handler))
            reject(`${at}/handler`, 'handler', `No registered handler "${step.handler}"; a catalog cannot supply executable code`);
          const signature = this.handlers[step.handler];
          this.arguments(step.args, signature.parameters, `${at}/args`, context);
          output = signature.output;
          break;
        }
        case 'applyEffect':
        case 'setMode': {
          if (step.type === 'applyEffect' && step.target) {
            const target = this.value(step.target, `${at}/target`, context);
            if (!isAssignable(target, 'actor') && !isAssignable(target, 'entity'))
              reject(`${at}/target`, 'type', `Expected actor or entity, got ${typeName(target)}`);
          }
          // Task K8: the batch of the acting character's run replaces the effect on every character; a mode, a watch, passive or
          // event rule has no such batch.
          if (step.effect.stacking === 'replaceSourceEverywhere' && (step.type !== 'applyEffect'
              || context.trigger !== undefined && !['action', 'roll', 'claim'].includes(context.trigger.type)))
            reject(`${at}/effect/stacking`, 'context', REPLACE_EVERYWHERE_CONTEXT);
          this.effect(step.effect, `${at}/effect`, context);
          if (step.type === 'applyEffect') output = 'effect';
          break;
        }
        case 'removeEffect':
          if (step.target) this.value(step.target, `${at}/target`, context, 'actor');
          break;
        case 'createEntity':
          for (const [key, value] of Object.entries(step.stats)) this.value(value, pointer(`${at}/stats`, key), context, 'number');
          output = 'entity';
          break;
        case 'updateEntity': {
          this.value(step.entity, `${at}/entity`, context, 'entity');
          for (const [key, value] of Object.entries(step.stats)) {
            if (context.stats && !context.stats.has(key))
              reject(pointer(`${at}/stats`, key), 'reference', `No createEntity step of this source declares the stat "${key}"`);
            this.value(value, pointer(`${at}/stats`, key), context, 'number');
          }
          break;
        }
        case 'removeEntity': this.value(step.entity, `${at}/entity`, context, 'entity'); break;
        case 'clearMode':
          if (!context.declared.modes.has(step.group))
            reject(`${at}/group`, 'reference', `No setMode step of this source uses the mode group "${step.group}"`);
          break;
        // Task L2b: `{source}` is the name of the rule's source unless the step gives a value of that name.
        case 'report': this.substitutions(step.values ?? {}, step.text, `${at}/text`, at, context, ['source']); break;
        // Task J4: a card move binds the card that went to the vault.
        case 'moveCard': output = MOVED_CARD; break;
        // Task I6: the ancestry (possibly a mixed "A / B") and the one feature of it the character keeps.
        case 'replaceAncestry':
          this.value(step.ancestry, `${at}/ancestry`, context, 'string');
          this.value(step.feature, `${at}/feature`, context, 'string');
          break;
      }
      if ('as' in step && step.as) {
        if (!output) reject(`${at}/as`, 'output', 'This operation does not return a value');
        this.binding(step.as, output, `${at}/as`, context);
      }
      // Task TX3b: the step's player-visible texts are explicit (checked last, so its other problems are named first).
      const missing = missingStepTexts(step)[0];
      if (missing) reject(`${at}/${missing.replace('.', '/')}`, 'texts', missingStepTextMessage(missing));
    });
  }

  private templateSize(id: string, path: string, stack: string[]): { count: number; depth: number } {
    if (stack.includes(id)) reject(path, 'cycle', `Template cycle: ${[...stack, id].join(' -> ')}`);
    const cached = this.sizes.get(id);
    if (cached) return cached;
    const template = this.templates.get(id);
    if (!template) reject(path, 'reference', `Unknown template "${id}"`);
    if (stack.length >= MAX_WORKFLOW_DEPTH) reject(path, 'limit', `Template depth exceeds ${MAX_WORKFLOW_DEPTH}`);
    const size = this.measure(template.value.steps, `${template.path}/steps`, [...stack, id]);
    this.sizes.set(id, size);
    return size;
  }

  /** An effect's own automation and the automation of each feature it grants (task J1). */
  private effectSize(effect: Effect, path: string, stack: string[]): { count: number; depth: number } {
    const own = this.automationSize(effect.automation, `${path}/automation`, stack);
    const features = this.featuresSize(effect.features, `${path}/features`, stack);
    return { count: own.count + features.count, depth: Math.max(own.depth, features.depth) };
  }

  private featuresSize(features: readonly { automation?: Automation }[] | undefined, path: string, stack: string[]): { count: number; depth: number } {
    let size = { count: 0, depth: 0 };
    (features ?? []).forEach((feature, i) => {
      const next = this.automationSize(feature.automation, `${path}/${i}/automation`, stack);
      size = { count: size.count + next.count, depth: Math.max(size.depth, next.depth) };
    });
    return size;
  }

  private automationSize(automation: Automation | undefined, path: string, stack: string[]): { count: number; depth: number } {
    let size = { count: 0, depth: 0 };
    for (const [j, rule] of (automation?.rules ?? []).entries()) {
      const next = this.measure(rule.steps, `${path}/rules/${j}/steps`, stack);
      size = { count: size.count + next.count, depth: Math.max(size.depth, next.depth) };
    }
    return size;
  }

  private measure(steps: Step[], path: string, stack: string[]): { count: number; depth: number } {
    let count = 0;
    let depth = 1;
    steps.forEach((step, i) => {
      const at = pointer(path, i);
      let size = { count: 0, depth: 0 };
      const exclusive = (alternatives: { count: number; depth: number }[]) =>
        ({ count: Math.max(0, ...alternatives.map(a => a.count)), depth: Math.max(0, ...alternatives.map(a => a.depth)) });
      if (step.type === 'call') size = this.templateSize(step.template, `${at}/template`, stack);
      else if (step.type === 'branch')
        size = exclusive([this.measure(step.then, `${at}/then`, stack), this.measure(step.else ?? [], `${at}/else`, stack)]);
      else if (step.type === 'table')
        size = exclusive(step.outcomes.map((outcome, j) => this.measure(outcome.steps ?? [], `${at}/outcomes/${j}/steps`, stack)));
      else if (step.type === 'forEach') {
        size = this.measure(step.steps, `${at}/steps`, stack);
        size = { ...size, count: size.count * step.maxIterations };
      } else if (step.type === 'applyEffect' || step.type === 'setMode')
        size = this.effectSize(step.effect, `${at}/effect`, stack);
      else if (step.type === 'form')
        size = this.featuresSize(step.features, `${at}/features`, stack);
      else if (step.type === 'attach') size = this.automationSize(step.automation, `${at}/automation`, stack);
      else if (step.type === 'handler' && Object.hasOwn(this.handlers, step.handler)) {
        for (const [name, type] of Object.entries(this.handlers[step.handler].parameters)) {
          const kind = definitionKind(type);
          const argument = step.args[name];
          if (!kind || argument === undefined || !(definitionShapes[kind] as (value: unknown) => boolean)(argument)) continue;
          const part = kind === 'effect'
            ? this.automationSize((argument as unknown as Effect).automation, pointer(`${at}/args`, name), stack)
            : this.measure((argument as unknown as Rule).steps, `${pointer(`${at}/args`, name)}/steps`, stack);
          size = { count: size.count + part.count, depth: Math.max(size.depth, part.depth) };
        }
      }
      count += 1 + size.count;
      depth = Math.max(depth, 1 + size.depth);
      if (count > MAX_EXPANDED_STEPS) reject(at, 'limit', `Expanded workflow exceeds ${MAX_EXPANDED_STEPS} steps`);
      if (depth > MAX_WORKFLOW_DEPTH) reject(at, 'limit', `Workflow depth exceeds ${MAX_WORKFLOW_DEPTH}`);
    });
    return { count, depth };
  }
}

function checkHandlers(handlers: Readonly<Record<string, Signature>>): void {
  assertJson(handlers);
  for (const [key, signature] of Object.entries(handlers)) {
    if (!signatureShape(signature))
      throw new CatalogValidationError(shapeDiagnostics(signatureShape.errors ?? [], pointer('/handlers', key)));
    const path = pointer('/handlers', key);
    for (const [name, type] of Object.entries(signature.parameters)) checkType(type, pointer(`${path}/parameters`, name), true);
    if (signature.output) checkType(signature.output, `${path}/output`, false);
  }
}

function checkTemplates(templates: readonly Template[], prefix: string): void {
  templates.forEach((template, i) => {
    if (!templateShape(template)) throw new CatalogValidationError(shapeDiagnostics(templateShape.errors ?? [], pointer(prefix, i)));
  });
}

/** Strict, non-mutating validation. Returns the same object only after structural and semantic checks pass. */
export function validateCatalog(value: unknown, options: ValidationOptions = {}): Catalog {
  try {
    assertJson(value);
    if (!catalogShape(value)) throw new CatalogValidationError(shapeDiagnostics(catalogShape.errors ?? []));
    checkHandlers(options.handlers ?? {});
    checkTemplates(options.templates ?? [], '/options/templates');
    const validator = new Validator(value.category, value.templates, options);
    validator.validateTemplates();
    validator.validateEntries(value.entries);
    return value;
  } catch (error) {
    if (!(error instanceof CatalogValidationError)) throw error;
    throw new CatalogValidationError(error.diagnostics, value);
  }
}

/** Validates a shared template library; `options.templates` supplies the libraries it may call into. */
export function validateTemplateLibrary(value: unknown, options: ValidationOptions = {}): TemplateLibrary {
  try {
    assertJson(value);
    if (!libraryShape(value)) throw new CatalogValidationError(shapeDiagnostics(libraryShape.errors ?? []));
    checkHandlers(options.handlers ?? {});
    checkTemplates(options.templates ?? [], '/options/templates');
    new Validator(undefined, value.templates, options).validateTemplates();
    return value;
  } catch (error) {
    if (!(error instanceof CatalogValidationError)) throw error;
    throw new CatalogValidationError(error.diagnostics, value);
  }
}

export function requireEnvelope(value: unknown, version: number): asserts value is Record<string, unknown> {
  assertJson(value);
  if (!isObject(value)) reject('', 'catalog', 'Expected a catalog object');
  if (value.format !== 'dmmap-daggerheart') reject('/format', 'format', 'Expected "dmmap-daggerheart"');
  if (value.version !== version) reject('/version', 'version', `Expected catalog version ${version}, received ${JSON.stringify(value.version) ?? 'missing'}`);
}
