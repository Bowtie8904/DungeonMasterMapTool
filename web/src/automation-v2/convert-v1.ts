import { CatalogValidationError, isObject, pointer, reject } from './diagnostics';
import { CATEGORIES, DEATH_MOVE_KINDS, DEATH_MOVES, HELP_DICE, TOKEN_CONDITION_ICONS, TRAITS, type Automation, type HelpDie, type Catalog, type Category, type Dice, type RollModifierDice, type Effect,
  type EffectFeature, type EffectWeapon, type FormFeature, type FormStep, type Invite, type LinkedItem,
  ROLL_TRAITS, type Expression, type NumberValue, type ResourceRef, type RollTarget, type Rule, type Stat, type Step,
  type Texts, type Trigger, type ValidationOptions } from './schema';
import { linkFormFeatures, V1_FORM_GROUP, V1_FORM_LABEL } from './transform';
import { requireEnvelope, validateCatalog } from './validate';
import { catalogTextNames, fillAutomationTexts, fillEffectTexts, type TextNames } from './required-texts';
import { fillBoundTexts } from './runtime';
import { notEnoughTrackText, trackNoun, validateTexts } from '../daggerheart/texts';
import { sharedText } from '../daggerheart/text-catalog';

/**
 * Fields that cannot combine with a resource roll: v1 reads some of them before the roll's dialog (`selectAmount`, `confirm`, the `actionRoll` label and
 * Spellcast blocker) and ignores the others, so no single v2 order reproduces them.
 */
const RESOURCE_ROLL_IGNORES = ['selectAmount', 'actionRoll', 'confirm', 'damage', 'sendRoll'] as const;

type LegacyObject = Record<string, unknown>;
const COMMON = ['id', 'label', 'description', 'texts', 'uses', 'usesSource', 'cost', 'steps',
  'requiresResource', 'resourceEmpty', 'requiresEffect', 'excludesEffect', 'requiresFeature',
  'excludesFeature', 'minimumHope', 'requiresZeroHope', 'loadoutDomain', 'report'];
const WINDOWS = ['shortRest', 'longRest', 'rest', 'scene', 'session'] as const;
const CORE = ['hp', 'stress', 'hope', 'armor'] as const;
/** v1 effect lifecycle fields the converter maps to `ends`, `while` and `onlineCondition` (task G3a). */
const LIFECYCLE_FIELDS = ['endOnDamage', 'endAfterIncomingDamage', 'endOnMarkedHp', 'endOnMarkedHpCount', 'endOnDealtDamage',
  'endOnAttack', 'endOnAction', 'maintainOnAction', 'tokenResource', 'requiresEffect', 'onlineCondition', 'endOnSourceSevere',
  // Task J2: v1 keeps the effect only while the companion is available (syncEffectDependencies).
  'requiresCompanion'] as const;

/** Roll tags of damage rolls; v1 applies only one of several otherwise identical modifiers on these (engine.ts damageModifiers). */
const DAMAGE_TAGS = ['damage', 'spelldamage', 'magicdamage', 'physicaldamage'] as const;
/** Task K6: the fields the host stamps on a DM-managed effect instance (DmCustomEffects.java); see convertV1DmEffect. */
const DM_FIELDS = ['dmManaged', 'dmUsesRemaining', 'dmUsesMax', 'dmConsumeOnRoll'] as const;
/** Task K6: the roll tags a DM effect can expire on (DmCustomEffects.ROLLS, plus the physical damage tag v1 also matches). */
const DM_ROLLS = ['action', 'reaction', 'attack', 'spellcast', ...DAMAGE_TAGS, ...TRAITS.map(trait => `trait:${trait}`)] as const;
/** Task Q3: effect-instance data (provenance and the Manual override's recorded deltas); see convertV1EffectInstance. */
const INSTANCE_FIELDS = ['manualChanges', 'sourceActorId', 'sourceKey', 'unloadedWeapon'] as const;

/**
 * Task TX3c: the Elemental Aura: Earth party grant v1's host built in code (DruidEffects.earthGrant) and its effects-list reason,
 * now declared by the Earth aura effect (`Effect.partyGrant`): an optional +1 on Strength rolls in the selection group
 * `earth-aura`, so several auras never stack. A generator default (the converter writes it), never read at runtime.
 */
const PRE_TX3C_EARTH_GRANT: NonNullable<Effect['partyGrant']> = {
  effect: {
    key: 'Elemental Aura: Earth - Strength', name: 'Elemental Aura: Earth - Strength', kind: 'buff', duration: 'manual', stacking: 'replaceKey',
    text: 'Select +1 Strength only while within Close range of the druid. Multiple Earth auras do not stack.',
    automation: { rules: [{ id: 'option-strength', label: 'Earth aura: +1 Strength (within Close range)',
      trigger: { type: 'roll', phase: 'before', on: 'trait:Strength', activation: 'optional', audience: 'self', scope: 'any' },
      steps: [{ type: 'rollModifier', value: 1 }], description: 'Select only while within Close range of the granting druid.',
      presentation: { mergeRollModifier: true, optionId: 'strength', selectionGroup: 'earth-aura' },
      texts: { name: 'Elemental Aura: Earth - Strength', option: 'Earth aura: +1 Strength (within Close range)',
        applied: 'Elemental Aura: Earth - Strength - Earth aura: +1 Strength (within Close range)' } }] },
  },
  dismiss: 'Ends automatically with the granting druid\'s Earth aura; select the roll option only when in range.',
};

/** Task I7: the effect v1's host stores for every `menacingReach` action (resolveWarlockAction names it so). */
const MENACING_REACH = 'Menacing Reach';

/** True when a v1 effect declares the resource `id` among its own `resources`. */
function declaresResource(effect: LegacyObject, id: string): boolean {
  return Array.isArray(effect.resources) && effect.resources.some(resource => isObject(resource) && resource.id === id);
}

const STATS: readonly string[] = ['evasion', 'armorScore', 'majorThreshold', 'severeThreshold', 'thresholds',
  'proficiency', 'loadoutMax', 'traits', ...TRAITS.map(trait => `trait.${trait}`)];

function object(value: unknown, path: string, keys?: readonly string[]): LegacyObject {
  if (!isObject(value)) reject(path, 'v1-shape', 'Expected an object');
  if (keys) for (const key of Object.keys(value))
    if (!keys.includes(key)) reject(pointer(path, key), 'v1-unsupported', `Unsupported v1 field "${key}"; no lossless conversion is defined`);
  return value;
}

/**
 * Action fields after which the v1 sheet button returns before it reaches `sendRoll` (view.ts actionButton), so v1 never sends the
 * roll. A converted action must not send it either, whatever other field a later task converts.
 */
export const SEND_ROLL_PREEMPTED_BY = ['hostOwned', 'specialAction', 'copycat', 'target', 'giveFear', 'chatDamage', 'witchAction',
  'bloodAutomation', 'summon', 'deathMove', 'codexSwap', 'hopeDice', 'resourceRoll', 'patronDice', 'spendFavor', 'menacingReach',
  'channelRawPower', 'chooseEffects', 'assumeBeastform', 'beastform', 'evolution', 'channel', 'aura', 'shiftStance', 'refocus',
  'ancestryChoice', 'distributeHope', 'check', 'chatBenefits', 'transferHope', 'damage', 'actionRoll', 'splendorAction', 'helpAlly'] as const;

/** Task K3/K7: why a `splendorAction` kind does not convert (code `v1-splendor`, owner K). */
const SPLENDOR_BLOCKERS: Record<string, string> = {};

function array(value: unknown, path: string): unknown[] {
  if (!Array.isArray(value)) reject(path, 'v1-shape', 'Expected an array');
  return value;
}

function text(value: unknown, path: string, blank = false): string {
  if (typeof value !== 'string' || !blank && !value.trim()) reject(path, 'v1-shape', 'Expected a nonblank string');
  return value;
}

function numeric(value: unknown, path: string): number {
  if (typeof value !== 'number' || !Number.isFinite(value)) reject(path, 'v1-shape', 'Expected a finite number');
  return value;
}

function flag(value: unknown, path: string): boolean {
  if (typeof value !== 'boolean') reject(path, 'v1-shape', 'Expected a boolean');
  return value;
}

function oneOf<const T extends string>(value: unknown, options: readonly T[], path: string): T {
  for (const option of options) if (value === option) return option;
  return reject(path, 'v1-shape', `Expected one of ${JSON.stringify(options)}`);
}

function identifier(value: unknown, path: string): string {
  const id = text(value, path);
  if (!/^[A-Za-z0-9_-]{1,128}$/.test(id) || ['__proto__', 'constructor', 'prototype'].includes(id))
    reject(path, 'v1-id', 'Expected an ID of 1-128 letters, digits, underscores or hyphens, not a reserved name');
  return id;
}

/** Visits converted v2 steps, including the steps of branches, loops and table outcomes. */
function walkV2(steps: readonly Step[], visit: (step: Step) => void): void {
  for (const step of steps) {
    visit(step);
    if (step.type === 'branch') { walkV2(step.then, visit); walkV2(step.else ?? [], visit); }
    else if (step.type === 'forEach') walkV2(step.steps, visit);
    else if (step.type === 'table') step.outcomes.forEach(outcome => walkV2(outcome.steps ?? [], visit));
  }
}

function expression(value: NumberValue): string { return typeof value === 'number' ? String(value) : value.expr; }
function formula(expr: string): Expression { return { expr }; }

/**
 * Task TX0b: a noun counted by the expression `count` in a generated line: the noun itself (braces escaped) when its singular is
 * the same, else the placeholder `{<as>}` with a value that picks `one` for exactly 1 ("1 token", "2 tokens").
 */
function countedNoun(one: string, many: string, count: string, as: string): { text: string; values: Record<string, Expression> } {
  if (one === many) return { text: many.replace(/[{}]/g, brace => brace + brace), values: {} };
  return { text: `{${as}}`, values: { [as]: formula(`${count} == 1 ? ${JSON.stringify(one)} : ${JSON.stringify(many)}`) } };
}

/** Task TX0b: the singular of a resource label as v1 entries write them ("Feed tokens" -> "Feed token"); other labels stay. */
function singularLabel(label: string): string {
  return label.replace(/\btokens$/, 'token');
}

/** Task K1: a v1 Help an Ally die (v1's host accepts these sizes only, `HelpAllyRules.die`). */
function helpDie(value: unknown, path: string): HelpDie {
  const die = numeric(value, path);
  if (!(HELP_DICE as readonly number[]).includes(die)) reject(path, 'v1-bounds', 'A help die is a d4, d6, d8, d10, d12, d20 or d100');
  return die as HelpDie;
}
function nonnegative(value: NumberValue, minimum = 0): NumberValue {
  return typeof value === 'number' ? Math.max(minimum, value) : formula(`max(${minimum}, ${value.expr})`);
}

function texts(value: unknown, path: string): Texts {
  const input = object(value, path);
  const issues = validateTexts(input, path);
  if (issues.length) reject(path, 'v1-text', issues[0]);
  const result: Texts = {};
  for (const key of ['button', 'blocked', 'chatButton', 'roll', 'reportTitle', 'name', 'option', 'optionNote', 'applied'] as const)
    if (input[key] !== undefined) result[key] = text(input[key], pointer(path, key), true);
  if (input.report !== undefined) result.report = array(input.report, `${path}/report`).map((line, i) => text(line, `${path}/report/${i}`, true));
  return result;
}

/** True when a nested v1 effect named `name` declares a counter (the effect an `effectCounters` entry displays). */
function declaresEffectCounter(value: unknown, name: string): boolean {
  if (Array.isArray(value)) return value.some(item => declaresEffectCounter(item, name));
  if (!isObject(value)) return false;
  return value.name === name && isObject(value.counter) || Object.values(value).some(item => declaresEffectCounter(item, name));
}

/** A v1 martial stance (`Automation.stances`, task F2); `at` is its JSON Pointer. */
interface Stance { name: string; tier: number; effect: LegacyObject; chooseTrait: boolean; at: string }

/**
 * v1 `Automation.unarmedWeapon` (task F4): a weapon template (no trait) the source grants while the character has no other
 * active weapon, with the player's trait choice (v1 default: the highest trait, kept once chosen) and v1's hard-coded +1 Evasion
 * while it is active. It becomes a `generatedWeapon` step whose trait is the source state `unarmedTrait` (the reserved slot the
 * sheet's legacy `brawlerTrait` migrates into, task B) and whose own modifier is that Evasion bonus.
 */
function unarmedWeapon(value: unknown, path: string): Rule {
  const weapon = object(value, path, ['name', 'slot', 'damageType', 'range', 'damage', 'hands', 'tier']);
  const damage = text(weapon.damage, `${path}/damage`);
  if (!/^[0-9]{0,3}d[0-9]{1,4}(\+[0-9]{0,3}d[0-9]{1,4})*([+-][0-9]{1,4})?$/.test(damage) || damage.length > 64)
    reject(`${path}/damage`, 'v1-shape', 'Expected weapon damage dice such as "d8+d6"');
  if (weapon.hands !== 1 && weapon.hands !== 2) reject(`${path}/hands`, 'v1-shape', 'Expected 1 or 2 hands');
  const hands = weapon.hands;
  const tier = numeric(weapon.tier, `${path}/tier`);
  if (!Number.isInteger(tier) || tier < 1 || tier > 4) reject(`${path}/tier`, 'v1-bounds', 'Tier must be a whole number from 1 to 4');
  const total = (name: string) => `actor.stats.traits.${name}`;
  // The highest total; a trait beats every earlier one strictly and every later one by at least a tie (v1's reduce).
  const highest = TRAITS.slice(0, -1).reduceRight((otherwise, name, i) =>
    `(${TRAITS.map((other, j) => j === i ? undefined : `${total(name)} ${j < i ? '>' : '>='} ${total(other)}`).filter(Boolean).join(' && ')}) ? ${JSON.stringify(name)} : (${otherwise})`,
  JSON.stringify(TRAITS[TRAITS.length - 1]));
  return { id: 'unarmed-weapon', trigger: { type: 'passive' }, steps: [
    { type: 'state', id: 'unarmedTrait', valueType: 'string', initial: formula(highest) },
    { type: 'generatedWeapon', name: text(weapon.name, `${path}/name`),
      slot: oneOf(weapon.slot, ['Primary', 'Secondary'], `${path}/slot`),
      range: text(weapon.range, `${path}/range`), damage,
      damageType: oneOf(weapon.damageType, ['phys', 'magic'], `${path}/damageType`), hands, tier,
      trait: { state: 'unarmedTrait' }, steps: [{ type: 'modify', stat: 'evasion', value: 1 }] },
  ] };
}

/** True for the melee range of the roll's weapon, after a weapon profile (v1 compares `range.toLowerCase() === 'melee'`). */
const MELEE = 'lower(event.roll.weaponRange) == "melee"';

/**
 * v1 `Automation.criticalMelee {hope, stress, proficiency}` (task F4): on a critical Melee weapon attack the roll's one reward claim
 * gains extra Hope and clears extra Stress, and that attack's damage gains Proficiency. It becomes a roll reward bonus rule
 * (`rollReward`, folded into the claim) and a hidden automatic damage rule whose `outgoingDamage` Proficiency is critical-only.
 */
function criticalMelee(value: unknown, path: string): Rule[] {
  const input = object(value, path, ['hope', 'stress', 'proficiency']);
  const amount = (key: 'hope' | 'stress' | 'proficiency') => {
    if (input[key] === undefined) return 0;
    const n = numeric(input[key], `${path}/${key}`);
    if (!Number.isInteger(n) || n < 0 || n > 100) reject(`${path}/${key}`, 'v1-bounds', `${key} must be a whole number from 0 to 100`);
    return n;
  };
  const hope = amount('hope'), stress = amount('stress'), proficiency = amount('proficiency');
  const rules: Rule[] = [];
  if (hope || stress) rules.push({ id: 'critical-melee-reward',
    trigger: { type: 'roll', phase: 'after', on: 'attack', activation: 'automatic' },
    condition: formula(`event.roll.critical && ${MELEE}`),
    steps: [{ type: 'rollReward', ...hope && { hope }, ...stress && { stress } }] });
  if (proficiency) rules.push({ id: 'critical-melee-damage',
    trigger: { type: 'roll', phase: 'before', on: 'damage', activation: 'automatic' },
    condition: formula(MELEE), presentation: { hidden: true },
    steps: [{ type: 'outgoingDamage', proficiency, critical: true }] });
  return rules;
}

/**
 * Task G3h: v1 `usesOverrides {"<usage key>": n}` raises the uses (`uses.max`) of the source with that usage key to at least n
 * while this source is active (v1 `usesMax`, the host's `effectiveFeatureUses`). Each entry becomes a `counterMax` of that
 * source's `source` counter, the counter v1 `uses` converts to.
 */
function usesOverrides(value: unknown, path: string): Rule {
  const input = object(value, path);
  const steps: Step[] = Object.entries(input).map(([key, max]) => {
    const at = pointer(path, key);
    if (!/^(feat|card|weapon|armor|item):[^/]+$/.test(key) || key.length > 1030)
      reject(at, 'v1-reference', `"${key}" is not the usage key of a feature, card, weapon, armor or item (feat:<name>...)`);
    const amount = numeric(max, at);
    if (!Number.isInteger(amount) || amount < 1 || amount > 1000000)
      reject(at, 'v1-bounds', 'A uses override must be a whole number from 1 to 1000000');
    return { type: 'counterMax', source: key, counter: 'source', max: amount };
  });
  if (!steps.length) reject(path, 'v1-shape', 'usesOverrides needs at least one entry');
  return { id: 'uses-overrides', trigger: { type: 'passive' }, steps };
}

/** A row blocker: a leading `require` step ordered by where v1's `actionBlocker` checks it. */
interface Gate { rank: number; step: Step }

class SourceConverter {
  private readonly resources = new Set<string>();
  private readonly resourceLabels = new Map<string, string>();
  /** Why a resource cannot pay, as players read it: a core track's shared wording, else the resource's own label. */
  private notEnough(resource: string): string {
    return ['hope', 'stress', 'armor', 'hp', 'scars', 'gold'].includes(resource) ? notEnoughTrackText(resource)
      : `Not enough ${this.resourceLabels.get(resource) ?? resource}`;
  }
  /**
   * Task TX0b: v1's host line for a selected amount, "Selected {amount} <noun>.", naming a core track by its noun ("Hope", "HP")
   * and any other resource by its label, singular for exactly 1.
   */
  private selected(resource: string, amount = 'results.amount'): { text: string; values: Record<string, Expression> } {
    const track = ['hope', 'stress', 'armor', 'hp', 'scars', 'gold'].includes(resource);
    const label = this.resourceLabels.get(resource) ?? resource;
    const noun = countedNoun(track ? trackNoun(resource, 1) : singularLabel(label), track ? trackNoun(resource, 2) : label, amount, 'selected');
    return { text: `Selected {amount} ${noun.text}.`, values: { amount: formula(amount), ...noun.values } };
  }
  /** Task TX0b: the line of tokens gained into the pool labeled `label`, singular for exactly 1. */
  private gainedReport(label: string): Step {
    const noun = countedNoun(singularLabel(label), label, 'results.tokens', 'noun');
    return { type: 'report', text: `{source}: gained {tokens} ${noun.text}.`, values: { tokens: formula('results.tokens'), ...noun.values } };
  }
  /** The declared maximum of each pool this source declares (task I8: an alternative reward into a full pool is unavailable). */
  private readonly resourceMaxes = new Map<string, NumberValue>();
  private readonly resourceSteps = new Map<string, Extract<Step, { type: 'resource' }>>();
  /** Pools this source references but does not declare, by ID, with the access its references need (task N2). */
  private readonly bindings = new Map<string, 'read' | 'write'>();
  private readonly counters: Step[] = [];
  private readonly ids = new Set<string>();
  private sourceLimit = false;
  /** Task RD4: the kind of the source's v1 `deathMove` (its death-move actions and Life Ward's ward read it). */
  private deathKind?: string;
  /** Task K1: the source gives Evasion when its character helps with Hope (v1 `helpAllyEvasion`), which spends its source use. */
  private helpEvasion = false;
  /** The action being converted runs on the host (`target`, `check` or `chatBenefits`) rather than as a browser self action. */
  private hostRun = false;
  /** Task RD2: the path of the rest benefit being converted: its own gates are blockers of the rest dialog, and it consumes nothing by itself. */
  private restPath: string | undefined;
  /**
   * Task K8: the steps being converted are applied by v1's host feature action (an action it runs, or a roll trigger with a target),
   * which sweeps an `exclusiveSource`/`endOnSourceSevere` effect of the caster off every character before applying it. A claimed
   * benefit, a Spellcast success, a mitigation option or a channel benefit is applied elsewhere and never swept.
   */
  private sweep = false;
  /** Task K9: the steps being converted are a chat benefit's, whose effects may require the caster's effect (requiresSourceEffect). */
  private claimEffects = false;
  /** Task Z1: the applying character's pools the effect being converted (a linked grant's effect) spends, by ID with their label. */
  private linkedSourcePools?: Readonly<Record<string, string>>;
  /** Task K9: the source's v1 `lunarPhases` (each phase's faces and v1 effect definition), read by its lunar actions. */
  private lunarPhases?: { faces: number[]; effect: LegacyObject; path: string }[];
  /** Task Z3: the source's v1 dice pool (`Automation.dicePool`), which its `rollDicePool` actions roll. */
  private dicePool?: DicePoolSpec;
  /** The source declares the optional number state `banishDifficulty` (v1 `Automation.banishDifficulty`, task N2). */
  private banishState = false;
  /** True while converting a source that has an attack action roll, which v1 pairs with the source's damage action. */
  private attackRoll = false;
  /** The rule ID of the damage action whose feature weapon the source's attack action rolls carry (task G2c). */
  private attackDamage?: string;
  /** The stances this source declares (v1 `Automation.stances`, task F2), which its `shiftStance` actions offer. */
  private stances?: Stance[];
  /** Task L1: the automation an attachment adds to its gear (`attach.automation`), which v1 merges into that gear's own. */
  attached = false;
  /** The source's v1 `actions` (a `followUpAction` names one of them, task G2e). */
  private actionsInput: unknown[] = [];
  /** Task Z5: the automation's roll triggers (both lists), read by `plainHostResourceRoll`. */
  private triggersInput: unknown[] = [];
  /** Rules generated beside the converted ones (task G2e: chat damage follow-ups and option after-roll checks), appended last. */
  private readonly extraRules: Rule[] = [];
  /** Task J4: the effect being converted is a `channelRawPower` effect (see `channelRawPower`). */
  private cardLevelEffect = false;
  /** Task L3: the effect being converted is a stored-value effect (see `storedEffect`); its `@stored` reads `params.stored`. */
  private storedValueEffect = false;
  /** The converted initial value of every resource this source declares (task G3d, the refill value of a portion pool). */
  private readonly resourceInitial = new Map<string, NumberValue>();
  /**
   * The portion pools of a consumable (v1 `portions` of its `actions`): using up a unit refills each of them to its initial
   * value for the next unit (task G3d, `useConsumableUnit`).
   */
  private readonly portionPools = new Map<string, NumberValue>();

  /** `counter`: the converted effect declares number state `counter`; `die`: its `@die` placeholders read the application-time bindings. */
  constructor(private readonly category?: Category, private readonly effectContext?: { counter: boolean; die: boolean;
    /** Task J4: the effect Channel Raw Power applies; its `@cardLevel` reads the twice-the-level bonus binding `bonus`. */
    cardLevel?: boolean;
    /** Task L3: a stored-value effect; its `@stored` reads the binding `stored`. */
    stored?: boolean;
    /** The effect being converted: its name and, when it declares a counter, the counter's maximum (task F3, `advanceEffect`). */
    name?: string; counterMax?: NumberValue;
    /**
     * Task Z1: pools of the character that applied the effect, by ID with their label: the effect binds each with write access as
     * `bindPool {actor: "source"}` (v1's `talisman-tokens` mirrors and `linkedTokenResource`).
     */
    sourcePools?: Readonly<Record<string, string>> },
  /** The name of the catalog entry whose own automation this is, when known (its `card:<name>` roll tag, task G2c). */
  private readonly entryName?: string,
  /** The name of the source (a feature, card, item, ...) being converted, when known (task K4: a party downtime grant is named by it). */
  private readonly sourceName?: string) {}

  /** Source roll triggers that advance an effect of this source (v1 `advanceEffect`); each moves into that effect's automation (task F3). */
  private readonly advancing = new Map<string, { trigger: unknown; path: string; consumed: boolean }[]>();
  /** Source roll triggers on a Deathrun result (v1 `deathrunResult`); each moves into the run's effect (task H1, `deathrunRun`). */
  private readonly runEnders: { trigger: unknown; path: string; consumed: boolean }[] = [];

  convert(value: unknown, path: string): Automation {
    const input = object(value, path, ['modifiers', 'conditionalModifiers', 'resources', 'uses', 'actions',
      'conditionalActions', 'rollOptions', 'conditionalRollOptions', 'rollTriggers', 'conditionalRollTriggers',
      'manual', 'texts', 'damage', 'damageTypeChoice', 'alternateProfiles', 'requirement', 'reloading', 'attach',
      'hideSpellcast', 'spellcastDifficulty', 'experienceRefund', 'effectCounters', 'classResourceOnly', 'banishDifficulty', 'stances',
      'spellcastSuccessSteps', 'tokenLight', 'tokenLightSettings', 'unarmedWeapon', 'criticalMelee', 'hopeReward', 'actionBenefits', 'usesOverrides',
      'equipEffect', 'armorFullEffect', 'armorHalfEffect', 'armorFullHeldEffect', 'zeroHopeClearArmor', 'overflowHope', 'elementChoice', 'channelBenefit', 'entity',
      'mitigation', 'conditionalMitigation', 'companion', 'companionTraining', 'helpAllyDie', 'helpAllyEvasion', 'helpAllyExperience', 'beastforms', 'beastformFree',
      'grantsFeatures', 'groupGrantedFeatures',
      // Task L2c.
      'unarmoredBase', 'conditionalDamageRewards',
      // Task RD1.
      'rest',
      // Task Z2.
      'restReroll',
      // Task RD5.
      'creation', 'ignoreWeaponBurden',
      // Task RD3.
      'automaticRestUse', 'automaticRestUseOnAttempt',
      // Task K9: the Lunar Phases effects the witchAction lunarRoll/lunarAdvance actions apply.
      'lunarPhases',
      // Task RD4.
      'deathMove',
      // Task K4.
      'partyDowntime',
      // Task Z3.
      'dicePool']);
    const result: Automation = { rules: [] };
    if (input.dicePool !== undefined) {
      this.dicePool = dicePoolSpec(input.dicePool, `${path}/dicePool`, (value, at) => this.amount(value, at));
      // v1 shows the pool's kept dice in a header vital and the feature's quick-access card (dicePoolControls) and hides their
      // effects from the effects list.
      result.presentation = { ...result.presentation, dicePools: [{ label: this.dicePool.label, effect: this.dicePool.label, face: 'value' }] };
    }
    if (input.lunarPhases !== undefined) this.lunarPhases = this.lunarPhaseList(input.lunarPhases, `${path}/lunarPhases`);
    if (input.texts !== undefined) result.texts = texts(input.texts, `${path}/texts`);
    if (input.hideSpellcast !== undefined && flag(input.hideSpellcast, `${path}/hideSpellcast`))
      result.presentation = { hideProseControls: true };
    if (input.spellcastDifficulty !== undefined)
      result.presentation = { ...result.presentation, spellcastDifficulty: numeric(input.spellcastDifficulty, `${path}/spellcastDifficulty`) };
    if (input.classResourceOnly !== undefined && flag(input.classResourceOnly, `${path}/classResourceOnly`))
      result.presentation = { ...result.presentation, resourceLayout: 'card' };
    if (input.effectCounters !== undefined) {
      const at = `${path}/effectCounters`;
      result.presentation = { ...result.presentation, effectCounters: array(input.effectCounters, at).map((value, i) => {
        const counter = object(value, `${at}/${i}`, ['label', 'effect', 'cardOnly']);
        const effect = text(counter.effect, `${at}/${i}/effect`);
        // Task K9: v1 gives every Lunar Phases effect its die as a counter when it applies it.
        if (!declaresEffectCounter(input, effect) && !this.lunarPhases?.some(phase => phase.effect.name === effect))
          reject(`${at}/${i}/effect`, 'v1-reference', `Effect "${effect}" with a counter is not defined in this automation; a counter shown for another source's effect needs an explicit binding`);
        return { label: text(counter.label, `${at}/${i}/label`), effect,
          ...counter.cardOnly !== undefined && { cardOnly: flag(counter.cardOnly, `${at}/${i}/cardOnly`) } };
      }) };
    }
    if (input.grantsFeatures !== undefined || input.groupGrantedFeatures !== undefined) {
      // Task K4: v1 names the features a feature grants (hydrated onto a sheet that holds the feature, text refreshed) and may
      // nest them under it. Both are catalog presentation read from class, subclass and heritage features only.
      const at = `${path}/grantsFeatures`;
      if (this.category !== undefined && !(['classes', 'ancestries', 'communities', 'transformations'] as (string | undefined)[]).includes(this.category))
        reject(at, 'v1-ambiguous', 'v1 reads granted features from class, subclass and heritage features only');
      if (input.grantsFeatures !== undefined) {
        const names = array(input.grantsFeatures, at).map((value, i) => text(value, `${at}/${i}`));
        if (!names.length) reject(at, 'v1-shape', 'grantsFeatures needs at least one feature name');
        if (names.length > 64) reject(at, 'v1-bounds', 'grantsFeatures names at most 64 features');
        names.forEach((name, i) => {
          if (names.indexOf(name) !== i) reject(`${at}/${i}`, 'v1-ambiguous', `Feature "${name}" is listed twice`);
        });
        result.presentation = { ...result.presentation, grantsFeatures: names };
      }
      if (input.groupGrantedFeatures !== undefined && flag(input.groupGrantedFeatures, `${path}/groupGrantedFeatures`))
        result.presentation = { ...result.presentation, groupGrantedFeatures: true };
    }
    if (input.banishDifficulty !== undefined && flag(input.banishDifficulty, `${path}/banishDifficulty`)) {
      // v1 shows an editable "Banish difficulty" number on a domain card that a blank value clears (view.ts); the value is
      // card data (migrated to state.banishDifficulty, task B). Task N2: a clearable number state edited as a state field.
      if (this.category !== 'domain-cards')
        reject(`${path}/banishDifficulty`, 'v1-ambiguous', 'v1 shows the Banish difficulty field only on domain cards; remove banishDifficulty');
      this.banishState = true;
      result.rules.push({ id: 'banish-difficulty', trigger: { type: 'passive' },
        steps: [{ type: 'state', id: 'banishDifficulty', valueType: 'number', optional: true }] });
      result.presentation = { ...result.presentation, stateFields: [{ state: 'banishDifficulty', label: 'Banish difficulty' }] };
    }
    if (input.elementChoice !== undefined) {
      // Task I3: v1 `elementChoice` (Elementalist) is a required creation choice persisted as the sheet's `element`, which an
      // existing sheet without a choice can set once on the feature (view.ts). It becomes the optional enum state `element` (the
      // reserved legacy slot of the sheet's `element`, task B, which seeds it), a set-once choice field, and the creation wizard
      // reads its values (`stateChoices`, mancer.ts and rules.ts).
      const at = `${path}/elementChoice`;
      if (this.category !== undefined && this.category !== 'classes')
        reject(at, 'v1-ambiguous', 'v1 offers the element choice only for a class or subclass feature; remove elementChoice');
      const elements = array(input.elementChoice, at).map((value, i) => identifier(value, `${at}/${i}`));
      if (!elements.length) reject(at, 'v1-shape', 'elementChoice needs at least one element');
      if (elements.length > 256) reject(at, 'v1-bounds', 'elementChoice offers at most 256 elements');
      elements.forEach((element, i) => {
        if (elements.indexOf(element) !== i) reject(`${at}/${i}`, 'v1-ambiguous', `Element "${element}" is listed twice`);
      });
      result.rules.push({ id: 'element-choice', trigger: { type: 'passive' },
        steps: [{ type: 'state', id: 'element', valueType: { enum: elements }, optional: true }] });
      result.presentation = { ...result.presentation,
        stateFields: [...result.presentation?.stateFields ?? [], { state: 'element', label: 'Element', once: true }] };
    }
    if (input.manual !== undefined)
      result.notes =array(input.manual, `${path}/manual`).map((note, i) => text(note, `${path}/manual/${i}`, true));
    if (input.experienceRefund !== undefined) {
      const at = `${path}/experienceRefund`;
      if (this.category && !(['classes', 'ancestries', 'communities', 'transformations'] as (string | undefined)[]).includes(this.category))
        reject(at, 'v1-ambiguous', 'v1 reads Experience refunds from features and heritage, not this source category');
      const refund = object(input.experienceRefund, at, ['dice', 'min']);
      const diceText = text(refund.dice, `${at}/dice`);
      result.rules.push({ id: 'experience-refund', trigger: { type: 'passive' }, steps: [{
        type: 'experienceRefund', dice: this.dice(diceText, `${at}/dice`), diceText,
        min: numeric(refund.min, `${at}/min`),
      }] });
    }

    if (input.resources !== undefined) {
      const definitions = array(input.resources, `${path}/resources`).map((value, i) => {
        const at = `${path}/resources/${i}`;
        const definition = object(value, at, ['id', 'label', 'initial', 'max', 'resetOn', 'longRestLoss',
          'group', 'groupMax', 'cardOnly', 'whileEffect', 'session', 'sessionReset', 'sessionHope', 'resetValue', 'minimumReset']);
        const id = identifier(definition.id, `${at}/id`);
        if (CORE.some(track => track === id.toLowerCase()))
          reject(`${at}/id`, 'v1-ambiguous', `Resource "${id}" collides with a core track`);
        if ([...this.resources].some(existing => existing.toLowerCase() === id.toLowerCase()))
          reject(`${at}/id`, 'v1-ambiguous', `Duplicate or case-ambiguous resource "${id}"`);
        this.resources.add(id);
        this.resourceLabels.set(id, text(definition.label, `${at}/label`));
        return { definition, id, at };
      });
      const steps: Step[] = definitions.map(({ definition, id, at }) => {
        const initial = this.amount(definition.initial, `${at}/initial`);
        // v1 keeps every custom resource in the character's one resources map, keyed by ID, so the declaration shares the
        // character pool of that ID (task N2): every other source that declares or references the ID reaches the same value.
        const step: Extract<Step, { type: 'resource' }> = { type: 'resource', id,
          label: text(definition.label, `${at}/label`), initial: nonnegative(initial), pool: id };
        if (definition.max !== undefined) {
          step.max = nonnegative(this.amount(definition.max, `${at}/max`));
          this.resourceMaxes.set(id, step.max);
          // v1 initializes through syncResources, which clamps to the declared cap.
          if (typeof step.initial === 'number' && typeof step.max === 'number') step.initial = Math.min(step.initial, step.max);
          else step.initial = formula(`min(${expression(step.initial)}, ${expression(step.max)})`);
        }
        this.resourceInitial.set(id, step.initial);
        this.resourceSteps.set(id, step);
        if (definition.resetOn !== undefined) {
          step.reset = { per: oneOf(definition.resetOn, ['rest', 'shortRest', 'longRest'], `${at}/resetOn`) };
          // Task RD3: v1 `applyRest` sets a resource to max(minimumReset ?? 0, resetValue ?? initial) (unclamped; the rest's resource
          // sync clamps it), which is the reset's `to` (floored at 0 by the runtime).
          if (definition.resetValue !== undefined || definition.minimumReset !== undefined) {
            const minimum = definition.minimumReset === undefined ? 0 : numeric(definition.minimumReset, `${at}/minimumReset`);
            const value = definition.resetValue === undefined ? this.resourceInitial.get(id)! : this.amount(definition.resetValue, `${at}/resetValue`);
            step.reset.to = nonnegative(value, minimum);
          }
        } else if (definition.resetValue !== undefined || definition.minimumReset !== undefined)
          reject(`${at}/${definition.resetValue !== undefined ? 'resetValue' : 'minimumReset'}`, 'v1-ambiguous',
            'v1 reads resetValue and minimumReset only for a resource with resetOn; add resetOn or remove them');
        // Task RD3: v1's host (new session only, never a scene end or a rest) clears every `session` resource to 0 (`sessionReset`:
        // sets it to that amount instead). A v2 resource has one reset, so a resource that is also reset by a rest cannot convert.
        if (definition.sessionReset !== undefined || definition.sessionHope !== undefined) {
          if (definition.session === undefined)
            reject(`${at}/${definition.sessionReset !== undefined ? 'sessionReset' : 'sessionHope'}`, 'v1-ambiguous',
              'v1 reads sessionReset and sessionHope only for a session resource; add session or remove them');
        }
        if (definition.session !== undefined && flag(definition.session, `${at}/session`)) {
          if (definition.resetOn !== undefined)
            reject(`${at}/session`, 'v1-ambiguous', 'v1 resets this resource at a rest and at a new session; a v2 resource has one reset period');
          step.reset = { per: 'session', to: definition.sessionReset === undefined ? 0 : nonnegative(this.amount(definition.sessionReset, `${at}/sessionReset`)) };
        } else if (definition.sessionReset !== undefined || definition.sessionHope !== undefined)
          reject(`${at}/session`, 'v1-ambiguous', 'v1 reads sessionReset and sessionHope only for a session resource; remove them');
        if (definition.longRestLoss !== undefined) {
          const loss = numeric(definition.longRestLoss, `${at}/longRestLoss`);
          if (loss < 0) reject(`${at}/longRestLoss`, 'v1-bounds', 'Long-rest loss cannot be negative');
          step.loss = loss;
        }
        if (definition.group !== undefined) step.group = text(definition.group, `${at}/group`);
        if (definition.groupMax !== undefined) step.groupMax = nonnegative(this.amount(definition.groupMax, `${at}/groupMax`));
        if (definition.cardOnly !== undefined) step.cardOnly = flag(definition.cardOnly, `${at}/cardOnly`);
        // Task G3a: v1 holds the resource at 0 while no effect of that name is active (syncResources, the host's normalize).
        if (definition.whileEffect !== undefined)
          step.while = formula(`hasEffect(${JSON.stringify(text(definition.whileEffect, `${at}/whileEffect`))})`);
        return step;
      });
      result.rules.push({ id: 'resources', trigger: { type: 'passive' }, steps });
      // Task RD3: v1's host converts a session resource's unspent value into Hope (capped by the Hope slots) before it clears the
      // resource at a new session: a `session.started` rule that the host runs before the resources' resets.
      for (const { definition, id, at } of definitions)
        if (definition.sessionHope !== undefined && flag(definition.sessionHope, `${at}/sessionHope`))
          result.rules.push({ id: `session-hope-${id}`, label: this.resourceLabels.get(id),
            trigger: { type: 'event', event: 'session.started' },
            steps: [{ type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: formula(`resources[${JSON.stringify(id)}]`) }] });
    }
    // v1's useConsumableUnit refills the portion pools of the item's `actions` (not its conditional actions) when it uses up a unit.
    if (this.category === 'consumables' && Array.isArray(input.actions))
      input.actions.forEach((action, i) => {
        if (!isObject(action) || action.portions === undefined) return;
        const id = this.portionPool(action.portions, `${path}/actions/${i}/portions`);
        this.portionPools.set(id, structuredClone(this.resourceInitial.get(id)!));
      });
    if (input.damage !== undefined || input.damageTypeChoice !== undefined) {
      const definition = input.damage === undefined ? {} : object(input.damage, `${path}/damage`,
        ['extraDice', 'dropLowest', 'maximumOnes', 'proficiencyOnly', 'onesAs', 'onesBonus', 'explode', 'label']);
      const step: Extract<Step, { type: 'damageRules' }> = { type: 'damageRules' };
      for (const key of ['extraDice', 'dropLowest'] as const) {
        if (input.damage !== undefined) {
          const amount = numeric(definition[key], `${path}/damage/${key}`);
          if (amount < 0) reject(`${path}/damage/${key}`, 'v1-bounds', `${key} cannot be negative`);
          step[key] = amount;
        }
      }
      if (definition.maximumOnes !== undefined) step.maximumOnes = flag(definition.maximumOnes, `${path}/damage/maximumOnes`);
      if (definition.proficiencyOnly !== undefined) step.proficiencyOnly = flag(definition.proficiencyOnly, `${path}/damage/proficiencyOnly`);
      if (definition.onesAs !== undefined) step.onesAs = numeric(definition.onesAs, `${path}/damage/onesAs`);
      if (definition.onesBonus !== undefined) step.onesBonus = numeric(definition.onesBonus, `${path}/damage/onesBonus`);
      if (definition.explode !== undefined) step.explode = oneOf(definition.explode, ['once', 'repeat'], `${path}/damage/explode`);
      if (definition.label !== undefined) step.label = text(definition.label, `${path}/damage/label`);
      if (input.damageTypeChoice !== undefined && flag(input.damageTypeChoice, `${path}/damageTypeChoice`))
        step.typeChoice = true;
      if (Object.keys(step).length > 1)
        result.rules.push({ id: 'damage-rules', trigger: { type: 'passive' }, steps: [step] });
    }
    if (input.alternateProfiles !== undefined) array(input.alternateProfiles, `${path}/alternateProfiles`).forEach((value, i) => {
      const at = `${path}/alternateProfiles/${i}`;
      const profile = object(value, at, ['label', 'trait', 'range', 'damage', 'damageType']);
      const damage = this.dice(profile.damage, `${at}/damage`);
      const step: Extract<Step, { type: 'weaponProfile' }> = {
        type: 'weaponProfile', label: text(profile.label, `${at}/label`),
        trait: oneOf(profile.trait, TRAITS, `${at}/trait`), range: text(profile.range, `${at}/range`), damage,
      };
      if (profile.damageType !== undefined) step.damageType = oneOf(profile.damageType, ['phys', 'magic'], `${at}/damageType`);
      result.rules.push({ id: `alternate-profile-${i + 1}`, trigger: { type: 'passive' }, steps: [step] });
    });
    if (input.requirement !== undefined) {
      const at = `${path}/requirement`;
      const requirement = object(input.requirement, at, ['trait', 'min', 'max']);
      const step: Extract<Step, { type: 'weaponRestriction' }> = { type: 'weaponRestriction',
        trait: oneOf(requirement.trait, TRAITS, `${at}/trait`) };
      if (requirement.min !== undefined) step.min = numeric(requirement.min, `${at}/min`);
      if (requirement.max !== undefined) step.max = numeric(requirement.max, `${at}/max`);
      if (step.min === undefined && step.max === undefined) reject(at, 'v1-shape', 'A weapon requirement needs min or max');
      if (step.min !== undefined && step.max !== undefined && step.min > step.max)
        reject(`${at}/max`, 'v1-bounds', 'Maximum cannot be below minimum');
      result.rules.push({ id: 'weapon-restriction', trigger: { type: 'passive' }, steps: [step] });
    }
    if (input.reloading !== undefined) {
      const at = `${path}/reloading`;
      const definition = object(input.reloading, at, ['dice', 'fail']);
      result.rules.push({ id: 'reloading', trigger: { type: 'passive' }, steps: [{
        type: 'reloading', dice: this.dice(definition.dice, `${at}/dice`),
        fail: numeric(definition.fail, `${at}/fail`),
      }] });
    }
    if (input.tokenLight !== undefined || input.tokenLightSettings !== undefined) {
      // Task G3f: the host's ActorEquipmentLights reads the step of an equipped weapon (`activeWeapons`).
      if (input.tokenLight === undefined)
        reject(`${path}/tokenLightSettings`, 'v1-ambiguous', 'v1 reads tokenLightSettings only with tokenLight; set tokenLight or remove the settings');
      const step: Extract<Step, { type: 'tokenLight' }> = { type: 'tokenLight', preset: oneOf(input.tokenLight, ['torch'], `${path}/tokenLight`) };
      if (input.tokenLightSettings !== undefined) {
        const at = `${path}/tokenLightSettings`;
        const settings = object(input.tokenLightSettings, at, ['rangeTiles', 'color', 'brightness', 'flicker', 'flickerSpeed', 'castsShadows', 'revealMode']);
        const bounded = (key: 'rangeTiles' | 'brightness' | 'flicker' | 'flickerSpeed', min: number, max: number) => {
          if (settings[key] === undefined) return;
          const value = numeric(settings[key], `${at}/${key}`);
          if (value < min || value > max) reject(`${at}/${key}`, 'v1-bounds', `${key} must be a number between ${min} and ${max}`);
          step[key] = value;
        };
        bounded('rangeTiles', 0.5, 1000);
        bounded('brightness', 0, 1);
        bounded('flicker', 0, 1);
        bounded('flickerSpeed', 0.05, 20);
        if (settings.color !== undefined) {
          const color = text(settings.color, `${at}/color`);
          if (!/^#[0-9a-fA-F]{6}$/.test(color)) reject(`${at}/color`, 'v1-bounds', 'color must use #RRGGBB');
          step.color = color;
        }
        if (settings.castsShadows !== undefined) step.castsShadows = flag(settings.castsShadows, `${at}/castsShadows`);
        if (settings.revealMode !== undefined)
          step.revealMode = oneOf(settings.revealMode, ['WHILE_LIT', 'PERSISTENT', 'NONE'], `${at}/revealMode`);
      }
      result.rules.push({ id: 'token-light', trigger: { type: 'passive' }, steps: [step] });
    }
    if (input.attach !== undefined) {
      const at = `${path}/attach`;
      const definition = object(input.attach, at, ['to', 'requires', 'trait', 'feature', 'automation']);
      const step: Extract<Step, { type: 'attach' }> = { type: 'attach', to: oneOf(definition.to, ['weapon', 'armor'], `${at}/to`) };
      if (definition.requires !== undefined) {
        const requires = object(definition.requires, `${at}/requires`, ['noFeature', 'range', 'nameIncludes', 'damageType']);
        step.requires = {};
        if (requires.noFeature !== undefined) step.requires.noFeature = flag(requires.noFeature, `${at}/requires/noFeature`);
        if (requires.range !== undefined) step.requires.range = text(requires.range, `${at}/requires/range`);
        if (requires.nameIncludes !== undefined)
          step.requires.nameIncludes = array(requires.nameIncludes, `${at}/requires/nameIncludes`)
            .map((item, i) => text(item, `${at}/requires/nameIncludes/${i}`));
        if (requires.damageType !== undefined)
          step.requires.damageType = oneOf(requires.damageType, ['phys', 'magic'], `${at}/requires/damageType`);
      }
      if (definition.trait !== undefined) step.trait = oneOf(definition.trait, TRAITS, `${at}/trait`);
      if (definition.feature !== undefined) {
        const feature = object(definition.feature, `${at}/feature`, ['name', 'text']);
        step.feature = { name: text(feature.name, `${at}/feature/name`),
          text: text(feature.text, `${at}/feature/text`, true) };
      }
      if (definition.automation !== undefined) {
        const converter = new SourceConverter();
        converter.attached = true;
        step.automation = converter.convert(definition.automation, `${at}/automation`);
      }
      result.rules.push({ id: 'attachment', trigger: { type: 'passive' }, steps: [step] });
    }
    if (input.uses !== undefined) {
      this.limit(input.uses, `${path}/uses`, 'source');
      this.sourceLimit = true;
    }
    // Task Z2 (v1 restReroll): a button on each die of a posted short-rest report, for every character holding the source while it
    // has a use left (v1's host spends it, rerolls the die and keeps the higher result): an optional rest.reported rule.
    if (input.restReroll !== undefined && flag(input.restReroll, `${path}/restReroll`))
      result.rules.push({ id: 'rest-reroll', label: 'Reroll downtime die', trigger: { type: 'event', event: 'rest.reported', activation: 'optional' },
        steps: [...input.uses !== undefined ? [{ type: 'use', counter: 'source' } as Step] : [], { type: 'rerollRestDie', keep: 'higher' }] });
    if (input.deathMove !== undefined) {
      const declaration = this.deathMoveDeclaration(input, `${path}/deathMove`);
      if (declaration) result.rules.push(declaration);
    }
    if (input.usesOverrides !== undefined) result.rules.push(usesOverrides(input.usesOverrides, `${path}/usesOverrides`));
    result.rules.push(...this.helpDeclarations(input, path));
    if (input.equipEffect !== undefined) result.rules.push(...this.equipEffect(input.equipEffect, `${path}/equipEffect`));
    if (input.channelBenefit !== undefined) result.rules.push(this.channelBenefit(input.channelBenefit, `${path}/channelBenefit`));
    for (const key of ['armorHalfEffect', 'armorFullHeldEffect', 'armorFullEffect'] as const)
      if (input[key] !== undefined) result.rules.push(...this.armorStateEffect(key, input[key], `${path}/${key}`));
    if (input.zeroHopeClearArmor !== undefined) result.rules.push(...this.zeroHopeClearArmor(input.zeroHopeClearArmor, `${path}/zeroHopeClearArmor`));
    if (input.overflowHope !== undefined) result.rules.push(...this.overflowHope(input.overflowHope, `${path}/overflowHope`));
    if (input.spellcastSuccessSteps !== undefined) result.rules.push(this.spellcastSuccess(input, path));
    if (input.automaticRestUse !== undefined || input.automaticRestUseOnAttempt !== undefined) {
      const rule = this.automaticRestUse(input, path);
      if (rule) {
        result.rules.push(rule);
        result.presentation = { ...result.presentation, spellcastCounter: 'source' };
      }
    }
    this.damageDuplicates(input, path);
    for (const key of ['modifiers', 'conditionalModifiers'] as const) {
      if (input[key] === undefined) continue;
      array(input[key], `${path}/${key}`).forEach((modifier, i) =>
        result.rules.push(this.modifier(modifier, `${path}/${key}/${i}`, `${key}-${i}`)));
    }
    if (input.creation !== undefined) result.rules.push(...this.creation(input.creation, `${path}/creation`));
    if (input.ignoreWeaponBurden !== undefined) result.rules.push(...this.ignoreWeaponBurden(input.ignoreWeaponBurden, `${path}/ignoreWeaponBurden`));
    if (input.stances !== undefined) {
      this.stances = this.stanceList(input.stances, `${path}/stances`);
      // v1 keeps the character's known stances in the sheet's knownStances list (task B: state.knownStances of the source that
      // declares the stances), which character creation and level-ups fill.
      result.rules.push({ id: 'stances', trigger: { type: 'passive' }, steps: [{ type: 'state', id: 'knownStances',
        valueType: { array: 'string', maxItems: 1000 }, initial: [] }] });
    }
    if (input.entity !== undefined) result.rules.push(...this.entity(input.entity, `${path}/entity`));
    if (input.companion !== undefined) result.rules.push(this.companion(input.companion, `${path}/companion`));
    if (input.companionTraining !== undefined) {
      // Task J2: extra companion training picks; v1 adds the number (0 adds nothing).
      const at = `${path}/companionTraining`;
      const count = numeric(input.companionTraining, at);
      if (!Number.isInteger(count) || count < 0 || count > 100) reject(at, 'v1-bounds', 'companionTraining must be a whole number from 0 to 100');
      if (count > 0) result.rules.push({ id: 'companion-training', trigger: { type: 'passive' }, steps: [{ type: 'companionTraining', count }] });
    }
    if (input.beastforms !== undefined) {
      const forms = this.beastforms(input.beastforms, `${path}/beastforms`);
      if (forms.length) result.rules.push({ id: 'beastforms', trigger: { type: 'passive' }, steps: forms });
    }
    if (input.beastformFree !== undefined) result.rules.push(this.beastformFree(input.beastformFree, `${path}/beastformFree`));
    if (input.unarmedWeapon !== undefined) result.rules.push(unarmedWeapon(input.unarmedWeapon, `${path}/unarmedWeapon`));
    if (input.criticalMelee !== undefined) result.rules.push(...criticalMelee(input.criticalMelee, `${path}/criticalMelee`));
    if (input.hopeReward !== undefined) result.rules.push(this.hopeReward(input.hopeReward, `${path}/hopeReward`));
    this.attackRoll = ['actions', 'conditionalActions'].some(key => Array.isArray(input[key]) && (input[key] as unknown[]).some(action =>
      isObject(action) && isObject(action.actionRoll) && action.actionRoll.attack === true));
    // v1 gives an attack action roll the feature weapon of the source's first damage action (view.ts actionButton), whose damage the
    // roll's chat Damage button opens again (task G2c: `requestRoll.weapon`).
    const damageAction = Array.isArray(input.actions) ? input.actions.find(action => isObject(action) && action.damage !== undefined) : undefined;
    this.attackDamage = this.attackRoll && isObject(damageAction) && typeof damageAction.id === 'string' ? `action-${damageAction.id}` : undefined;
    // v1 `advanceEffect` raises the number counter of a named effect. The counter is state owned by that effect, which only the
    // effect's own rules can write, so the trigger is converted inside the effect it names (task F3). An effect this source does
    // not define leaves the trigger unconverted.
    for (const key of ['rollTriggers', 'conditionalRollTriggers'] as const) {
      if (input[key] === undefined) continue;
      array(input[key], `${path}/${key}`).forEach((trigger, i) => {
        if (!isObject(trigger) || trigger.advanceEffect === undefined || trigger.advanceEffect === this.effectContext?.name) return;
        const at = `${path}/${key}/${i}`;
        const name = text(trigger.advanceEffect, `${at}/advanceEffect`);
        // v1 resolves the check first and returns before it advances anything.
        if (trigger.check !== undefined)
          reject(`${at}/check`, 'v1-ambiguous', 'v1 returns after a check before it advances the effect; remove check or advanceEffect');
        // The moved trigger runs in the effect, which cannot charge this source's use counter, and a counter of its own would
        // reset with every application of the effect, so a use limit is not converted.
        if (trigger.uses !== undefined)
          reject(`${at}/uses`, 'v1-effect-uses', 'v1 charges this source\x27s uses when a trigger advances an effect, which the effect cannot do; remove uses');
        if (trigger.usesSource !== false && input.uses !== undefined)
          reject(`${at}/usesSource`, 'v1-effect-uses', 'v1 charges the source\x27s uses when this trigger advances an effect, which the effect cannot do; set usesSource to false');
        this.advancing.set(name, [...this.advancing.get(name) ?? [], { trigger, path: at, consumed: false }]);
      });
    }
    // Task H1: v1 offers a `deathrunResult` trigger only on a roll of the run, so it is converted inside the run's effect, which
    // owns the option tag that marks those rolls.
    if (Array.isArray(input.rollTriggers)) input.rollTriggers.forEach((trigger, i) => {
      if (isObject(trigger) && trigger.deathrunResult !== undefined && flag(trigger.deathrunResult, `${path}/rollTriggers/${i}/deathrunResult`))
        this.runEnders.push({ trigger, path: `${path}/rollTriggers/${i}`, consumed: false });
    });
    this.actionsInput = Array.isArray(input.actions) ? input.actions : [];
    this.triggersInput = [...Array.isArray(input.rollTriggers) ? input.rollTriggers : [],
      ...Array.isArray(input.conditionalRollTriggers) ? input.conditionalRollTriggers : []];
    // Task K4: the shared downtime actions live in the effect the grant links to the party, not in the source.
    if (input.partyDowntime !== undefined) result.rules.push(...this.partyDowntime(input, path));
    for (const key of ['actions', 'conditionalActions', 'rollOptions', 'conditionalRollOptions', 'rollTriggers', 'conditionalRollTriggers'] as const) {
      if (input[key] === undefined || key === 'actions' && input.partyDowntime !== undefined) continue;
      const kind = key.endsWith('Actions') || key === 'actions' ? 'action'
        : key.endsWith('Options') ? 'option' : 'trigger';
      array(input[key], `${path}/${key}`).forEach((action, i) => {
        if (kind === 'trigger' && isObject(action) && action.advanceEffect !== undefined && action.advanceEffect !== this.effectContext?.name) return;
        if (this.runEnders.some(entry => entry.trigger === action)) return;
        // Task Z4: v1's `incomingDamage` selector is not a roll; it offers the action of the same ID on an ally's damage report.
        if (kind === 'trigger' && isObject(action) && action.on === 'incomingDamage') {
          this.allyDamageReaction(action, `${path}/${key}/${i}`, input, result.rules);
          return;
        }
        // Task I6: an ancestry choice is a sheet action and, with downtime timing, a downtime move of its own.
        if (kind === 'action' && isObject(action) && action.ancestryChoice !== undefined) {
          result.rules.push(...this.ancestryChoiceAction(action, `${path}/${key}/${i}`));
          return;
        }
        // Task Z4: v1 `castTokens` (Unleash Chaos) records the spent tokens on the cast roll itself.
        if (kind === 'action' && isObject(action) && action.castTokens !== undefined) {
          result.rules.push(this.castTokens(action, `${path}/${key}/${i}`));
          return;
        }
        if (kind === 'trigger' && isObject(action) && action.spentTokenDamage !== undefined) {
          result.rules.push(this.spentTokenDamage(action, `${path}/${key}/${i}`));
          return;
        }
        result.rules.push(this.action(action, `${path}/${key}/${i}`, kind));
        if (kind === 'option' && isObject(action) && action.effect !== undefined) {
          const applied = [...result.rules[result.rules.length - 1].steps].reverse().find(step => step.type === 'applyEffect');
          if (applied?.type !== 'applyEffect') throw new Error('Option effect was not converted');
          result.rules.push(this.action(this.activeVariant(action), `${path}/${key}/${i}`, kind, { name: applied.effect.name }));
        }
      });
    }
    if (input.actionBenefits !== undefined) this.actionBenefits(input.actionBenefits, `${path}/actionBenefits`);
    if (input.rest !== undefined) result.rules.push(...this.rest(input.rest, `${path}/rest`));
    result.rules.push(...this.mitigations(input, path));
    if (input.unarmoredBase !== undefined) result.rules.push(this.unarmoredBase(input.unarmoredBase, `${path}/unarmoredBase`));
    if (input.conditionalDamageRewards !== undefined)
      result.rules.push(...this.damageRewards(input.conditionalDamageRewards, `${path}/conditionalDamageRewards`));
    result.rules.push(...this.extraRules);
    for (const [name, list] of this.advancing) for (const entry of list) if (!entry.consumed)
      reject(`${entry.path}/advanceEffect`, 'v1-reference', `Effect "${name}" with a counter is not defined by an action of this automation; v1 advances the counter of an effect of any source, which needs an explicit binding`);
    for (const entry of this.runEnders) if (!entry.consumed)
      reject(`${entry.path}/deathrunResult`, 'v1-reference', 'No Deathrun effect of this automation is named by endEffect; v1 offers the trigger only on that run\'s damage rolls');
    if (Array.isArray(input.actions) && input.actions.some(action => isObject(action)
        && isObject(action.actionRoll) && action.actionRoll.trait === 'spellcast'))
      result.presentation = { ...result.presentation, hideProseControls: true };
    // Task Z1: the applying character's pools an effect spends are bound with `actor: "source"`.
    const sourcePools = this.effectContext?.sourcePools ?? {};
    if (this.bindings.size) result.rules.unshift({ id: 'pool-bindings', trigger: { type: 'passive' },
      steps: [...this.bindings].map(([id, access]): Step => Object.hasOwn(sourcePools, id)
        ? { type: 'bindPool', id, pool: id, access: 'write', actor: 'source', label: sourcePools[id] }
        : { type: 'bindPool', id, pool: id, access }) });
    if (this.counters.length) result.rules.unshift({ id: 'limits', trigger: { type: 'passive' }, steps: this.counters });
    return result;
  }

  /**
   * Task J2: v1 `Automation.companion` (CompanionRules) becomes a `companion` declaration the code-owned companion lifecycle reads
   * (companion.ts). v1 gave three options their behaviour by ID; the v2 option names it: `light-in-the-dark` gives one Hope slot
   * whatever its `value` (`stat: "hope", value: 1`), `armored` lets an owner Armor Slot replace companion Stress (`armored`) and
   * `bonded` is the last-HP rescue (`rescue`). v1 ignores `stat: "hope"` on any other option and applies `stat` beside Light in the
   * Dark's Hope slot, which no single v2 option expresses, so both reject. A `stress` stat defaults to 1 and an `evasion` stat to
   * 0, as v1 reads them. Each option's automation converts as its own source (kind `training`, category classes).
   */
  private companion(value: unknown, path: string): Rule {
    const input = object(value, path, ['evasion', 'stress', 'maxStress', 'damage', 'range', 'dice', 'ranges', 'options']);
    const whole = (key: 'evasion' | 'stress' | 'maxStress') => {
      const n = numeric(input[key], `${path}/${key}`);
      if (!Number.isInteger(n) || n < 0 || n > 100) reject(`${path}/${key}`, 'v1-bounds', `${key} must be a whole number from 0 to 100`);
      return n;
    };
    const label = (item: unknown, at: string) => {
      const out = text(item, at);
      if (out.length > 240) reject(at, 'v1-bounds', 'Companion dice, ranges and names are at most 240 characters');
      return out;
    };
    const ladder = (key: 'dice' | 'ranges') => {
      const items = array(input[key], `${path}/${key}`).map((item, i) => label(item, `${path}/${key}/${i}`));
      if (!items.length || items.length > 32) reject(`${path}/${key}`, 'v1-bounds', `${key} needs 1-32 steps`);
      items.forEach((item, i) => {
        if (items.indexOf(item) !== i) reject(`${path}/${key}/${i}`, 'v1-ambiguous', `"${item}" is listed twice; v1 steps up from its first position only`);
      });
      return items;
    };
    const step: Extract<Step, { type: 'companion' }> = { type: 'companion', evasion: whole('evasion'), stress: whole('stress'),
      maxStress: whole('maxStress'), damage: label(input.damage, `${path}/damage`), range: label(input.range, `${path}/range`),
      dice: ladder('dice'), ranges: ladder('ranges'), options: [] };
    const options = array(input.options, `${path}/options`);
    if (options.length > 64) reject(`${path}/options`, 'v1-bounds', 'A companion has at most 64 training options');
    const ids = new Set<string>();
    options.forEach((value, i) => {
      const at = `${path}/options/${i}`;
      const option = object(value, at, ['id', 'name', 'text', 'max', 'choose', 'stat', 'value', 'automation']);
      const id = identifier(option.id, `${at}/id`);
      if (ids.has(id)) reject(`${at}/id`, 'v1-ambiguous', `Companion option "${id}" is listed twice; v1 trains only the first`);
      ids.add(id);
      const max = numeric(option.max, `${at}/max`);
      if (!Number.isInteger(max) || max < 1 || max > 100) reject(`${at}/max`, 'v1-bounds', 'max must be a whole number from 1 to 100');
      const out: Extract<Step, { type: 'companion' }>['options'][number] = { id, name: label(option.name, `${at}/name`),
        text: text(option.text, `${at}/text`, true), max };
      if (option.choose !== undefined) out.choose = oneOf(option.choose, ['experience', 'attack'], `${at}/choose`);
      const stat = option.stat === undefined ? undefined : oneOf(option.stat, ['hope', 'stress', 'evasion'], `${at}/stat`);
      let amount: number | undefined;
      if (option.value !== undefined) {
        amount = numeric(option.value, `${at}/value`);
        if (!Number.isInteger(amount) || amount < -100 || amount > 100) reject(`${at}/value`, 'v1-bounds', 'value must be a whole number from -100 to 100');
      }
      if (id === 'light-in-the-dark') {
        if (stat !== undefined && stat !== 'hope')
          reject(`${at}/stat`, 'v1-ambiguous', 'v1 gives this option a Hope slot by its ID beside its stat; one v2 option has one stat');
        if (amount !== undefined && amount !== 1)
          reject(`${at}/value`, 'v1-ambiguous', 'v1 gives this option one Hope slot whatever its value; set value 1');
        out.stat = 'hope';
        out.value = 1;
      } else if (stat === 'hope') {
        reject(`${at}/stat`, 'v1-ambiguous', 'v1 ignores a Hope stat on any option but light-in-the-dark; remove it');
      } else if (stat !== undefined) {
        out.stat = stat;
        out.value = amount ?? (stat === 'stress' ? 1 : 0);
      } else if (amount !== undefined) reject(`${at}/value`, 'v1-ambiguous', 'v1 reads value only with a stat; remove it');
      if (id === 'armored') out.armored = true;
      if (id === 'bonded') out.rescue = true;
      if (option.automation !== undefined) out.automation = new SourceConverter('classes').convert(option.automation, `${at}/automation`);
      step.options.push(out);
    });
    return { id: 'companion', trigger: { type: 'passive' }, steps: [step] };
  }

  /**
   * Task J0: v1 `Automation.entity {resource, name, steps?}` names the Entities a circle resource holds; the card unlocks the circle
   * for a `summon` action of any source (v1 `summonCircles`), and `steps` run once per circle a summon adds to. The source counts
   * its entities in that resource (`entityPool`, a write binding of the character pool, as v1's summon sets the resource) and its
   * steps become an `entities.summoned` rule of this source.
   */
  private entity(value: unknown, path: string): Rule[] {
    const entity = object(value, path, ['resource', 'name', 'steps']);
    const ref = this.resource(entity.resource, `${path}/resource`, true);
    if (!('resource' in ref)) reject(`${path}/resource`, 'v1-resource', 'An Entity circle is a custom resource, not a core track');
    const name = text(entity.name, `${path}/name`);
    if (name.length > 240) reject(`${path}/name`, 'v1-bounds', 'Entity names are at most 240 characters');
    const rules: Rule[] = [{ id: 'entity', trigger: { type: 'passive' }, steps: [{ type: 'entityPool', resource: ref.resource, name }] }];
    if (entity.steps !== undefined) {
      const steps = this.steps(entity.steps, `${path}/steps`);
      if (steps.length) rules.push({ id: 'entity-summoned', trigger: { type: 'event', event: 'entities.summoned' }, steps });
    }
    return rules;
  }

  private amount(value: unknown, path: string, report = false, selectedAmount = false): NumberValue {
    if (typeof value === 'number') return numeric(value, path);
    const input = text(value, path).trim();
    if (/^[+-]?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][+-]?\d+)?$/.test(input)) return numeric(Number(input), path);
    const match = /^([+-]?)@([\w-]+)$/.exec(input);
    if (!match) reject(path, 'v1-expression', 'Expected a number or a supported single @value; v1 does not evaluate arithmetic expressions here');
    const key = match[2].toLowerCase();
    if (key === 'amount' && selectedAmount) return formula('results.amount');
    const values: Record<string, string> = {
      level: 'actor.level', tier: 'actor.tier', fear: 'gm.fear', hope: 'actor.tracks.hope.current',
      proficiency: 'actor.base.proficiency', spellcast: 'actor.base.spellcast',
      total_proficiency: 'actor.stats.proficiency', total_spellcast: 'actor.stats.spellcast',
      armor_available: 'actor.tracks.armor.available', armor_score: 'actor.stats.armorScore',
    };
    let expr: string;
    const trait = TRAITS.find(trait => trait.toLowerCase() === key.replace(/^total_/, ''));
    if (key === 'cardlevel' && this.effectContext?.cardLevel) expr = 'params.bonus';
    else if (key === 'stored' && this.effectContext?.stored) expr = 'params.stored';
    else if (Object.hasOwn(values, key)) expr = values[key];
    else if (trait) expr = `actor.${key.startsWith('total_') || report && input === `@${trait}` ? 'stats' : 'base'}.traits.${trait}`;
    else if (key.startsWith('cards_') && key.length > 6) expr = `cardCount(${JSON.stringify(key.slice(6))})`;
    else {
      let id = [...this.resources].find(id => id === match[2])
        ?? [...this.resources].find(id => id.toLowerCase() === key);
      // v1 reads any other @value from the character's resources map (task N2: an external `@value` binding, read-only).
      if (!id) {
        id = match[2];
        if (CORE.some(track => track === key) || ['scars', 'permanenthp', 'gold'].includes(key))
          reject(path, 'v1-ambiguous', `v1 reads "@${id}" from the custom resources map, not the core track of that name; use an explicit core track value`);
        this.bind(id, path, false);
      }
      expr = `resources[${JSON.stringify(id)}]`;
    }
    return formula(match[1] === '-' ? `-(${expr})` : expr);
  }

  /**
   * A v1 resource reference. Core tracks map to `{track}`. Every other ID names a character-level pool (v1 keeps all custom
   * resources in the sheet's one `resources` map, keyed by ID): the source's own declarations share it (`resource {pool}`), and
   * an ID it does not declare is bound with `bindPool` (task N2), read-only unless `write` (a cost, a change). `scars`,
   * `permanentHp` and `gold` are core tracks only where v1 reads them as such (`ownerless`): steps (scars, permanent HP) and
   * costs (gold); elsewhere v1 reads them from the `resources` map like any other ID.
   */
  private resource(value: unknown, path: string, write = false, ownerless: readonly string[] = []): ResourceRef {
    const id = text(value, path);
    for (const track of CORE) if (id === track) return { track };
    for (const track of ['scars', 'permanentHp', 'gold'] as const) if (id === track && ownerless.includes(id)) return { track };
    if (!this.resources.has(id)) this.bind(id, path, write);
    return { resource: id };
  }

  /** Records a pool binding of an ID this source does not declare; `write` upgrades it to write access. */
  private bind(id: string, path: string, write: boolean): void {
    identifier(id, path);
    if ([...this.resources, ...this.bindings.keys()].some(other => other !== id && other.toLowerCase() === id.toLowerCase()))
      reject(path, 'v1-ambiguous', `Resource "${id}" differs only in case from another resource of this source; v1 reads them inconsistently`);
    if (write || !this.bindings.has(id)) this.bindings.set(id, write || this.bindings.get(id) === 'write' ? 'write' : 'read');
  }

  private customResource(value: unknown, path: string): string {
    const ref = this.resource(value, path);
    if (!('resource' in ref)) reject(path, 'v1-resource', 'This v1 field reads a custom pool, not a core track');
    return ref.resource;
  }

  private dice(value: unknown, path: string, option = false): Dice {
    const input = text(value, path).trim();
    if (input === '@die' && this.effectContext?.die)
      return { count: formula('params.dieCount'), sides: formula('params.dieSides'), bonus: formula('params.dieBonus') };
    const match = /^(\d*|@tier|@fear)d(\d+)([+-]\d+)?$/i.exec(input);
    if (!match || match[1].startsWith('@') && (!option || !['@tier', '@fear'].includes(match[1])))
      reject(path, 'v1-dice', 'Supported dice are a single NdS pool with an optional integer bonus; roll options also support @tier/@fear counts');
    const count = match[1].startsWith('@') ? nonnegative(this.amount(match[1], path)) : Number(match[1] || 1);
    const sides = Number(match[2]);
    if (sides < 2 || sides > 1000 || typeof count === 'number' && (count < 0 || count > 1000))
      reject(path, 'v1-dice', 'Dice require 0-1000 dice and 2-1000 sides');
    return { count, sides, ...(match[3] ? { bonus: Number(match[3]) } : {}) };
  }

  private scaledDice(input: LegacyObject, path: string, option = true): Dice | undefined {
    if (input.dice === undefined) {
      if (input.diceByLevel !== undefined) reject(`${path}/dice`, 'v1-ambiguous', 'Level-scaled dice require an explicit fallback');
      return undefined;
    }
    const base = this.dice(input.dice, `${path}/dice`, option);
    if (input.diceByLevel === undefined) return base;
    const levels = object(input.diceByLevel, `${path}/diceByLevel`);
    const entries = Object.entries(levels).map(([key, value]) => {
      if (!/^(?:[1-9]|10)$/.test(key)) reject(pointer(`${path}/diceByLevel`, key), 'v1-level', 'Expected a level threshold from 1 to 10');
      return { level: Number(key), dice: this.dice(value, pointer(`${path}/diceByLevel`, key), option) };
    }).sort((a, b) => a.level - b.level);
    const result = { ...base };
    for (const entry of entries) for (const key of ['count', 'sides', 'bonus'] as const) {
      const before = result[key] ?? 0;
      const next = entry.dice[key] ?? 0;
      if (expression(before) !== expression(next))
        result[key] = formula(`actor.level >= ${entry.level} ? (${expression(next)}) : (${expression(before)})`);
    }
    return result;
  }

  /**
   * Task M3b: the dice of a v1 roll modifier or roll option. A leading minus (`-1d6`, `-d6`) subtracts the dice from the roll, as
   * v1's `signedDice` writes them (a bonus keeps its own sign: `-1d6+2`). v1 reads the sign of each replacement pool on its own,
   * so subtracted dice beside level-, feature- or condition-scaled dice or die sizes are refused.
   */
  private rollDice(input: LegacyObject, path: string, option: boolean): RollModifierDice | undefined {
    const text = typeof input.dice === 'string' ? input.dice.trim() : undefined;
    if (!text?.startsWith('-')) return this.scaledDice(input, path, option);
    for (const field of ['diceByLevel', 'diceByFeature', 'diceConditions', 'dieSizes'])
      if (input[field] !== undefined)
        reject(pointer(path, field), 'v1-unsupported', `Subtracted dice (${text}) cannot be combined with ${field}; v1 signs each replacement pool on its own`);
    return { ...this.scaledDice({ ...input, dice: text.slice(1) }, path, option)!, subtract: true };
  }

  private available(resource: string, path: string): NumberValue {
    if (resource === 'hope') return formula('actor.tracks.hope.current');
    if (resource === 'stress') return formula('actor.tracks.stress.max - actor.tracks.stress.marked');
    if (resource === 'armor') return formula('actor.tracks.armor.available');
    if (resource === 'hp') return formula('actor.tracks.hp.max - actor.tracks.hp.marked');
    // v1's amountAvailable reads gold as the character's whole coins (task N2: the gold core track).
    if (resource === 'gold') return formula('floor(actor.tracks.gold.current)');
    const id = this.customResource(resource, path);
    return formula(`resources[${JSON.stringify(id)}]`);
  }

  private quantityAvailable(resource: string, path: string): NumberValue {
    if (resource === 'hope') return formula('actor.tracks.hope.current');
    if (resource === 'stress') return formula('actor.tracks.stress.max - actor.tracks.stress.marked');
    if (resource === 'gold') return formula('floor(actor.tracks.gold.current)');
    const id = this.customResource(resource, path);
    return formula(`resources[${JSON.stringify(id)}]`);
  }

  private quantityDice(dice: Dice, quantity: string): Dice {
    return { ...dice, count: formula(`(${expression(dice.count)}) * results.${quantity}`) };
  }

  private conditionalDice(before: Dice, after: Dice, condition: string): Dice {
    const result = { ...before };
    for (const key of ['count', 'sides', 'bonus'] as const) {
      const oldValue = before[key] ?? 0;
      const newValue = after[key] ?? 0;
      if (expression(oldValue) !== expression(newValue))
        result[key] = formula(`${condition} ? (${expression(newValue)}) : (${expression(oldValue)})`);
    }
    return result;
  }

  private optionDice(input: LegacyObject, path: string): RollModifierDice | undefined {
    let dice = this.rollDice(input, path, true);
    if (!dice && input.diceByFeature === undefined && input.diceConditions === undefined) return undefined;
    dice ??= { count: 0, sides: 6 };
    if (input.diceByFeature !== undefined) {
      const features = object(input.diceByFeature, `${path}/diceByFeature`);
      for (const [feature, value] of Object.entries(features)) {
        const next = this.dice(value, pointer(`${path}/diceByFeature`, feature), true);
        dice = this.conditionalDice(dice, next, `hasFeature(${JSON.stringify(feature)})`);
      }
    }
    if (input.diceConditions !== undefined) array(input.diceConditions, `${path}/diceConditions`).forEach((value, i) => {
      const at = `${path}/diceConditions/${i}`;
      const condition = object(value, at, ['markedHp', 'feature', 'unmarkedHp', 'stressFull', 'dice', 'dieSize']);
      const sheetFields = Object.fromEntries(['markedHp', 'feature', 'unmarkedHp', 'stressFull']
        .filter(key => condition[key] !== undefined).map(key => [key, condition[key]]));
      const conditions = this.sheetCondition(sheetFields, at);
      const when = conditions.length ? conditions.map(item => `(${item})`).join(' && ') : 'true';
      let next = dice!;
      if (condition.dice !== undefined) next = this.dice(condition.dice, `${at}/dice`, true);
      if (condition.dieSize !== undefined) {
        const size = numeric(condition.dieSize, `${at}/dieSize`);
        if (size < 2 || size > 1000) reject(`${at}/dieSize`, 'v1-bounds', 'dieSize must be from 2 to 1000');
        next = { ...next, sides: size };
      }
      dice = this.conditionalDice(dice!, next, when);
    });
    return dice;
  }

  /**
   * Inherited ActionDef fields on roll options and chat roll triggers. v1 reads `chatOnly` and `confirm` only on sheet
   * action buttons, and `selectAmount`, `actionRoll`, `resourceRoll` and `sendRoll` only when a sheet action is used, so
   * they do nothing here. The one thing v1 does read from them is `actionBlocker`, which shows the row disabled with a
   * message: a resource below the amount minimum, a missing Spellcast trait (`actionRoll`, or a `sendRoll` that counts
   * Spellcast dice), and rest or downtime `timing`. Those become leading `require` steps, the row's availability checks
   * (surfaces `ruleBlocker`), in v1's order, and a failing one shows the row disabled with its message.
   */
  private rollRowBlockers(input: LegacyObject, path: string): Gate[] {
    const blockers: Gate[] = [];
    if (input.chatOnly !== undefined) flag(input.chatOnly, `${path}/chatOnly`);
    // v1 reads hopeDice only in the sheet action button, so it is a documented no-op on roll options and triggers.
    if (input.hopeDice !== undefined) {
      const spec = object(input.hopeDice, `${path}/hopeDice`, ['sides', 'type']);
      const sides = numeric(spec.sides, `${path}/hopeDice/sides`);
      if (!Number.isInteger(sides) || sides < 2 || sides > 1000) reject(`${path}/hopeDice/sides`, 'v1-dice', 'Dice require 2-1000 sides');
      oneOf(spec.type, ['magic', 'physical'], `${path}/hopeDice/type`);
    }
    // v1's actionBlocker reads the same fields of roll options and roll triggers; neither confirms (only sheet actions do).
    {
      if (input.confirm !== undefined) text(input.confirm, `${path}/confirm`, true);
      // v1 checks `selectAmount.resource` (else the resourceRoll resource) against `selectAmount.min` (default 1).
      let amount: { resource: string; min: number; path: string } | undefined;
      if (input.selectAmount !== undefined) {
        const at = `${path}/selectAmount`;
        const selection = object(input.selectAmount, at, ['resource', 'label', 'min', 'store', 'base', 'addToRoll', 'heal']);
        const resource = text(selection.resource, `${at}/resource`);
        text(selection.label, `${at}/label`, true);
        amount = { resource, min: selection.min === undefined ? 1 : numeric(selection.min, `${at}/min`), path: `${at}/resource` };
      }
      // A trigger's resourceRoll also runs on v1's host (task G2c, `hostResourceRoll`); its blocker is the same.
      if (input.resourceRoll !== undefined) {
        const at = `${path}/resourceRoll`;
        const spec = object(input.resourceRoll, at, ['resource', 'sides', 'bonusPerDie', 'type']);
        const resource = oneOf(spec.resource, ['hope', 'stress', 'gold'], `${at}/resource`);
        const sides = numeric(spec.sides, `${at}/sides`);
        if (!Number.isInteger(sides) || sides < 2 || sides > 1000) reject(`${at}/sides`, 'v1-dice', 'Dice require 2-1000 sides');
        if (spec.bonusPerDie !== undefined) numeric(spec.bonusPerDie, `${at}/bonusPerDie`);
        if (spec.type !== undefined) oneOf(spec.type, ['magic', 'physical'], `${at}/type`);
        amount ??= { resource, min: 1, path: `${at}/resource` };
      }
      if (amount && amount.min > 0)
        blockers.push({ rank: 10, step: { type: 'require', when: formula(`(${expression(this.available(amount.resource, amount.path))}) >= ${amount.min}`),
          unavailable: this.notEnough(amount.resource) } });
      if (input.actionRoll !== undefined) {
        const at = `${path}/actionRoll`;
        const spec = object(input.actionRoll, at, ['trait', 'attack', 'reaction', 'difficulty']);
        const spellcast = spec.trait !== undefined && oneOf(spec.trait, ROLL_TRAITS, `${at}/trait`) === 'spellcast';
        for (const key of ['attack', 'reaction'] as const) if (spec[key] !== undefined) flag(spec[key], `${at}/${key}`);
        if (spec.difficulty !== undefined) numeric(spec.difficulty, `${at}/difficulty`);
        if (spellcast) blockers.push({ rank: 70, step: { type: 'require', when: formula('actor.hasSpellcast'), unavailable: 'No Spellcast trait is available' } });
      }
      if (input.sendRoll !== undefined) {
        // v1 never sends a roll option's sendRoll (the host reads sendRoll only from actions and roll triggers), but its blocker
        // still asks for a positive Spellcast trait when the dice count @spellcast.
        // Nothing sends it, so any dice text v1 accepts is accepted here; only the @spellcast blocker is read.
        const at = `${path}/sendRoll`;
        const roll = object(input.sendRoll, at, ['dice', 'base', 'label']);
        const dice = text(roll.dice, `${at}/dice`);
        text(roll.label, `${at}/label`);
        if (roll.base !== undefined) oneOf(roll.base, ['evasion'], `${at}/base`);
        if (dice.includes('@spellcast'))
          blockers.push({ rank: 80, step: { type: 'require', when: formula('actor.base.spellcast >= 1'), unavailable: 'Requires a positive Spellcast trait to roll dice' } });
      }
    }
    // v1's actionBlocker exempts `ancestryChoice` from the rest/downtime block, but roll options and triggers do not accept
    // that field (it is rejected as unsupported), so that exemption can never apply here.
    if (input.timing !== undefined && oneOf(input.timing, ['action', 'downtime', 'rest'], `${path}/timing`) !== 'action')
      blockers.push({ rank: 90, step: { type: 'require', when: false, unavailable: 'Choose this move in the rest dialog' } });
    // Task J2: v1's actionBlocker checks the companion after the Hope minimum (rank 40), before the Druid aura (45).
    if (input.requiresCompanion !== undefined && flag(input.requiresCompanion, `${path}/requiresCompanion`))
      blockers.push({ rank: 44, step: { type: 'require', when: formula('companionAvailable()'), unavailable: 'Your companion is unavailable' } });
    return blockers;
  }

  /**
   * v1 `traitChoices` (the option adds the chosen trait's total, default the highest) and `chooseTrait` (the option replaces the
   * trait of a weapon attack with the chosen one, default the highest of all six). Both show a select of the allowed traits with
   * their totals; the selection is an inline `choose` step whose default is the highest total, the first allowed trait winning ties.
   * `total` (traitChoices only) is the chosen trait's total as a formula; chooseTrait adds nothing of its own.
   */
  private traitSelector(input: LegacyObject, path: string, rule: Rule, gates: string[]): { total?: string } | undefined {
    const replacing = input.chooseTrait !== undefined && flag(input.chooseTrait, `${path}/chooseTrait`);
    if (input.traitChoices === undefined && !replacing) return undefined;
    if (input.traitChoices !== undefined && replacing)
      reject(`${path}/chooseTrait`, 'v1-ambiguous', 'v1 offers one trait selector per option; remove traitChoices or chooseTrait');
    const names: readonly (typeof TRAITS)[number][] = input.traitChoices === undefined ? TRAITS
      : array(input.traitChoices, `${path}/traitChoices`).map((name, i) => oneOf(name, TRAITS, `${path}/traitChoices/${i}`));
    if (!names.length || new Set(names).size !== names.length)
      reject(`${path}/traitChoices`, 'v1-choice', 'Trait choices must name 1-6 distinct traits');
    if (input.traitChoices !== undefined) for (const field of ['resourceMultiplier', 'effectValue'])
      if (input[field] !== undefined)
        reject(pointer(path, field), 'v1-ambiguous', `v1 takes the value of ${field} and ignores the chosen trait; remove one of them`);
    const total = (name: string) => `actor.stats.traits.${name}`;
    // Winner of the highest total: a trait beats every earlier one strictly and every later one by at least a tie.
    const highest = names.slice(0, -1).reduceRight((otherwise, name, i) =>
      `(${names.map((other, j) => j === i ? undefined : `${total(name)} ${j < i ? '>' : '>='} ${total(other)}`).filter(Boolean).join(' && ')}) ? ${JSON.stringify(name)} : (${otherwise})`,
      JSON.stringify(names[names.length - 1]));
    const label = replacing ? 'Weapon trait' : 'Damage bonus trait';
    rule.steps.push({ type: 'choose', prompt: label, as: 'trait', min: 1, max: 1,
      options: names.map(name => ({ id: name, label: name, detail: formula(total(name)) })),
      inline: { default: formula(highest), ariaLabel: label } });
    const selected = `coalesce(first(results.trait), ${JSON.stringify(names[0])})`;
    const chosen = names.slice(0, -1).reduceRight((otherwise, name) =>
      `${selected} == ${JSON.stringify(name)} ? ${total(name)} : (${otherwise})`, total(names[names.length - 1]));
    if (replacing) {
      // v1 offers the option only on a weapon attack and swaps the roll's trait; its labels and totals are the roll owner's.
      gates.push('event.roll.weapon && contains(event.roll.tags, "attack")');
      rule.steps.push({ type: 'rollTrait', trait: formula(selected) });
    }
    return replacing ? {} : { total: chosen };
  }

  private table(value: unknown, path: string, actionSteps: Step[], selectedAmount: boolean): Extract<Step, { type: 'table' }> {
    const input = object(value, path, ['dice', 'outcomes']);
    const dice = this.dice(input.dice, `${path}/dice`);
    if (typeof dice.count !== 'number' || typeof dice.sides !== 'number' || typeof dice.bonus === 'object')
      reject(`${path}/dice`, 'v1-dice', 'Action tables require a fixed dice count, sides and bonus');
    const minTotal = dice.count + (dice.bonus ?? 0);
    const maxTotal = dice.count * dice.sides + (dice.bonus ?? 0);
    const outcomes = array(input.outcomes, `${path}/outcomes`).map((value, i) => {
      const at = `${path}/outcomes/${i}`;
      const outcome = object(value, at, ['min', 'max', 'text', 'steps']);
      const min = numeric(outcome.min, `${at}/min`);
      const max = outcome.max === undefined ? min : numeric(outcome.max, `${at}/max`);
      if (!Number.isInteger(min) || !Number.isInteger(max) || max < min)
        reject(at, 'v1-bounds', 'Table outcomes need integer ranges with max at least min');
      return { min, max, text: text(outcome.text, `${at}/text`),
        steps: [...actionSteps, ...(outcome.steps === undefined ? [] : this.steps(outcome.steps, `${at}/steps`, selectedAmount))] };
    }).sort((a, b) => a.min - b.min);
    if (!outcomes.length) reject(`${path}/outcomes`, 'v1-shape', 'An action table needs at least one outcome');
    let next = minTotal;
    for (const outcome of outcomes) {
      if (outcome.max < next) continue;
      if (outcome.min > next) break;
      next = outcome.max + 1;
      if (next > maxTotal) break;
    }
    if (next <= maxTotal)
      reject(`${path}/outcomes`, 'v1-table', `Outcomes must cover every possible total from ${minTotal} to ${maxTotal}`);
    return { type: 'table', dice, outcomes };
  }

  private limit(value: unknown, path: string, id: string): void {
    const input = object(value, path, ['max', 'per']);
    const max = numeric(input.max, `${path}/max`);
    if (!Number.isInteger(max) || max < 1 || max > 1000) reject(`${path}/max`, 'v1-bounds', 'Use limits must be integers from 1 to 1000');
    this.counters.push({ type: 'counter', id, max, per: oneOf(input.per, WINDOWS, `${path}/per`) });
  }

  /**
   * Task L1: v1 `mitigation` and `conditionalMitigation` (one list in v1's damage dialog, mitigation first) become one
   * `damage.before` rule per option, `mitigation-<id>` (the ID of the option's own use counter too, as the state migration
   * names it). The damage resolution stays code-owned (damage.ts): it reads the rule's steps as declarations in v1's stages.
   * See "Incoming damage and mitigation (L1)" in docs/AUTOMATION_V2_SCHEMA.md.
   */
  private mitigations(input: LegacyObject, path: string): Rule[] {
    const rules: Rule[] = [];
    const ids = new Set<string>();
    for (const key of ['mitigation', 'conditionalMitigation'] as const) {
      if (input[key] === undefined) continue;
      // v1 merges an attachment's automation into its gear, whose damage dialog then offers the option under the gear's name; task
      // Z4: a v2 attachment's rules merge into its gear's v2 automation the same way (attachments.ts), so its damage.before rules do.
      array(input[key], `${path}/${key}`).forEach((value, i) => {
        const at = `${path}/${key}/${i}`;
        // Task L2a: an option's effects apply on the damaged character's own sheet, as v1's addEffect (not a host-run action's stacking).
        const hostRun = this.hostRun, sweep = this.sweep;
        this.hostRun = false; this.sweep = false;
        const rule = this.mitigation(value, at, input);
        this.hostRun = hostRun; this.sweep = sweep;
        if (ids.has(rule.id)) reject(`${at}/id`, 'v1-ambiguous', `Mitigation "${rule.id.slice('mitigation-'.length)}" is listed twice; v1 shares one use counter and selection for both`);
        ids.add(rule.id);
        rules.push(rule);
      });
    }
    return rules;
  }

  /** Task RD5: the sources v1 reads `creation` and `ignoreWeaponBurden` from (rules.ts `creationEntries`, the sheet's features and heritage). */
  private creationSource(path: string, field: string): void {
    if (!(['classes', 'ancestries', 'communities', 'transformations'] as (string | undefined)[]).includes(this.category) || this.effectContext)
      reject(path, 'v1-ambiguous', `v1 reads ${field} only from a class, subclass, ancestry, community or transformation; remove it`);
  }

  /**
   * Task RD5: v1 `Automation.creation` (creation allowances, `creationAllowances` in rules.ts and the ancestry swap): HP, Stress,
   * Evasion, starting domain cards, extra domains and the starting Experience bonus the source grants. It becomes the code-owned
   * declaration `creation` the creation wizard, the build and the ancestry swap read. v1 truncates a fractional amount; the
   * declaration holds whole numbers only, so a fraction is rejected. An empty object grants nothing and converts to no rule.
   */
  private creation(value: unknown, path: string): Rule[] {
    this.creationSource(path, 'creation');
    const input = object(value, path, ['hp', 'stress', 'evasion', 'domainCards', 'domains', 'experienceBonus']);
    const step: Extract<Step, { type: 'creation' }> = { type: 'creation' };
    for (const key of ['hp', 'stress', 'evasion', 'domainCards', 'experienceBonus'] as const) {
      if (input[key] === undefined) continue;
      const n = numeric(input[key], `${path}/${key}`);
      if (!Number.isInteger(n) || n < -100 || n > 100) reject(`${path}/${key}`, 'v1-bounds', 'Expected a whole number from -100 to 100');
      step[key] = n;
    }
    if (input.domains !== undefined) {
      const domains = array(input.domains, `${path}/domains`).map((domain, i) => text(domain, `${path}/domains/${i}`));
      if (domains.length > 32 || domains.some(domain => domain.length > 100))
        reject(`${path}/domains`, 'v1-bounds', 'Expected at most 32 domain names of at most 100 characters');
      if (domains.length) step.domains = domains;
    }
    return Object.keys(step).length > 1 ? [{ id: 'creation', trigger: { type: 'passive' }, steps: [step] }] : [];
  }

  /** Task RD5: v1 `Automation.ignoreWeaponBurden` (Combat Training): two-handed weapons use no hands. False reads as absent, as in v1. */
  private ignoreWeaponBurden(value: unknown, path: string): Rule[] {
    this.creationSource(path, 'ignoreWeaponBurden');
    return flag(value, path) ? [{ id: 'ignore-weapon-burden', trigger: { type: 'passive' }, steps: [{ type: 'ignoreWeaponBurden' }] }] : [];
  }

  /**
   * Task L2c: v1 `Automation.unarmoredBase` (Bare Bones), read only from an active loadout card (engine.ts `unarmoredBase`): without
   * equipped armor, the first such card sets the base Armor Score (`score` plus the trait) and the base damage thresholds of the
   * character's tier. It becomes the code-owned declaration `unarmoredBase` the stat derivation reads (browser `derivedStat`, host
   * `BrowserStatRules`); a tier without thresholds gives no base, as in v1.
   */
  private unarmoredBase(value: unknown, path: string): Rule {
    if (this.category !== 'domain-cards' || this.effectContext)
      reject(path, 'v1-ambiguous', 'v1 reads unarmoredBase only from an active loadout card; remove it');
    const input = object(value, path, ['score', 'trait', 'thresholdsByTier']);
    const whole = (item: unknown, at: string) => {
      const n = numeric(item, at);
      if (!Number.isInteger(n) || n < -100 || n > 1000) reject(at, 'v1-bounds', 'Expected a whole number from -100 to 1000');
      return n;
    };
    const thresholds: Record<string, [number, number]> = {};
    for (const [tier, pair] of Object.entries(object(input.thresholdsByTier, `${path}/thresholdsByTier`))) {
      const at = pointer(`${path}/thresholdsByTier`, tier);
      if (!['1', '2', '3', '4'].includes(tier)) reject(at, 'v1-bounds', 'Thresholds are given for tiers 1 to 4');
      const values = array(pair, at);
      if (values.length !== 2) reject(at, 'v1-shape', 'Expected [major, severe]');
      thresholds[tier] = [whole(values[0], `${at}/0`), whole(values[1], `${at}/1`)];
      if (thresholds[tier][0] > thresholds[tier][1]) reject(at, 'v1-bounds', 'The Major threshold cannot exceed the Severe threshold');
    }
    if (!Object.keys(thresholds).length)
      reject(`${path}/thresholdsByTier`, 'v1-ambiguous', 'An unarmored base without thresholds gives no base in v1; remove it');
    return { id: 'unarmored-base', trigger: { type: 'passive' }, steps: [{ type: 'unarmoredBase',
      score: whole(input.score, `${path}/score`), trait: oneOf(input.trait, TRAITS, `${path}/trait`), thresholdsByTier: thresholds }] };
  }

  /**
   * Task L2c: v1 `Automation.conditionalDamageRewards` (Blood-Touched, Valor-Touched), read only from active loadout cards
   * (damage.ts `applyDamage`, after the damage's costs and before the options' consequences). Each reward becomes an automatic
   * `damage.after` rule the damage resolution applies there: its condition is v1's gate (the HP the damage marked at least
   * `minHp` and at least 1, the loadout domain, and for `noArmorMarked` no Armor Slot marked by the damage or its costs,
   * `event.damage.armorMarked`), its steps v1's Hope gain and Armor clear with their report lines.
   */
  private damageRewards(value: unknown, path: string): Rule[] {
    if (this.category !== 'domain-cards' || this.effectContext)
      reject(path, 'v1-ambiguous', 'v1 reads conditionalDamageRewards only from active loadout cards; remove them');
    return array(value, path).map((item, i): Rule => {
      const at = `${path}/${i}`;
      const input = object(item, at, ['minHp', 'noArmorMarked', 'gainHope', 'clearArmor', 'loadoutDomain']);
      const whole = (key: string) => {
        const n = numeric(input[key], `${at}/${key}`);
        if (!Number.isInteger(n) || n < 0 || n > 1000) reject(`${at}/${key}`, 'v1-bounds', `${key} must be a whole number from 0 to 1000`);
        return n;
      };
      const conditions = [`event.damage.markedHp >= ${Math.max(1, whole('minHp'))}`];
      if (input.loadoutDomain !== undefined) {
        const domain = object(input.loadoutDomain, `${at}/loadoutDomain`, ['domain', 'min']);
        const min = numeric(domain.min, `${at}/loadoutDomain/min`);
        if (!Number.isInteger(min) || min < 0) reject(`${at}/loadoutDomain/min`, 'v1-bounds', 'Domain count must be a nonnegative integer');
        conditions.push(`loadoutCount(${JSON.stringify(text(domain.domain, `${at}/loadoutDomain/domain`))}) >= ${min}`);
      }
      if (input.noArmorMarked !== undefined && flag(input.noArmorMarked, `${at}/noArmorMarked`)) conditions.push('event.damage.armorMarked == 0');
      const steps: Step[] = [];
      // v1 reports a gain or clear of a positive amount even when nothing changed ("gained 0 Hope").
      const hope = input.gainHope === undefined ? 0 : whole('gainHope');
      if (hope > 0) steps.push({ type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: hope, as: 'hopeGained' },
        { type: 'report', text: '{source}: gained {gained} Hope.', values: { gained: formula('results.hopeGained') } });
      const armor = input.clearArmor === undefined ? 0 : whole('clearArmor');
      if (armor > 0) steps.push({ type: 'change', resource: { track: 'armor' }, operation: 'clear', amount: armor, as: 'armorCleared' },
        { type: 'report', text: '{source}: cleared {cleared} Armor Slot{plural}.',
          values: { cleared: formula('results.armorCleared'), plural: formula('results.armorCleared == 1 ? "" : "s"') } });
      if (!steps.length) reject(at, 'v1-ambiguous', 'A damage reward without gainHope or clearArmor does nothing in v1; remove it');
      return { id: `damage-reward-${i + 1}`, trigger: { type: 'event', event: 'damage.after' },
        condition: formula(conditions.map(part => `(${part})`).join(' && ')), steps };
    });
  }

  /** v1 mitigation amounts (`value` in damage.ts): `@hp` is the HP the damage would mark, `@armorScore` the Armor Score. */
  private mitigationAmount(value: unknown, path: string): NumberValue {
    if (typeof value === 'string') {
      const key = value.trim().toLowerCase();
      if (key === '@hp') return formula('event.damage.markedHp');
      if (key === '@armorscore') return formula('actor.stats.armorScore');
    }
    return this.amount(value, path);
  }

  private mitigation(value: unknown, path: string, automation: LegacyObject): Rule {
    const input = object(value, path, ['id', 'label', 'description', 'texts', 'passive', 'defaultOn', 'when', 'cost', 'uses',
      'reduce', 'negate', 'halve', 'double', 'thresholds', 'severity', 'hp', 'replaceHp', 'armorSlots', 'armorSeverity', 'armorCost',
      'armorBlocked', 'saveArmor', 'insteadOfArmor', 'markedHpOnly', 'finalSevere',
      // Task L2a.
      'requiresEffect', 'excludesEffect', 'roll', 'effect', 'storeDamage', 'endEffect', 'followUp',
      // Task J2.
      'companionIntercept', 'companionArmored',
      // Task L2b.
      'report', 'reportRoll', 'hiddenRoll', 'protectionZone', 'destroyResourceOnMax', 'giveFear', 'clearStress', 'gainTokens',
      'gainHope', 'markStress', 'loadoutDomain', 'patronDice', 'reflectHp', 'recoveryChoice', 'consumeItem', 'quantity',
      // Task L2c.
      'preserveEffect', 'preserveAfterIncomingDamage',
      // Task L3.
      'storeRoll', 'storeHalvedDamage', 'endEffectIfNoHp']);
    const id = `mitigation-${identifier(input.id, `${path}/id`)}`;
    const isSet = (key: string, at = path, from: LegacyObject = input) => from[key] !== undefined && flag(from[key], `${at}/${key}`);
    const passive = isSet('passive');
    // v1 lists only optional options as rows the player ticks; `defaultOn` on an automatic option changes nothing.
    const defaultOn = isSet('defaultOn') && !passive;
    const rule: Rule = { id, trigger: { type: 'event', event: 'damage.before', activation: passive ? 'automatic' : 'optional',
      ...defaultOn && { defaultOn: true } }, label: text(input.label, `${path}/label`), steps: [] };
    if (input.description !== undefined) rule.description = text(input.description, `${path}/description`, true);
    if (input.texts !== undefined) rule.texts = texts(input.texts, `${path}/texts`);
    const steps = rule.steps;
    // Task J2: v1 checks the companion before the use limit (mitigationBlocker).
    const intercept = isSet('companionIntercept');
    const armored = isSet('companionArmored');
    if (intercept) steps.push({ type: 'require', when: formula('companionAvailable()'), unavailable: 'Your companion is unavailable' });
    if (armored) steps.push({ type: 'require', when: formula('companionTraining("armored") > 0'), unavailable: 'Your companion has not learned Armored' });
    // Task L2a: v1 lists the option only while the required effect is active (availableMitigations), as a false rule condition hides
    // the row. v1's hasEffect reads every effect of that name, DM-managed ones too.
    const required = input.requiresEffect === undefined ? undefined
      : formula(`hasEffect(${JSON.stringify(text(input.requiresEffect, `${path}/requiresEffect`))})`);
    if (required) rule.condition = required;
    const whole = (field: string, min: number, max: number): number => {
      const amount = numeric(input[field], `${path}/${field}`);
      if (!Number.isInteger(amount) || amount < min || amount > max)
        reject(`${path}/${field}`, 'v1-bounds', `${field} must be a whole number from ${min} to ${max}`);
      return amount;
    };
    const literal = (value: string) => value.replace(/[{}]/g, brace => brace + brace);
    const declaredPool = (value: unknown, at: string, what: string): { id: string; label: string } => {
      const pool = identifier(value, at);
      // Task Z1: a linked effect destroys the caster's pool it binds (v1's talisman-tokens mirror), which the host applies there.
      const sourcePools = this.effectContext?.sourcePools;
      if (what === 'destroys' && sourcePools && Object.hasOwn(sourcePools, pool)) return { id: pool, label: sourcePools[pool] };
      const declared = (Array.isArray(automation.resources) ? automation.resources : []).find(item => isObject(item) && item.id === pool);
      if (!isObject(declared) || declared.group !== undefined)
        reject(at, 'v1-unsupported', `v1 ${what} a pool of this automation's own resources without a group; the damage resolution cannot change a pool another source declares`);
      return { id: pool, label: text(declared.label, `${at}/label`) };
    };
    // Task L2b: the controls the damage dialog renders (v1 `quantity` and `recoveryChoice`), which precede every other step.
    const quantity = isSet('quantity');
    if (quantity) steps.push({ type: 'requestAmount', prompt: 'How many to spend', min: 1, max: 20, as: 'quantity', inline: true, costSuffix: ' each' });
    if (isSet('recoveryChoice')) steps.push({ type: 'choose', prompt: 'Not Done Yet (automatic on Severe damage)', min: 1, max: 1, as: 'recovery',
      options: [{ id: 'hope', label: 'Gain 1 Hope' }, { id: 'stress', label: 'Clear 1 Stress' }],
      inline: { default: formula('actor.tracks.hope.current < actor.tracks.hope.max ? "hope" : "stress"'), ariaLabel: 'Not Done Yet recovery' } });
    // 1. v1's static blocker order (mitigationBlocker): the loadout domain, an excluded effect, a required effect that ended since
    // the options were listed, the use limit, the item to consume, then the damage type and the sheet conditions.
    if (input.loadoutDomain !== undefined) {
      const domain = object(input.loadoutDomain, `${path}/loadoutDomain`, ['domain', 'min']);
      const min = numeric(domain.min, `${path}/loadoutDomain/min`);
      if (!Number.isInteger(min) || min < 0) reject(`${path}/loadoutDomain/min`, 'v1-bounds', 'Domain count must be a nonnegative integer');
      steps.push({ type: 'require', when: formula(`loadoutCount(${JSON.stringify(text(domain.domain, `${path}/loadoutDomain/domain`))}) >= ${min}`),
        unavailable: 'Requires more matching domain cards in the active loadout' });
    }
    if (input.excludesEffect !== undefined)
      steps.push({ type: 'require', when: formula(`!hasEffect(${JSON.stringify(text(input.excludesEffect, `${path}/excludesEffect`))})`),
        unavailable: 'Effect is already active' });
    if (required) steps.push({ type: 'require', when: required, unavailable: 'Required effect is no longer active' });
    if (input.uses === 'source') {
      // v1 counts a `source` option against the source's own uses, and has no limit when the source declares none.
      if (this.sourceLimit) steps.push({ type: 'use', counter: 'source' });
    } else if (input.uses !== undefined) {
      this.limit(input.uses, `${path}/uses`, id);
      steps.push({ type: 'use', counter: id });
    }
    // Task L2b: v1 blocks the option with "None left" without an item with quantity (the damage resolution consumes it).
    if (isSet('consumeItem')) {
      // v1 blocks the option for good without an item; a v2 consumeItem step is valid only in an inventory source.
      if (this.category !== 'items' && this.category !== 'consumables')
        reject(`${path}/consumeItem`, 'v1-unsupported', 'v1 consumes one of the inventory items of its source; the option of a source that is no item is never available');
      steps.push({ type: 'consumeItem', amount: 1 });
    }
    const when = input.when === undefined ? {} : object(input.when, `${path}/when`, ['type', 'severity', 'armor', 'lastArmor',
      'armorFull', 'lastHp', 'hpUnmarkedMax', 'min', 'markingHp', 'minMarkedHp', 'avoidsAll']);
    const at = `${path}/when`;
    if (when.type !== undefined) {
      const type = oneOf(when.type, ['physical', 'magic'], `${at}/type`);
      steps.push({ type: 'require', when: formula(`event.damage.type == ${JSON.stringify(type)}`),
        unavailable: `${type === 'magic' ? 'Magic' : 'Physical'} damage only` });
    }
    if (when.hpUnmarkedMax !== undefined) {
      const max = numeric(when.hpUnmarkedMax, `${at}/hpUnmarkedMax`);
      steps.push({ type: 'require', when: formula(`actor.tracks.hp.max - actor.tracks.hp.marked <= ${max}`),
        unavailable: `Only with ${max} or fewer HP unmarked` });
    }
    if (isSet('armorFull', at, when))
      steps.push({ type: 'require', when: formula('actor.tracks.armor.marked >= actor.tracks.armor.max'),
        unavailable: 'Only while every Armor Slot is marked' });
    if (when.min !== undefined) {
      const min = object(when.min, `${at}/min`, ['value', 'at']);
      steps.push({ type: 'require', when: formula(`(${expression(this.mitigationAmount(min.value, `${at}/min/value`))}) >= ${numeric(min.at, `${at}/min/at`)}`),
        unavailable: 'Requirement not met' });
    }
    // 2. Costs, paid when the damage is applied; `@hp` is the HP the damage marks before replacements (v1 `hpBeforeReplace`).
    for (const [key, amount] of Object.entries(input.cost === undefined ? {} : object(input.cost, `${path}/cost`))) {
      const value = this.mitigationAmount(amount, pointer(`${path}/cost`, key));
      if (typeof value === 'number' && value < 0) reject(pointer(`${path}/cost`, key), 'v1-cost', 'Costs cannot be negative');
      steps.push({ type: 'spend', resource: this.resource(key, pointer(`${path}/cost`, key), true), amount: value });
    }
    // 3. Stage gates the code-owned resolution checks where v1 checks them.
    if (when.severity !== undefined) {
      const severity = [...new Set(array(when.severity, `${at}/severity`)
        .map((name, i) => oneOf(name, ['minor', 'major', 'severe', 'massive'], `${at}/severity/${i}`)))];
      // v1 ignores an empty list (`!when.severity?.length`).
      if (severity.length) steps.push({ type: 'damageGate', gate: 'severity', severity });
    }
    if (isSet('armor', at, when)) steps.push({ type: 'damageGate', gate: 'armorMarked' });
    if (isSet('lastArmor', at, when)) steps.push({ type: 'damageGate', gate: 'lastArmor' });
    if (isSet('lastHp', at, when)) steps.push({ type: 'damageGate', gate: 'lastHp' });
    if (isSet('markingHp', at, when)) steps.push({ type: 'damageGate', gate: 'markingHp' });
    if (when.minMarkedHp !== undefined) {
      const min = numeric(when.minMarkedHp, `${at}/minMarkedHp`);
      if (!Number.isInteger(min) || min < 0 || min > 1000) reject(`${at}/minMarkedHp`, 'v1-bounds', 'minMarkedHp must be a whole number from 0 to 1000');
      // v1 reads 0 as no requirement.
      if (min > 0) steps.push({ type: 'damageGate', gate: 'minMarkedHp', amount: min });
    }
    if (isSet('avoidsAll', at, when)) steps.push({ type: 'damageGate', gate: 'avoidsAll' });
    if (isSet('finalSevere')) steps.push({ type: 'damageGate', gate: 'finalSevere' });
    if (isSet('insteadOfArmor')) steps.push({ type: 'damageGate', gate: 'noArmorSlot' });
    // Task L2c: an option of an effect that keeps the effect when the damage would end it (v1 `preserveEffect` on its
    // `endOnMarkedHp`, `preserveAfterIncomingDamage` on its `endAfterIncomingDamage`). The effect's end names the option in
    // `unlessOption` (see `lifecycle`); the damage resolution drops the option with v1's reasons when nothing would end the effect.
    for (const [field, gate] of [['preserveEffect', 'preserveOnHp'], ['preserveAfterIncomingDamage', 'preserveOnDamage']] as const) {
      if (input[field] === undefined) continue;
      if (!this.effectContext || text(input[field], `${path}/${field}`) !== this.effectContext.name)
        reject(`${path}/${field}`, 'v1-unsupported', 'Only an option of the effect itself can preserve it; preserving another effect needs a cross-source lifecycle binding');
      steps.push({ type: 'damageGate', gate });
      rule.presentation = { optionId: identifier(input.id, `${path}/id`) };
    }
    // Task L2b: v1 drops an option that clears Stress or rolls Patron Dice when the damage marks no HP (after replacements).
    // A zero amount is no option field at all in v1's checks (`clearStress` is read as a truth value).
    const clearStress = input.clearStress === undefined ? 0 : whole('clearStress', 0, 1000);
    const vengeance = input.patronDice !== undefined && oneOf(input.patronDice, ['vengeance'] as const, `${path}/patronDice`) === 'vengeance';
    if (clearStress > 0 || vengeance) steps.push({ type: 'damageGate', gate: 'marksHp' });
    if (input.protectionZone !== undefined && flag(input.protectionZone, `${path}/protectionZone`))
      reject(`${path}/protectionZone`, 'v1-unsupported', 'v1 advances the shared Zone of Protection value of every ally on the host (the K1 zone handler); no damage declaration for a shared zone is defined');
    // Task L2a: the dice the resolution rolls (v1 `roll`).
    const hidden = input.hiddenRoll !== undefined && flag(input.hiddenRoll, `${path}/hiddenRoll`);
    const post = input.reportRoll !== undefined && flag(input.reportRoll, `${path}/reportRoll`);
    const destroyed = input.destroyResourceOnMax === undefined ? undefined : declaredPool(input.destroyResourceOnMax, `${path}/destroyResourceOnMax`, 'destroys');
    if (input.roll === undefined) {
      if (hidden) reject(`${path}/hiddenRoll`, 'v1-unsupported', 'v1 hides the dice of its roll; the option has none');
      if (post) reject(`${path}/reportRoll`, 'v1-unsupported', 'v1 posts the total of the option\x27s roll to the chat; the option has none');
    } else {
      const dice = this.mitigationRoll(input.roll, `${path}/roll`, quantity);
      if (hidden) {
        // The host rolls a hidden roll itself: Proficiency d6, one Armor Slot saved by a 6 (v1 `resolveBoneValorDamage`).
        const roll = object(input.roll, `${path}/roll`);
        const count = typeof roll.count === 'string' ? roll.count.trim().toLowerCase() : undefined;
        if (count !== '@proficiency' || roll.sides !== 6 || roll.success !== 6 || roll.each === true || input.saveArmor !== 1)
          reject(`${path}/hiddenRoll`, 'v1-unsupported', 'The host rolls a hidden roll itself (Proficiency d6, a 6 saves one Armor Slot); other dice cannot be hidden');
        dice.hidden = true;
      }
      if (post) dice.post = true;
      if (destroyed || input.storeRoll !== undefined) dice.as = 'dice';
      steps.push(dice);
    }
    // 4. Adjustments, in the order v1 reads them in its stages.
    const adjust = (operation: Extract<Step, { type: 'adjustDamage' }>['operation'], amount?: NumberValue) =>
      steps.push({ type: 'adjustDamage', operation, ...amount !== undefined && { amount } });
    if (isSet('double')) adjust('double');
    if (isSet('halve')) adjust('halve');
    if (input.reduce !== undefined) adjust('reduce', this.mitigationAmount(input.reduce, `${path}/reduce`));
    if (input.thresholds !== undefined) adjust('thresholds', numeric(input.thresholds, `${path}/thresholds`));
    if (isSet('negate')) adjust('negate');
    if (isSet('armorBlocked')) adjust('blockArmor');
    if (input.armorSlots !== undefined) {
      if (input.armorSlots === 'any') adjust('anyArmorSlots');
      else adjust('armorSlots', numeric(input.armorSlots, `${path}/armorSlots`));
    }
    if (input.armorSeverity !== undefined) adjust('armorSeverity', numeric(input.armorSeverity, `${path}/armorSeverity`));
    if (input.saveArmor !== undefined) adjust('saveArmor', numeric(input.saveArmor, `${path}/saveArmor`));
    if (input.severity !== undefined) adjust('severity', numeric(input.severity, `${path}/severity`));
    // v1 adds a markedHpOnly option's `hp` after the HP cap and ignores the flag without `hp`.
    if (input.hp !== undefined) adjust(isSet('markedHpOnly') ? 'markedHp' : 'hp', numeric(input.hp, `${path}/hp`));
    else if (input.markedHpOnly !== undefined) flag(input.markedHpOnly, `${path}/markedHpOnly`);
    if (isSet('replaceHp')) adjust('replaceHp');
    for (const [key, amount] of Object.entries(input.armorCost === undefined ? {} : object(input.armorCost, `${path}/armorCost`))) {
      const value = this.mitigationAmount(amount, pointer(`${path}/armorCost`, key));
      if (typeof value === 'number' && value < 0) reject(pointer(`${path}/armorCost`, key), 'v1-cost', 'Costs cannot be negative');
      steps.push({ type: 'adjustDamage', operation: 'armorCost', resource: this.resource(key, pointer(`${path}/armorCost`, key), true), amount: value });
    }
    // Task J2: the companion takes the hit (it marks one Stress on apply); v1 reads companionArmored there only beside the intercept.
    if (intercept) steps.push({ type: 'companionIntercept', ...armored && { armored: true as const } });
    // Task L2b: v1 marks that much Stress with the damage (Stress that cannot be marked marks HP); an amount of 0 or less is no-op.
    if (input.markStress !== undefined) {
      const amount = numeric(input.markStress, `${path}/markStress`);
      if (!Number.isInteger(amount) || amount > 1000) reject(`${path}/markStress`, 'v1-bounds', 'markStress must be a whole number up to 1000');
      if (amount > 0) adjust('markStress', amount);
    }
    // Task L2b: the Fear the host grants (v1 `giveFear`); 0 is a no-op, as the damage dialog reads it as a truth value.
    if (input.giveFear !== undefined) {
      const fear = whole('giveFear', 0, 1000);
      if (fear > 0) steps.push({ type: 'changeFear', operation: 'gain', amount: fear });
    }
    // 5. Task L2a/L2b: consequences applied after the damage, in v1's order (applyDamage): the destroyed pool, the gained tokens,
    // the cleared Stress, the Patron Dice, the reflected HP, the recovery, the effect, the gained Hope, the stored damage, the
    // report, the ended effect and the follow-up roll. Hard-coded v1 texts (Ward Die, Deadly Vengeance, Eye for an Eye, Not Done Yet)
    // are the text of their v1 field, kept as the field's lines.
    if (destroyed) {
      const sides = numeric((input.roll as LegacyObject).sides, `${path}/roll/sides`);
      steps.push({ type: 'branch', condition: formula(`contains(results.dice.faces, ${sides})`), then: [
        { type: 'change', resource: { resource: destroyed.id }, operation: 'clear', amount: 'all' },
        { type: 'report', text: `${literal(rule.label!)}: maximum Ward Die result; the trinket is destroyed after reducing this damage.` }] });
    }
    if (input.gainTokens !== undefined) {
      const at = `${path}/gainTokens`;
      const gain = object(input.gainTokens, at, ['resource', 'perHp', 'amount']);
      const pool = declaredPool(gain.resource, `${at}/resource`, 'gains tokens of');
      const count = (key: 'amount' | 'perHp') => {
        const amount = numeric(gain[key], `${at}/${key}`);
        if (!Number.isInteger(amount) || amount < 0 || amount > 1000) reject(`${at}/${key}`, 'v1-bounds', `${key} must be a whole number from 0 to 1000`);
        return amount;
      };
      // v1: `amount ?? hpMarked * (perHp ?? 1)`, gained only when the damage marks HP.
      const gained: NumberValue = gain.amount !== undefined ? count('amount')
        : gain.perHp === undefined || count('perHp') === 1 ? formula('event.damage.markedHp') : formula(`event.damage.markedHp * ${count('perHp')}`);
      steps.push({ type: 'branch', condition: formula('event.damage.markedHp > 0'), then: [
        { type: 'change', resource: { resource: pool.id }, operation: 'gain', amount: gained, as: 'tokens' },
        this.gainedReport(pool.label)] });
    }
    if (clearStress > 0) steps.push({ type: 'change', resource: { track: 'stress' }, operation: 'clear', amount: clearStress, as: 'stressCleared' },
      { type: 'report', text: '{source}: cleared {cleared} Stress.', values: { cleared: formula('results.stressCleared') } });
    if (vengeance) steps.push(
      { type: 'roll', dice: { count: formula('event.damage.markedHp'), sides: formula('actor.level >= 5 ? 8 : 6') }, as: 'vengeanceRoll' },
      { type: 'forEach', collection: formula('results.vengeanceRoll.dice'), item: 'die', maxIterations: 1000, steps: [],
        collect: formula('locals.die.face'), as: 'vengeanceFaces' },
      { type: 'forEach', collection: formula('results.vengeanceRoll.dice'), item: 'die', maxIterations: 1000, steps: [],
        collect: formula('locals.die.face >= 4 ? 1 : 0'), as: 'vengeanceHits' },
      { type: 'report', text: 'Deadly Vengeance: rolled {hp}d{sides} [{faces}] for {hp} HP marked; the attacker marks {hits} HP (one per 4+).',
        values: { hp: formula('event.damage.markedHp'), sides: formula('actor.level >= 5 ? 8 : 6'),
          faces: formula('results.vengeanceFaces'), hits: formula('sum(results.vengeanceHits)') } });
    if (isSet('reflectHp')) steps.push({ type: 'report', text: 'Eye for an Eye: the adversary within Melee range marks {hp} HP.',
      values: { hp: formula('event.damage.markedHp') } });
    if (isSet('recoveryChoice')) steps.push({ type: 'branch', condition: formula('contains(results.recovery, "stress")'),
      then: [{ type: 'change', resource: { track: 'stress' }, operation: 'clear', amount: 1, as: 'cleared' },
        { type: 'report', text: 'Not Done Yet: cleared {amount} Stress.', values: { amount: formula('results.cleared') } }],
      else: [{ type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: 1, as: 'gained' },
        { type: 'report', text: 'Not Done Yet: gained {amount} Hope.', values: { amount: formula('results.gained') } }] });
    if (input.effect !== undefined) {
      const effect = this.effect(input.effect, `${path}/effect`);
      // An applied effect's own rules cannot read its application-time bindings yet: a held instance's automation is validated
      // without `params` (dispatch.ts, the host's SourceAutomation), so the instance would be invalid.
      if (effect.bindings !== undefined)
        reject(`${path}/effect/die`, 'v1-unsupported', 'The effect\'s rules would read its application-time die, which a held v2 effect instance cannot read yet');
      steps.push({ type: 'applyEffect', effect });
    }
    // Task L3: v1 stores the damage halving removed (`storeHalvedDamage`, added to the stored value of an effect of that name
    // the character holds) or the option's rolled reduction (`storeRoll`) as the stored roll option value of an effect it applies.
    if (input.storeHalvedDamage !== undefined) {
      const at = `${path}/storeHalvedDamage`;
      // v1 stores only beside `halve`; without it the field does nothing.
      if (!isSet('halve')) reject(at, 'v1-unsupported', 'v1 stores the damage that halving removed; an option without halve never stores it');
      const effect = this.storedEffect(input.storeHalvedDamage, at, ' Stored: {stored} damage.');
      const stored = 'max(0, floor(event.damage.amount) - ceil(floor(event.damage.amount) / 2))';
      const total = `${stored} + effectParam(${JSON.stringify(effect.key)}, "stored", 0)`;
      effect.bindings = { stored: formula(total) };
      // The report reads the held effect's stored value before the replacing effect is applied (v1 reports one line either way).
      steps.push({ type: 'branch', condition: formula(`${total} > 0`), then: [
        { type: 'report', text: `${literal(effect.name)}: stored {amount} damage ({total} total) for the next damage roll with {source}.`,
          values: { amount: formula(stored), total: formula(total) } }, { type: 'applyEffect', effect }] });
    }
    if (input.storeRoll !== undefined) {
      const at = `${path}/storeRoll`;
      // v1 stores the faces the option rolled (`r.used`); an option without a roll never stores.
      if (input.roll === undefined) reject(at, 'v1-unsupported', 'v1 stores the result of the option\x27s roll; the option has none');
      const effect = this.storedEffect(input.storeRoll, at, ' Stored: +{stored}.');
      effect.bindings = { stored: formula('results.dice.total') };
      // Mitigation dice show at least 1 each, so a positive total means the resolution rolled them.
      steps.push({ type: 'branch', condition: formula('results.dice.total > 0'), then: [
        { type: 'report', text: `${literal(effect.name)}: stored +{stored} for your next magic damage roll.`,
          values: { stored: formula('results.dice.total') } }, { type: 'applyEffect', effect }] });
    }
    if (input.gainHope !== undefined) {
      const hope = whole('gainHope', 0, 1000);
      if (hope > 0) steps.push({ type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: hope, as: 'hopeGained' },
        { type: 'report', text: `${literal(rule.label!)}: gained {gained} Hope.`, values: { gained: formula('results.hopeGained') } });
    }
    if (input.storeDamage !== undefined) {
      const at = `${path}/storeDamage`;
      const pool = identifier(input.storeDamage, at);
      const declared = (Array.isArray(automation.resources) ? automation.resources : []).find(item => isObject(item) && item.id === pool);
      // v1 adds the damage to the character pool whatever its maximum (no clamp); a pool declared here without one keeps that exact.
      if (!isObject(declared) || declared.max !== undefined)
        reject(at, 'v1-unsupported', 'v1 adds the damage to the pool without its maximum; the pool must be declared by this automation without a max');
      steps.push({ type: 'change', resource: { resource: pool }, operation: 'gain', amount: formula('event.damage.amount') },
        { type: 'report', text: `${literal(rule.label!)}: stored {stored} damage ({total} total).`,
          values: { stored: formula('event.damage.amount'), total: formula(`resources[${JSON.stringify(pool)}]`) } });
    }
    // v1 adds the line only for a text that is not empty.
    const line = input.report === undefined ? '' : text(input.report, `${path}/report`, true);
    if (line) steps.push({ type: 'report', text: `${literal(rule.label!)}: ${literal(line)}` });
    if (input.endEffect !== undefined) steps.push({ type: 'removeEffect', key: text(input.endEffect, `${path}/endEffect`) });
    // Task L3: v1 ends the effect when the damage marks no HP but would have marked some without this option (`endEffectIfNoHp`).
    if (input.endEffectIfNoHp !== undefined) steps.push({ type: 'branch',
      condition: formula('event.damage.markedHp == 0 && event.damage.markedHpWithout > 0'),
      then: [{ type: 'removeEffect', key: text(input.endEffectIfNoHp, `${path}/endEffectIfNoHp`) }] });
    if (input.followUp !== undefined) {
      const followUp = object(input.followUp, `${path}/followUp`, ['dice', 'text']);
      steps.push({ type: 'roll', dice: this.dice(followUp.dice, `${path}/followUp/dice`), as: 'followUp' },
        { type: 'report', text: `${literal(rule.label!)}: rolled {total} (${literal(text(followUp.text, `${path}/followUp/text`, true))})`,
          values: { total: formula('results.followUp.total') } });
    }
    return rule;
  }

  /**
   * Task L3: the effect a `storeRoll`/`storeHalvedDamage` option applies. v1 overwrites the value of each of its roll options with
   * the ID `stored` by the stored amount and appends it to the text (`suffix`, a text template reading the binding `stored`); the
   * converted options read it as `params.stored` (the instance's saved bindings). The caller sets the `stored` binding.
   */
  private storedEffect(value: unknown, path: string, suffix: string): Effect {
    const input = object(value, path);
    if (input.die !== undefined) reject(`${path}/die`, 'v1-unsupported', 'A stored-value effect cannot also read an application-time die');
    const definition: LegacyObject = { ...input, ...Array.isArray(input.rollOptions) && {
      rollOptions: input.rollOptions.map(option => isObject(option) && option.id === 'stored' ? { ...option, value: '@stored' } : option) } };
    this.storedValueEffect = true;
    let effect: Effect;
    try { effect = this.effect(definition, path); } finally { this.storedValueEffect = false; }
    const base = input.text === undefined ? '' : text(input.text, `${path}/text`, true).replace(/[{}]/g, brace => brace + brace);
    effect.text = `${base}${suffix}`.trim();
    return effect;
  }

  /**
   * Task L2a: v1 `MitigationRoll` as the resolution's `damageDice`. `count` "hp" is the HP the stage counts, "quantity" is the
   * chosen quantity of an option with `quantity` (task L2b) and 1 otherwise (v1 then counts once), `@hp` 0 (v1 reads it as no HP
   * there); `each` without `success` is inert.
   */
  private mitigationRoll(value: unknown, path: string, quantity = false): Extract<Step, { type: 'damageDice' }> {
    const input = object(value, path, ['count', 'sides', 'success', 'each']);
    let count: NumberValue = 1;
    if (input.count === 'hp') count = formula('event.damage.markedHp');
    else if (input.count === 'quantity') count = quantity ? formula('results.quantity') : 1;
    else if (typeof input.count === 'string' && input.count.trim().toLowerCase() === '@hp') count = 0;
    else if (input.count !== undefined) count = this.mitigationAmount(input.count, `${path}/count`);
    const sides = numeric(input.sides, `${path}/sides`);
    if (!Number.isInteger(sides) || sides < 2 || sides > 1000) reject(`${path}/sides`, 'v1-bounds', 'Dice require 2-1000 sides');
    const step: Extract<Step, { type: 'damageDice' }> = { type: 'damageDice', dice: { count, sides } };
    if (input.success !== undefined) {
      const success = numeric(input.success, `${path}/success`);
      if (!Number.isInteger(success) || success < 1 || success > 1000) reject(`${path}/success`, 'v1-bounds', 'success must be a whole number from 1 to 1000');
      step.success = success;
      if (input.each !== undefined && flag(input.each, `${path}/each`)) step.each = true;
    } else if (input.each !== undefined) flag(input.each, `${path}/each`);
    return step;
  }

  /**
   * v1 gates, split by what v1 does when one fails. Where v1 filters the row out (a modifier, and the fields each of
   * `availableRollOptions`, `triggerApplies` and the sheet's action row filter) it is a rule condition and the row is hidden.
   * Where only `actionBlocker` checks it, v1 shows the row disabled with a message, so it is a ranked blocker (the rank is the
   * position of its check in `actionBlocker`) that becomes a leading `require` step.
   */
  private gates(input: LegacyObject, path: string, kind: 'modifier' | 'action' | 'option' | 'trigger'): { conditions: string[]; blockers: Gate[] } {
    const conditions: string[] = [];
    const blockers: Gate[] = [];
    // Task RD2: v1's rest dialog hides a benefit its actionBlocker blocks (hasFeature, not the sheet button's own feature list), which a
    // leading require step does for the rest dialog (v2RestBlocker): every gate of a rest benefit is a blocker.
    const rest = kind === 'action' && this.restPath === path;
    const disabled: readonly string[] = rest ? ['loadoutDomain', 'requiresZeroHope', 'minimumHope', 'requiresFeature', 'excludesFeature',
      'requiresEffect', 'excludesEffect', 'requiresResource', 'resourceEmpty']
      : kind === 'action' ? ['loadoutDomain', 'requiresZeroHope', 'minimumHope', 'excludesFeature',
      'requiresEffect', 'excludesEffect', 'requiresResource', 'resourceEmpty']
      : kind === 'option' ? ['requiresZeroHope', 'minimumHope']
      : kind === 'trigger' ? ['requiresZeroHope', 'minimumHope', 'requiresFeature', 'excludesFeature', 'excludesEffect'] : [];
    const gate = (key: string, rank: number, when: string, unavailable: string) => {
      if (disabled.includes(key)) blockers.push({ rank, step: { type: 'require', when: formula(when), unavailable } });
      else conditions.push(when);
    };
    for (const [key, fn, negate, rank, message] of [
      // v1 hides a sheet action unless the sheet's own feature list names the feature (view.ts); everything else reads hasFeature.
      ['requiresFeature', kind === 'action' && !rest ? 'hasSheetFeature' : 'hasFeature', false, 50, 'Required feature is not available'],
      ['excludesFeature', 'hasFeature', true, 60, 'This option has been replaced by another feature'],
      ['requiresEffect', 'hasEffect', false, 100, 'Required effect is not active'],
      ['excludesEffect', 'hasEffect', true, 110, 'Effect is already active'],
    ] as const) if (input[key] !== undefined)
      gate(key, rank, `${negate ? '!' : ''}${fn}(${JSON.stringify(text(input[key], pointer(path, key)))})`, message);
    for (const key of ['requiresResource', 'resourceEmpty'] as const) if (input[key] !== undefined) {
      const id = this.customResource(input[key], pointer(path, key));
      const label = this.resourceLabels.get(id) ?? id;
      gate(key, key === 'requiresResource' ? 120 : 130, `resources[${JSON.stringify(id)}] ${key === 'requiresResource' ? '>' : '=='} 0`,
        key === 'requiresResource' ? `Requires ${label}` : `Only while ${label} is empty`);
    }
    if (input.minimumHope !== undefined)
      gate('minimumHope', 40, `actor.tracks.hope.current >= ${numeric(input.minimumHope, `${path}/minimumHope`)}`, 'Not enough Hope');
    if (input.requiresZeroHope !== undefined && flag(input.requiresZeroHope, `${path}/requiresZeroHope`))
      gate('requiresZeroHope', 30, 'actor.tracks.hope.current == 0', 'Requires zero Hope');
    if (input.loadoutDomain !== undefined) {
      const domain = object(input.loadoutDomain, `${path}/loadoutDomain`, ['domain', 'min']);
      const min = numeric(domain.min, `${path}/loadoutDomain/min`);
      if (!Number.isInteger(min) || min < 0) reject(`${path}/loadoutDomain/min`, 'v1-bounds', 'Domain count must be a nonnegative integer');
      gate('loadoutDomain', 20, `loadoutCount(${JSON.stringify(text(domain.domain, `${path}/loadoutDomain/domain`))}) >= ${min}`,
        'Requires more matching domain cards in the active loadout');
    }
    return { conditions, blockers };
  }

  /**
   * v1 applies only the first of a source's damage modifiers that differ only in their damage tag (`damage`, `magicdamage`...)
   * when a roll carries both tags (engine.ts damageModifiers); v2 would apply each, so such a pair is rejected.
   */
  private damageDuplicates(input: LegacyObject, path: string): void {
    const seen = new Map<string, string>();
    for (const key of ['modifiers', 'conditionalModifiers'] as const) {
      if (!Array.isArray(input[key])) continue;
      (input[key] as unknown[]).forEach((modifier, i) => {
        if (!isObject(modifier) || typeof modifier.roll !== 'string' || !(DAMAGE_TAGS as readonly string[]).includes(modifier.roll)) return;
        const { roll, ...rest } = modifier;
        const signature = JSON.stringify(rest);
        const other = seen.get(signature);
        if (other !== undefined && other !== roll)
          reject(`${path}/${key}/${i}/roll`, 'v1-ambiguous', `v1 applies only one of two damage modifiers that differ only in their roll tag ("${other}", "${roll}"); merge them`);
        if (other === undefined) seen.set(signature, roll);
      });
    }
  }

  private rollTarget(value: unknown, path: string): RollTarget {
    const target = text(value, path);
    const simple = ['any', 'duality', 'trait', 'action', 'reaction', 'attack', 'damage', 'spellcast'] as const;
    for (const entry of simple) if (target === entry) return entry;
    for (const trait of TRAITS) if (target === `trait:${trait}`) return `trait:${trait}`;
    // Task J2: v1 matches the `companion` tag of a companion command or attack roll, as any roll tag.
    if (target === 'companion') return 'source:companion';
    // The roll owner tags a roll that used one of the character's own Experiences `experience` (EXPERIENCE_ROLL_TAG); v1 matches
    // it as any roll tag.
    if (target === 'experience') return 'source:experience';
    // Task K6: the damage-type roll tags v1 matches by tag (engine.ts rollBonus) select the roll by that exact tag.
    if ((DAMAGE_TAGS as readonly string[]).includes(target) && target !== 'damage') return `source:${target}`;
    if (/^(?:card:|feat:|featureAction:(?:card:|feat:))/.test(target) && target.length <= 505)
      return `source:${target}`;
    // Roll-option selectors (task N2, the explicit identity mapping): the roll owner tags each applied option of a card or item,
    // v1 or v2, `option:<legacy source key>[:roll:<option ID>]:<option ID>`, where the option ID is the v1 `id` (v2
    // `presentation.optionId`) and `:roll:` marks an option with its own uses. The selector keeps that tag exactly.
    const option = /^option:(?:card|item):[^,]+?(?::roll:([A-Za-z0-9_-]{1,128}))?:([A-Za-z0-9_-]{1,128})$/.exec(target);
    if (option && target.length <= 505 && (option[1] === undefined || option[1] === option[2]))
      return `source:${target}`;
    return reject(path, 'v1-reference', 'Source-tag roll selectors require an explicit identity mapping; only standard roll/trait targets convert automatically');
  }

  /**
   * Task Z4: v1 `castTokens {resource, sides}` (Unleash Chaos). v1's sheet blocks the action while the resource is empty ("Not
   * enough <resource>"), asks "Chaos tokens to spend" (1 to the resource's value) and adds the amount to the action's cost; its host
   * (only for a `hostRollAction`, so only that form converts) pays the cost when it posts the action roll and stores the amount on
   * that roll (`spentTokens`), which `spentTokenDamage` reads. v2: the action rule asks the amount, spends it and requests its roll
   * with `record {tokens: results.amount}` (the roll's `v2record:tokens:<n>` tag, read by `rollRecord(event.roll, "tokens")`).
   * `sides` is never read by v1 (the damage dice are `spentTokenDamage.sides`).
   */
  private castTokens(input: LegacyObject, path: string): Rule {
    const at = `${path}/castTokens`;
    const tokens = object(input.castTokens, at, ['resource', 'sides']);
    const resource = text(tokens.resource, `${at}/resource`);
    if (tokens.sides !== undefined) {
      const sides = numeric(tokens.sides, `${at}/sides`);
      if (!Number.isInteger(sides) || sides < 2 || sides > 1000) reject(`${at}/sides`, 'v1-dice', 'Dice require 2-1000 sides');
    }
    if (input.hostRollAction !== true || !isObject(input.actionRoll))
      reject(at, 'v1-ambiguous', "v1 records the spent tokens only on a hostRollAction's action roll; elsewhere the damage never reads them");
    for (const field of ['cost', 'costConditions', 'selectedAmount'])
      if (input[field] !== undefined)
        reject(pointer(path, field), 'v1-ambiguous', `v1 replaces the action's cost by the spent tokens; remove ${field}`);
    const { castTokens: _tokens, ...rest } = input;
    const rule = this.action(rest, path, 'action');
    const index = rule.steps.findIndex(step => step.type === 'requestRoll');
    const roll = rule.steps[index];
    if (roll?.type !== 'requestRoll') return reject(at, 'v1-ambiguous', 'v1 records the spent tokens on the action roll; none was converted');
    roll.record = { tokens: formula('results.amount') };
    const available = this.available(resource, `${at}/resource`);
    // v1's actionBlocker checks the tokens first ("Not enough <resource>"), before every other check.
    rule.steps.unshift({ type: 'require', when: formula(`(${expression(available)}) >= 1`), unavailable: this.notEnough(resource) });
    rule.steps.splice(index + 1, 0,
      { type: 'requestAmount', prompt: 'Chaos tokens to spend', min: 1, max: this.available(resource, `${at}/resource`), maxLimit: 1000,
        as: 'amount', unavailable: this.notEnough(resource) },
      { type: 'spend', resource: this.resource(resource, `${at}/resource`, true), amount: formula('results.amount') });
    return rule;
  }

  /**
   * Task Z4: v1 `spentTokenDamage {sides}` on a roll trigger: v1's host rolls the spent tokens of exactly the triggering cast
   * (`spentTokens` on the roll, from `castTokens`) as `<n>d<sides>` fixed magic damage, and refuses a cast without them ("This cast
   * has no spent Chaos tokens."). It converts to v1's damage form with that count: `requestChatRoll` of `rollRecord(event.roll,
   * "tokens")` dice, after a `require` of at least one recorded token.
   */
  private spentTokenDamage(input: LegacyObject, path: string): Rule {
    const at = `${path}/spentTokenDamage`;
    const spec = object(input.spentTokenDamage, at, ['sides']);
    const sides = numeric(spec.sides, `${at}/sides`);
    if (!Number.isInteger(sides) || sides < 2 || sides > 1000) reject(`${at}/sides`, 'v1-dice', 'Dice require 2-1000 sides');
    if (input.damage !== undefined || input.hostOwned !== true)
      reject(at, 'v1-ambiguous', "v1's host rolls the spent tokens only for a host-owned trigger, in place of its damage; remove damage or set hostOwned");
    const { spentTokenDamage: _damage, ...rest } = input;
    // v1's fixed host damage of one die, whose count becomes the cast's recorded tokens.
    const rule = this.action({ ...rest, damage: { dice: `d${sides}`, type: 'magic', fixed: true } }, path, 'trigger');
    const index = rule.steps.findIndex(step => step.type === 'requestChatRoll' && step.damage === 'magic' && step.sides === sides);
    const roll = rule.steps[index];
    if (roll?.type !== 'requestChatRoll') return reject(at, 'v1-ambiguous', "v1's host rolls the spent tokens as damage; no damage roll was converted");
    const count = 'rollRecord(event.roll, "tokens")';
    roll.count = formula(count);
    rule.steps.splice(index, 0, { type: 'require', when: formula(`${count} >= 1`), unavailable: 'This cast has no spent Chaos tokens.' });
    return rule;
  }

  /**
   * Task Z4: v1's `incomingDamage` roll-trigger selector (Hideous Retribution) is not a roll tag. v1's chat card of another character's
   * incoming-damage report (rollbuttons.ts `incomingReactionButtons`) lists each `audience: "ally"` trigger with `actionRoll` that
   * selects it, as a button titled like the trigger and disabled by its blocker, whose click runs the source's sheet action of the
   * same ID (`bus.featureAction`, which reads only `actions`). The explicit identity mapping is that action rule's trigger `offer:
   * "allyDamage"`: the same chat card offers it (titled by its chat button text) and runs it. A trigger with any other field, another
   * audience, no `actionRoll`, no such action or another button text has no lossless form and is rejected.
   */
  private allyDamageReaction(input: LegacyObject, path: string, source: LegacyObject, rules: Rule[]): void {
    const trigger = object(input, path, ['id', 'label', 'on', 'audience', 'actionRoll', 'texts']);
    const id = text(trigger.id, `${path}/id`);
    if (trigger.audience !== 'ally')
      reject(`${path}/audience`, 'v1-ambiguous', 'v1 offers an incomingDamage trigger only to allies (audience "ally"); other audiences never run');
    if (!isObject(trigger.actionRoll))
      reject(`${path}/actionRoll`, 'v1-ambiguous', 'v1 offers an incomingDamage trigger only with an actionRoll; without one it never runs');
    const at = `${path}/actionRoll`;
    const spec = object(trigger.actionRoll, at, ['trait', 'attack', 'reaction', 'difficulty']);
    if (spec.trait !== undefined) oneOf(spec.trait, ROLL_TRAITS, `${at}/trait`);
    const actions = Array.isArray(source.actions) ? source.actions : [];
    const action = actions.find(item => isObject(item) && item.id === id);
    const rule = rules.find(item => item.id === `action-${id}`);
    if (!isObject(action) || rule?.trigger.type !== 'action')
      return reject(`${path}/id`, 'v1-reference', `v1 runs the sheet action "${id}" of this source for an incomingDamage reaction; there is none`);
    const button = (value: LegacyObject) => {
      const own = isObject(value.texts) && typeof value.texts.chatButton === 'string' ? value.texts.chatButton : undefined;
      return own ?? (typeof value.label === 'string' ? value.label : '');
    };
    if (trigger.label !== undefined) text(trigger.label, `${path}/label`);
    if (trigger.texts !== undefined) texts(trigger.texts, `${path}/texts`);
    if (button(trigger) !== button(action))
      reject(`${path}/label`, 'v1-ambiguous', 'v1 titles the incomingDamage reaction button like the trigger, which differs from its action\x27s chat button text; make them equal');
    rule.trigger = { ...rule.trigger, offer: 'allyDamage' };
  }

  /**
   * v1 `hopeReward` (task I8): on a successful roll with Hope the roller may take a reward instead of the Hope claim, from a second
   * button on the roll card ("Gain a Slayer Die instead of Hope", "Gain 1 Favor instead of Hope", "Remove 1 Fear instead") that
   * marks the roll's one claim used. It becomes an optional after-roll rule whose first step is `rollReward {instead: true}` (the
   * host closes the claim in the run's transaction) and whose other steps are the reward. v1 offers it on a roll that is not
   * critical, with its `roll` tag, and (Favor, Fear) only when the roll's known difficulty is met; the Slayer pool and the GM's Fear
   * refuse a reward there is no room or Fear for. v1 reads only the `slayer-dice` pool and the `favor` pool, so those are the pools
   * that convert; a reward with other fields has no v1 behaviour to keep and rejects.
   */
  private hopeReward(value: unknown, path: string): Rule {
    const input = object(value, path, ['removeFear', 'favor', 'resource', 'amount', 'roll']);
    const kinds = ['removeFear', 'favor', 'resource'].filter(key => input[key] !== undefined);
    if (kinds.length !== 1) reject(path, 'v1-ambiguous', 'A hopeReward grants exactly one of removeFear, favor or resource');
    const on = this.rollTarget(input.roll, `${path}/roll`);
    const whole = (key: string, field: unknown): number => {
      const n = numeric(field, `${path}/${key}`);
      if (!Number.isInteger(n) || n < 1 || n > 100) reject(`${path}/${key}`, 'v1-bounds', `${key} must be a whole number from 1 to 100`);
      return n;
    };
    const successful = '!event.roll.critical && (!event.roll.successKnown || event.roll.success)';
    const trigger: Extract<Trigger, { type: 'roll' }> = { type: 'roll', phase: 'after', on, activation: 'optional', audience: 'self',
      scope: 'any', section: 'result' };
    const claim: Step = { type: 'rollReward', instead: true };
    if (input.removeFear !== undefined) {
      const amount = whole('removeFear', input.removeFear);
      const label = `Remove ${amount} Fear instead`;
      return { id: 'hope-reward-fear', trigger, condition: formula(successful), label, texts: { chatButton: label, reportTitle: '{source}' },
        steps: [{ type: 'require', when: formula(`gm.fear >= ${amount}`), unavailable: 'There is not enough GM Fear to remove.' }, claim,
          { type: 'changeFear', operation: 'clear', amount },
          { type: 'report', text: 'Instead of gaining Hope from this roll.' }] };
    }
    if (input.favor !== undefined) {
      const amount = whole('favor', input.favor);
      const label = `Gain ${amount} Favor instead of Hope`;
      return { id: 'hope-reward-favor', trigger, condition: formula(successful), label, texts: { chatButton: label, reportTitle: 'Favor' },
        steps: [claim, { type: 'change', resource: this.resource('favor', `${path}/favor`, true), operation: 'gain', amount },
          { type: 'report', text: 'Instead of gaining Hope from the successful action roll.' }] };
    }
    const id = text(input.resource, `${path}/resource`);
    if (id !== 'slayer-dice') reject(`${path}/resource`, 'v1-unsupported', 'v1 offers only the slayer-dice pool as a roll reward');
    const amount = whole('amount', input.amount);
    const pool = this.resource(id, `${path}/resource`, true);
    const max = this.resourceMaxes.get(id);
    const label = 'Gain a Slayer Die instead of Hope';
    return { id: 'hope-reward-pool', trigger, condition: formula('!event.roll.critical'), label,
      texts: { chatButton: label, reportTitle: 'Slayer' },
      steps: [...max === undefined ? [] : [{ type: 'require', when: formula(`resources[${JSON.stringify(id)}] < ${expression(max)}`),
        unavailable: 'The Slayer Dice pool is full.' } satisfies Step],
        claim, { type: 'change', resource: pool, operation: 'gain', amount },
        { type: 'report', text: 'Instead of gaining Hope from this roll.' }] };
  }

  private modifier(value: unknown, path: string, id: string): Rule {
    const input = object(value, path, ['stat', 'roll', 'value', 'dice', 'diceByLevel', 'traitValue', 'divisor', 'round',
      'min', 'max', 'hopeMin', 'loadoutDomain', 'requiresEffect', 'requiresArmor', 'armorFull', 'weapon', 'consume',
      'markedHpDivisor', 'markedHpMultiplier', 'markedStressMultiplier']);
    if ((input.stat === undefined) === (input.roll === undefined)) reject(path, 'v1-ambiguous', 'A modifier must select exactly one of stat or roll');
    if (input.consume !== undefined && flag(input.consume, `${path}/consume`))
      reject(`${path}/consume`, 'v1-unsupported', 'Consumable/prepared modifiers require their selection and expiration workflow');
    const gates = this.gates(input, path, 'modifier').conditions;
    if (input.hopeMin !== undefined) gates.push(`actor.tracks.hope.current >= ${numeric(input.hopeMin, `${path}/hopeMin`)}`);
    if (input.requiresArmor !== undefined && flag(input.requiresArmor, `${path}/requiresArmor`))
      gates.push('equipped("armor")');
    if (input.armorFull !== undefined && flag(input.armorFull, `${path}/armorFull`))
      gates.push('actor.tracks.armor.max > 0 && actor.tracks.armor.marked >= actor.tracks.armor.max');
    const marked = ['markedHpDivisor', 'markedHpMultiplier', 'markedStressMultiplier']
      .filter(key => input[key] !== undefined);
    if (marked.length > 1) reject(path, 'v1-ambiguous', 'Only one marked-track modifier may be set');
    if (marked.length && ['value', 'traitValue', 'divisor', 'round', 'min', 'max'].some(key => input[key] !== undefined))
      reject(path, 'v1-ambiguous', 'Marked-track modifiers ignore value, traitValue and modifier scaling fields in v1');
    let amount = input.value === undefined ? 0 : this.amount(input.value, `${path}/value`);
    // v1 adds a fractional constant or marked-track multiplier unrounded, but v2 modifier values are whole numbers (dispatch.ts
    // reports a fraction as the source's problem). Such a source stays on v1 rather than converting into a failing one (task R1).
    const whole = (key: string) => {
      const at = `${path}/${key}`;
      if (typeof input[key] === 'number' && !Number.isInteger(input[key]) || key === 'value' && typeof amount === 'number' && !Number.isInteger(amount))
        reject(at, 'v1-unsupported', `v1 adds a fractional ${key} unrounded, but v2 modifier values are whole numbers; use a whole number, or a divisor with round`);
    };
    if (input.divisor === undefined) whole('value');
    for (const key of ['markedHpMultiplier', 'markedStressMultiplier']) whole(key);
    if (marked[0] === 'markedHpDivisor') {
      const divisor = numeric(input.markedHpDivisor, `${path}/markedHpDivisor`);
      if (divisor <= 0) reject(`${path}/markedHpDivisor`, 'v1-bounds', 'markedHpDivisor must be positive');
      amount = formula(`floor(actor.tracks.hp.marked / ${divisor})`);
    } else if (marked[0] === 'markedHpMultiplier') {
      amount = formula(`actor.tracks.hp.marked * ${numeric(input.markedHpMultiplier, `${path}/markedHpMultiplier`)}`);
    } else if (marked[0] === 'markedStressMultiplier') {
      amount = formula(`actor.tracks.stress.marked * ${numeric(input.markedStressMultiplier, `${path}/markedStressMultiplier`)}`);
    }
    if (input.traitValue !== undefined) {
      if (input.value !== undefined) reject(`${path}/value`, 'v1-ambiguous', 'Specify either value or traitValue, not both');
      if (input.roll !== undefined && ['divisor', 'round', 'min', 'max'].some(key => input[key] !== undefined))
        reject(path, 'v1-ambiguous', 'v1 traitValue roll bonuses ignore modifier scaling; remove inert scaling fields before conversion');
      amount = formula(`actor.stats.traits.${oneOf(input.traitValue, TRAITS, `${path}/traitValue`)}`);
    }
    if (input.round !== undefined && input.divisor === undefined) reject(`${path}/round`, 'v1-ambiguous', 'round requires divisor');
    if (input.divisor !== undefined) {
      const divisor = numeric(input.divisor, `${path}/divisor`);
      if (divisor <= 0) reject(`${path}/divisor`, 'v1-bounds', 'divisor must be positive');
      const round = input.round === undefined ? 'down' : oneOf(input.round, ['up', 'down'], `${path}/round`);
      amount = formula(`${round === 'up' ? 'ceil' : 'floor'}((${expression(amount)}) / ${divisor})`);
    }
    const min = input.min === undefined ? undefined : numeric(input.min, `${path}/min`);
    const max = input.max === undefined ? undefined : numeric(input.max, `${path}/max`);
    if (min !== undefined && max !== undefined && min > max) reject(`${path}/max`, 'v1-bounds', 'Maximum cannot be below minimum');
    if (min !== undefined) amount = formula(`max(${min}, ${expression(amount)})`);
    if (max !== undefined) amount = formula(`min(${max}, ${expression(amount)})`);
    let trigger: Trigger;
    let step: Step;
    if (input.stat !== undefined) {
      if (input.dice !== undefined || input.diceByLevel !== undefined || input.weapon !== undefined)
        reject(path, 'v1-ambiguous', 'Stat modifiers cannot carry roll-only dice or weapon scope');
      const stat = text(input.stat, `${path}/stat`);
      trigger = { type: 'passive' };
      // Task K6: HP/Stress slot modifiers change the track's capacity (v1 reconcileCapacity), which a source-lifetime grant
      // folds into in the browser (engine.ts V2_STATS) and on the host (DmCustomEffects.reconcileCapacity).
      if (stat === 'hpSlots' || stat === 'stressSlots')
        step = { type: 'grant', stat: stat === 'hpSlots' ? 'hp' : 'stress', amount, lifetime: 'source' };
      else {
        if (!STATS.includes(stat)) reject(`${path}/stat`, 'v1-stat', `Unknown stat "${stat}"`);
        step = { type: 'modify', stat: stat as Stat, value: amount };
      }
    } else {
      const on = this.rollTarget(input.roll, `${path}/roll`);
      if (['any', 'trait', 'duality'].includes(on))
        reject(`${path}/roll`, 'v1-unsupported', 'v1 passive roll modifiers require a specific roll or trait target');
      trigger = { type: 'roll', phase: 'before', on, activation: 'automatic',
        scope: input.weapon === undefined ? this.category === 'weapons' ? 'sourceWeapon' : 'any'
          : oneOf(input.weapon, ['primary', 'secondary'], `${path}/weapon`) === 'primary' ? 'primaryWeapon' : 'secondaryWeapon' };
      step = { type: 'rollModifier', value: amount };
      const dice = this.rollDice(input, path, false);
      if (dice) step.dice = dice;
    }
    return { id, trigger, ...(gates.length ? { condition: formula(gates.map(gate => `(${gate})`).join(' && ')) } : {}), steps: [step] };
  }

  private effect(value: unknown, path: string): Effect {
    // Task K6: only the host stamps these on a stored instance (convertV1DmEffect converts one); v1 refuses a player's save that
    // adds a DM-managed effect (DmEffectProtection), so an effect a source applies can never carry them.
    if (isObject(value)) for (const field of DM_FIELDS) if (value[field] !== undefined)
      reject(pointer(path, field), 'v1-unsupported', `${field} is set by the host on a DM effect it creates; v1 refuses a sheet that applies one, so remove it`);
    // Task H1: v1's host writes the pool of a Deathrun in progress onto the stored effect; a source never authors it.
    if (isObject(value)) for (const field of ['deathrunRoll', 'deathrunRemaining']) if (value[field] !== undefined)
      reject(pointer(path, field), 'v1-unsupported', `${field} is the pool of a run in progress that v1's host writes on a stored effect; a converted run keeps its dice in its chat rolls, so remove it`);
    // Task K4: only the host writes this on the copy of a shared downtime move (WarriorAutomation.synchronizeDowntime); the v2 grant is
    // an effect that links the move to the party (`Automation.partyDowntime`), so an authored effect never carries it.
    if (isObject(value) && value.partyDowntimeGrant !== undefined)
      reject(pointer(path, 'partyDowntimeGrant'), 'v1-unsupported', 'partyDowntimeGrant is the copy v1\'s host writes of a shared downtime move; declare partyDowntime on the source instead, so remove it');
    // Task I5: only Vitality's card action writes these on the stored effect (convertV1VitalityEffect converts it); v1's host refuses a
    // save that adds the effect ("Use Vitality's card action"), so an effect a source applies never carries them.
    if (isObject(value)) for (const field of ['vitality', 'vitalityTotalChanges']) if (value[field] !== undefined)
      reject(pointer(path, field), 'v1-unsupported', `${field} is written by the host on the effect Vitality's card action creates; v1 refuses a sheet that adds one, so remove it`);
    // Task Q3: effect-instance data, written when an effect is applied (provenance) or by sheet edit mode (the Manual override's
    // recorded deltas); never authored. A stored instance converts with convertV1EffectInstance.
    if (isObject(value)) for (const field of INSTANCE_FIELDS) if (value[field] !== undefined)
      reject(pointer(path, field), 'v1-unsupported', `${field} is effect-instance data written when the effect is applied or edited, never authored; remove it`);
    // Task RD4: v1's host writes these on the Unconscious and Spectral Form effects its death moves create (DeathMoves), which stay
    // code-owned core state; a source never authors them.
    if (isObject(value)) for (const field of ['unconsciousHp', 'spectralHp', 'phaseMovement']) if (value[field] !== undefined)
      reject(pointer(path, field), 'v1-unsupported', `${field} is written by the host on the effect its death move creates; a source never authors it, so remove it`);
    const input = object(value, path, ['name', 'kind', 'until', 'text', 'modifiers', 'resources',
      'rollOptions', 'rollTriggers', 'actions', 'damage', 'disadvantageDie', 'counter', 'unique', 'die', 'damageTypeChoice',
      'blocksMovement', 'surgeResource', 'group', 'deathrun', 'witchGrant', 'beastform', 'weapon', 'features', 'mitigation', 'exclusiveSource',
      'requiresSourceEffect', 'lifeWard', 'lockedHp', 'linkedTokenResource', 'rest', 'consumeLongRestMove', ...LIFECYCLE_FIELDS]);
    const name = text(input.name, `${path}/name`);
    // Task RD4: a Life Ward (v1 `lifeWard`), which v1's host gives only from its Life Ward source's targeted action.
    const ward = input.lifeWard !== undefined && flag(input.lifeWard, `${path}/lifeWard`);
    if (input.lifeWard !== undefined && !ward) reject(`${path}/lifeWard`, 'v1-ambiguous', 'lifeWard is only read when true; remove it');
    if (ward && (this.deathKind !== 'lifeWard' || !this.hostRun))
      reject(`${path}/lifeWard`, 'v1-ambiguous', 'v1\'s host gives a Life Ward only from the targeted action of a source whose deathMove kind is lifeWard; remove lifeWard');
    if (ward && (input.unique !== undefined || input.group !== undefined || input.exclusiveSource !== undefined))
      reject(`${path}/lifeWard`, 'v1-ambiguous', 'v1\'s host replaces a Life Ward by its caster, whatever unique, group or exclusiveSource say; remove them');
    const effect: Effect = { key: name, name, kind: oneOf(input.kind, ['buff', 'debuff'], `${path}/kind`),
      duration: input.until === undefined ? 'manual' : oneOf(input.until, ['manual', ...WINDOWS], `${path}/until`),
      // v1's host removes the caster's Life Wards from every character before it gives one (removeLifeWards).
      stacking: ward || this.exclusive(input, path) ? 'replaceSourceEverywhere' : this.stacking(input, path) };
    // Task K9: v1's host reads requiresSourceEffect only on a chat benefit's effect (it stamps the caster's current effect of that
    // name when it posts the invitation, and removes the claimed effect once that instance is gone). Elsewhere the effect would carry
    // no activation and v1 would remove it on the next save.
    if (input.requiresSourceEffect !== undefined) {
      if (!this.claimEffects)
        reject(`${path}/requiresSourceEffect`, 'v1-ambiguous', "v1 ties an effect to its caster's effect only on a chat benefit; elsewhere it removes it on the next save, so remove requiresSourceEffect");
      effect.requiresSourceEffect = text(input.requiresSourceEffect, `${path}/requiresSourceEffect`);
    }
    let grant: ReturnType<typeof linkedGrant> | undefined;
    if (input.witchGrant !== undefined) {
      grant = linkedGrant(input, path);
      // v1's host keeps the grant effect for the duration of its kind, whatever the definition says (WitchEffects.synchronize).
      effect.duration = grant.duration;
      effect.linked = grant.link;
    }
    if (input.group !== undefined) effect.group = this.effectGroup(input.group, `${path}/group`);
    if (input.text !== undefined) effect.text = text(input.text, `${path}/text`, true);
    // Task J5: v1 counts the locked HP in the healing floor while the effect is held and releases it at the next rest, but only from an
    // effect that lasts until "rest" (resolveRestOnSheet), and never lets the holder dismiss it.
    if (input.lockedHp !== undefined) {
      const locked = numeric(input.lockedHp, `${path}/lockedHp`);
      if (!Number.isInteger(locked) || locked < 1 || locked > 1000)
        reject(`${path}/lockedHp`, 'v1-bounds', 'lockedHp must be a whole number from 1 to 1000 (v1 reads 0 as no lock)');
      if (effect.duration !== 'rest')
        reject(`${path}/lockedHp`, 'v1-ambiguous', 'v1 releases locked HP only at a rest and only from an effect that lasts until "rest"; set until to "rest"');
      effect.lockedHp = locked;
    }
    // Task Z2: v1's rest drops an effect with consumeLongRestMove once a short rest takes a long-rest move; an effect that lasts until
    // "rest" ends at that rest anyway (v1's applyRest, the rest's own expiry), so the field changes nothing there. Elsewhere it would
    // end the effect earlier than its duration, which no v2 end expresses.
    if (input.consumeLongRestMove !== undefined && flag(input.consumeLongRestMove, `${path}/consumeLongRestMove`) && effect.duration !== 'rest')
      reject(`${path}/consumeLongRestMove`, 'v1-ambiguous', 'v1 drops the effect at the rest that takes the long-rest move; only an effect that lasts until "rest" (which that rest ends) converts');
    const automation: LegacyObject = {};
    // Task Z2: v1 reads an effect's `rest` as a source's `Automation.rest` (rest.ts sources): the held instance's rules carry it.
    if (input.rest !== undefined) automation.rest = input.rest;
    // Task G3a: effect-owned resources share the character pool of their ID, as every v1 resource does.
    // Task L2c: the effect's mitigation options (v1 `EffectDef.mitigation`) become its own damage.before rules, which the damage
    // dialog reads from the held instance's automation (availableMitigations), as v1 read the instance's `mitigation`.
    for (const key of ['modifiers', 'rollOptions', 'rollTriggers', 'actions', 'damage', 'damageTypeChoice', 'resources', 'mitigation'] as const)
      if (input[key] !== undefined) automation[key] = input[key];
    const multiTarget = input.deathrun !== undefined && flag(input.deathrun, `${path}/deathrun`)
      ? this.deathrunRun(input, automation, path, name) : undefined;
    const prepared = this.preparedModifiers(input, automation, path, name);
    // Task Z1: v1 ends a token-bound grant when its kind's pool is empty, also when the definition names no tokenResource.
    const lifecycle = this.lifecycle(grant?.tokens !== undefined && input.tokenResource === undefined
      ? { ...input, tokenResource: grant.tokens } : input, path, name);
    if (grant?.while) lifecycle.while.push(grant.while);
    const sourcePools: Record<string, string> = { ...this.linkedSourcePools };
    if (input.linkedTokenResource !== undefined) {
      const linked = this.linkedTokens(input, automation, path);
      sourcePools[linked.id] = linked.label;
      lifecycle.while.push(`resources[${JSON.stringify(linked.id)}] > 0`);
    }
    if (lifecycle.ends.length) effect.ends = lifecycle.ends;
    if (input.onlineCondition !== undefined) effect.onlineCondition = this.tokenCondition(input.onlineCondition, `${path}/onlineCondition`);
    const counter = input.counter === undefined ? undefined : this.effectCounter(input.counter, `${path}/counter`);
    // The source's `advanceEffect` triggers for this effect become roll triggers of the effect itself (task F3).
    const advancing = this.advancing.get(name);
    if (advancing?.length && counter) {
      if (advancing.some(entry => entry.consumed))
        reject(path, 'v1-ambiguous', `Effect "${name}" is defined more than once; v1 advances only the last effect of that name and removes every one on overflow`);
      automation.rollTriggers = [...Array.isArray(automation.rollTriggers) ? automation.rollTriggers : [], ...advancing.map(entry => {
        entry.consumed = true;
        return entry.trigger;
      })];
    }
    if (input.die !== undefined) effect.bindings =this.effectDie(input.die, `${path}/die`);
    // Task I7: the text of an effect with bindings is a template; v1's text is literal, so its braces are doubled.
    if (effect.bindings && effect.text !== undefined) effect.text = effect.text.replace(/[{}]/g, brace => brace + brace);
    let converted: Automation | undefined;
    const effectConverter = () => {
      const converter = new SourceConverter(undefined, { counter: !!counter, die: input.die !== undefined, name, counterMax: counter?.max,
        ...this.cardLevelEffect && { cardLevel: true }, ...this.storedValueEffect && { stored: true },
        ...Object.keys(sourcePools).length && { sourcePools } });
      // Task Z1: the applying character's pools the effect spends (its write bindings with actor "source").
      for (const id of Object.keys(sourcePools)) converter.bind(id, path, true);
      // The token pool the effect lasts on is read through the effect's own scope: declared by it or bound (task G3a).
      if (lifecycle.tokenResource && !declaresResource(input, lifecycle.tokenResource.id))
        converter.bind(lifecycle.tokenResource.id, lifecycle.tokenResource.path, false);
      // Task G3h: the surge consequences set the pool to 0, so the effect binds it with write access.
      if (surge && !declaresResource(input, surge.id)) converter.bind(surge.id, surge.path, true);
      return converter;
    };
    const surge = this.surge(input, path, name, lifecycle.while);
    if (input.disadvantageDie !== undefined) {
      const size = numeric(input.disadvantageDie, `${path}/disadvantageDie`);
      if (![4, 6, 8, 10, 12, 20, 100].includes(size))
        reject(`${path}/disadvantageDie`, 'v1-bounds', 'disadvantageDie must be one of 4, 6, 8, 10, 12, 20 or 100');
      converted = effectConverter().convert(automation, path);
      converted.rules.push({ id: 'effect-disadvantage-die', trigger: { type: 'roll', phase: 'before', on: 'any',
        activation: 'automatic' }, steps: [{ type: 'dualityDice', operation: 'disadvantageDie', size }] });
    } else if (Object.keys(automation).length || counter || prepared.length || lifecycle.tokenResource || surge || Object.keys(sourcePools).length) {
      converted = effectConverter().convert(automation, path);
    }
    if (converted && prepared.length) converted.rules.push(...prepared);
    if (converted && surge) converted.rules.push(...surge.rules);
    if (converted && multiTarget) converted.rules.push(...multiTarget);
    if (lifecycle.while.length)
      effect.while = formula(lifecycle.while.length === 1 ? lifecycle.while[0] : lifecycle.while.map(part => `(${part})`).join(' && '));
    if (converted && counter) converted.rules.unshift({ id: 'effect-counter', trigger: { type: 'passive' }, steps: [counter] });
    if (converted && input.unique !== undefined && flag(input.unique, `${path}/unique`)) this.uniqueOptions(converted, input, path);
    // Task G3f: the host's MoveValidator reads the marker of a stored effect instance and refuses the holder's player moves.
    if (input.blocksMovement !== undefined && flag(input.blocksMovement, `${path}/blocksMovement`)) {
      converted ??= { rules: [] };
      converted.rules.push({ id: 'blocks-movement', trigger: { type: 'passive' }, steps: [{ type: 'tokenMovement', blocked: true }] });
    }
    // Task RD4: the ward's death-move declaration, which the host's death resolution reads from the held instance.
    if (ward) {
      converted ??= { rules: [] };
      converted.rules.push({ id: 'life-ward', trigger: { type: 'passive' }, steps: [{ type: 'deathMove', kind: 'lifeWard' }] });
    }
    if (converted) effect.automation = converted;
    // Task J1: a replacement weapon, granted features and the transformation marker (v1 `weapon`, `features`, `beastform`).
    if (input.weapon !== undefined) effect.weapon = this.effectWeapon(input.weapon, `${path}/weapon`);
    const transformation = input.beastform !== undefined && flag(input.beastform, `${path}/beastform`);
    if (transformation) effect.transformation = { label: V1_FORM_LABEL };
    if (input.features !== undefined) {
      const features = array(input.features, `${path}/features`).map((value, i) => this.effectFeature(value, `${path}/features/${i}`, false));
      if (features.length > 32) reject(`${path}/features`, 'v1-bounds', 'An effect grants at most 32 features');
      // v1 links what a feature of a Beastform effect applies to that effect (engine.ts runActionDetailed); other effects' features apply plainly.
      if (features.length) effect.features = transformation ? linkFormFeatures(features, effect.key) : features;
    }
    return effect;
  }

  /** Task J1: v1 `EffectDef.weapon`, a sheet weapon without automation (the host stamps `generated`). */
  private effectWeapon(value: unknown, path: string): EffectWeapon {
    const weapon = object(value, path, ['name', 'generated', 'trait', 'damage', 'damageType', 'range', 'slot', 'hands', 'tier']);
    if (weapon.generated !== undefined) text(weapon.generated, `${path}/generated`);
    const damage = text(weapon.damage, `${path}/damage`);
    if (!/^[0-9]{0,3}d[0-9]{1,4}(\+[0-9]{0,3}d[0-9]{1,4})*([+-][0-9]{1,4})?$/.test(damage) || damage.length > 64)
      reject(`${path}/damage`, 'v1-shape', 'Expected weapon damage dice such as "d8+2"');
    if (weapon.hands !== 1 && weapon.hands !== 2) reject(`${path}/hands`, 'v1-shape', 'Expected 1 or 2 hands');
    const tier = numeric(weapon.tier, `${path}/tier`);
    if (!Number.isInteger(tier) || tier < 1 || tier > 4) reject(`${path}/tier`, 'v1-bounds', 'Tier must be a whole number from 1 to 4');
    return { name: text(weapon.name, `${path}/name`), trait: oneOf(weapon.trait, TRAITS, `${path}/trait`), damage,
      damageType: weapon.damageType === undefined ? 'phys' : oneOf(weapon.damageType, ['phys', 'magic'], `${path}/damageType`),
      range: text(weapon.range, `${path}/range`), slot: oneOf(weapon.slot, ['Primary', 'Secondary'], `${path}/slot`),
      hands: weapon.hands, tier };
  }

  /**
   * Task J1: a feature an effect grants (v1 `EffectDef.features`) or a Beastform category's feature (`form`, v1 `BeastformDef.features`):
   * a nested source with its own converted automation. v1 reads damage rules only from weapons and effects, so a feature's own
   * `damage` is inert on an effect; a Beastform copies its first feature's `damage` onto the form effect (druid.ts), which the form's
   * composed effect keeps as that feature's rule.
   */
  private effectFeature(value: unknown, path: string, form: boolean): EffectFeature {
    const feature = object(value, path, ['name', 'text', 'automation', 'source']);
    if (feature.source !== undefined) text(feature.source, `${path}/source`, true);
    const result: EffectFeature = { name: text(feature.name, `${path}/name`), text: feature.text === undefined ? '' : text(feature.text, `${path}/text`, true) };
    if (result.name.length > 240) reject(`${path}/name`, 'v1-bounds', 'Feature names are at most 240 characters');
    if (feature.automation !== undefined) {
      const automation = object(feature.automation, `${path}/automation`);
      for (const field of form ? ['damageTypeChoice'] : ['damage', 'damageTypeChoice'])
        if (automation[field] !== undefined)
          reject(`${path}/automation/${field}`, 'v1-ambiguous', `v1 ignores ${field} of a feature an effect grants; remove it`);
      result.automation = new SourceConverter('classes').convert(automation, `${path}/automation`);
    }
    return result;
  }

  /**
   * Task J1: v1 `Automation.beastforms` (a class feature's Beastform categories; druid.ts reads every feature's, and the class
   * catalog's for an item's fixed Beastform). Each category becomes a `form` declaration of the `beastform` family; v1 ends a form
   * holding a feature named "Fragile" when its holder takes Major or greater damage (druid.ts `endOnDamage: 2`), which becomes that
   * feature's `ends`.
   */
  private beastforms(value: unknown, path: string): FormStep[] {
    if (this.category !== undefined && this.category !== 'classes' && this.category !== 'transformations')
      reject(path, 'v1-ambiguous', 'v1 reads Beastform categories only from class and transformation features; remove beastforms');
    const names = new Set<string>();
    return array(value, path).map((item, i) => {
      const at = `${path}/${i}`;
      const input = object(item, at, ['name', 'tier', 'examples', 'trait', 'bonus', 'evasion', 'damage', 'range', 'advantages',
        'features', 'evolved', 'hybrid']);
      const whole = (key: string, value: unknown, min: number, max: number) => {
        const n = numeric(value, key);
        if (!Number.isInteger(n) || n < min || n > max) reject(key, 'v1-bounds', `Expected a whole number from ${min} to ${max}`);
        return n;
      };
      const name = text(input.name, `${at}/name`);
      if (name.length > 240) reject(`${at}/name`, 'v1-bounds', 'Beastform names are at most 240 characters');
      if (names.has(name)) reject(`${at}/name`, 'v1-ambiguous', `Beastform "${name}" is listed twice; v1 offers both but transforms into the first`);
      names.add(name);
      const form: FormStep = { type: 'form', group: V1_FORM_GROUP, name, tier: whole(`${at}/tier`, input.tier, 1, 4) };
      if (input.examples !== undefined) form.examples = text(input.examples, `${at}/examples`, true);
      if (input.trait !== undefined) form.trait = oneOf(input.trait, TRAITS, `${at}/trait`);
      if (input.bonus !== undefined) form.bonus = whole(`${at}/bonus`, input.bonus, -100, 100);
      if (input.evasion !== undefined) form.evasion = whole(`${at}/evasion`, input.evasion, -100, 100);
      if (input.damage !== undefined) {
        const damage = text(input.damage, `${at}/damage`);
        if (!/^[0-9]{0,3}d[0-9]{1,4}(\+[0-9]{0,3}d[0-9]{1,4})*([+-][0-9]{1,4})?$/.test(damage) || damage.length > 64)
          reject(`${at}/damage`, 'v1-shape', 'Expected weapon damage dice such as "d8+2"');
        form.damage = damage;
      }
      if (input.range !== undefined) form.range = text(input.range, `${at}/range`);
      if (input.advantages !== undefined) {
        form.advantages = array(input.advantages, `${at}/advantages`).map((advantage, j) => text(advantage, `${at}/advantages/${j}`));
        if (new Set(form.advantages).size !== form.advantages.length) reject(`${at}/advantages`, 'v1-ambiguous', 'An advantage is listed twice');
        if (form.advantages.length > 32) reject(`${at}/advantages`, 'v1-bounds', 'A Beastform lists at most 32 advantages');
      }
      if (input.features !== undefined) {
        form.features = array(input.features, `${at}/features`).map((feature, j): FormFeature => {
          const converted: FormFeature = this.effectFeature(feature, `${at}/features/${j}`, true);
          if (converted.name === 'Fragile')
            converted.ends = [{ event: 'damage.after', when: formula('event.damage.amount > 0 && event.damage.severity >= 2') }];
          return converted;
        });
        if (form.features.length > 32) reject(`${at}/features`, 'v1-bounds', 'A Beastform has at most 32 features');
      }
      if (input.evolved !== undefined) {
        const evolved = object(input.evolved, `${at}/evolved`, ['maxTier', 'damage', 'trait', 'evasion', 'increaseDie']);
        form.evolved = { maxTier: whole(`${at}/evolved/maxTier`, evolved.maxTier, 1, 4), damage: whole(`${at}/evolved/damage`, evolved.damage, -100, 100),
          trait: whole(`${at}/evolved/trait`, evolved.trait, -100, 100), evasion: whole(`${at}/evolved/evasion`, evolved.evasion, -100, 100) };
        if (evolved.increaseDie !== undefined && flag(evolved.increaseDie, `${at}/evolved/increaseDie`)) form.evolved.increaseDie = true;
      }
      if (input.hybrid !== undefined) {
        const hybrid = object(input.hybrid, `${at}/hybrid`, ['count', 'maxTier', 'advantages', 'features', 'stress']);
        form.hybrid = { count: whole(`${at}/hybrid/count`, hybrid.count, 2, 8), maxTier: whole(`${at}/hybrid/maxTier`, hybrid.maxTier, 1, 4),
          advantages: whole(`${at}/hybrid/advantages`, hybrid.advantages, 0, 32), features: whole(`${at}/hybrid/features`, hybrid.features, 0, 32),
          stress: whole(`${at}/hybrid/stress`, hybrid.stress, 0, 100) };
      }
      return form;
    });
  }

  /** Task J1: v1 `beastformFree` (Puddleduck's Fins): an inventory item with quantity waives the Beastform Stress of these categories. */
  private beastformFree(value: unknown, path: string): Rule {
    if (this.category !== undefined && this.category !== 'items' && this.category !== 'consumables')
      reject(path, 'v1-ambiguous', 'v1 reads beastformFree only from inventory items; remove it');
    const forms = array(value, path).map((form, i) => text(form, `${path}/${i}`));
    if (!forms.length) reject(path, 'v1-shape', 'beastformFree needs at least one Beastform category');
    if (forms.length > 64 || new Set(forms).size !== forms.length) reject(path, 'v1-ambiguous', 'beastformFree lists 1-64 distinct categories');
    return { id: 'beastform-free', trigger: { type: 'passive' }, steps: [{ type: 'formWaiver', group: V1_FORM_GROUP, forms }] };
  }

  /**
   * Task J1: v1's Beastform, Evolution and fixed-Beastform actions (view.ts reaches them after its other action paths, then druid.ts
   * runs the action and adds the form effect). `assumeBeastform` transforms into a category of the class catalog for its `until`;
   * `evolution` asks for the raised trait; a plain `beastform` action's Stress is paid after the choice unless a waiver covers it.
   */
  private transformAction(input: LegacyObject, path: string): { step: Extract<Step, { type: 'transform' }>; waivable: boolean } | undefined {
    const field = ['assumeBeastform', 'evolution', 'beastform'].find(key => input[key] !== undefined);
    if (!field) return undefined;
    for (const other of ['selectAmount', 'hostOwned', 'resourceRoll', 'hopeDice', 'patronDice', 'spendFavor', 'menacingReach', 'target',
      'check', 'chatBenefits', 'actionRoll', 'damage', 'table', 'layerRoll', 'portions', 'shiftStance', 'refocus', 'chatDamage',
      'followUpAction', 'selectedAmount', 'hostRollAction', 'deferSourceUse', 'channel', 'aura', 'summon', 'specialAction',
      'copycat', 'codexSwap', 'channelRawPower', 'chooseEffects', 'helpAlly', 'splendorAction'])
      if (input[other] !== undefined)
        reject(pointer(path, other), 'v1-ambiguous', `v1 handles ${other} on its own path instead of the Beastform transformation; remove one of them`);
    if (input.assumeBeastform !== undefined) {
      if (input.beastform !== undefined || input.evolution !== undefined)
        reject(`${path}/assumeBeastform`, 'v1-ambiguous', 'v1 assumes the fixed Beastform and ignores beastform and evolution beside assumeBeastform; remove one of them');
      const spec = object(input.assumeBeastform, `${path}/assumeBeastform`, ['form', 'until']);
      const form = text(spec.form, `${path}/assumeBeastform/form`);
      if (form.length > 240) reject(`${path}/assumeBeastform/form`, 'v1-bounds', 'Beastform names are at most 240 characters');
      return { waivable: false, step: { type: 'transform', group: V1_FORM_GROUP, label: V1_FORM_LABEL, form, catalog: true,
        ...spec.until !== undefined && { duration: oneOf(spec.until, ['manual', ...WINDOWS], `${path}/assumeBeastform/until`) } } };
    }
    const evolution = input.evolution !== undefined && flag(input.evolution, `${path}/evolution`);
    const beastform = input.beastform !== undefined && flag(input.beastform, `${path}/beastform`);
    if (!evolution && !beastform) reject(`${path}/${field}`, 'v1-ambiguous', `${field}: false does nothing in v1; remove it`);
    return { waivable: !evolution, step: { type: 'transform', group: V1_FORM_GROUP, label: V1_FORM_LABEL, ...evolution && { evolution: true } } };
  }

  /**
   * Task G3h: v1 `surgeResource: <pool>` (Wild Surge). v1 ends the effect, marks a Stress and sets the pool to 0 when the pool is
   * above 6 after a posted roll of the holder (`ArcanaSageRules.finishForms`, with the line "<name> exceeded 6: the form ends and
   * you mark an additional Stress."), and at every rest marks a Stress and sets the pool to 0 before the rest expires it
   * (`applyRest`, with the line "<name> ends at rest: mark an additional Stress."). The effect lasts only while the pool is at most 6
   * (`while`) and its two `effect.expired` rules are those consequences: cause "lifecycle" with the pool above 6, cause "duration".
   */
  private surge(input: LegacyObject, path: string, name: string, whiles: string[]): { id: string; path: string; rules: Rule[] } | undefined {
    if (input.surgeResource === undefined) return undefined;
    const at = `${path}/surgeResource`;
    const id = identifier(input.surgeResource, at);
    if (CORE.some(track => track === id.toLowerCase()))
      reject(at, 'v1-ambiguous', `v1 reads "${id}" from the custom resources map, not the core track; use a custom pool`);
    const pool = `resources[${JSON.stringify(id)}]`;
    whiles.push(`${pool} <= 6`);
    const consequence = (line: string): Step[] => [{ type: 'report', text: line.replace(/[{}]/g, brace => brace + brace) },
      { type: 'change', resource: { track: 'stress' }, operation: 'mark', amount: 1 },
      { type: 'change', resource: { resource: id }, operation: 'set', amount: 0 }];
    return { id, path: at, rules: [
      { id: 'surge-exceeded', trigger: { type: 'event', event: 'effect.expired' },
        condition: formula(`event.effect.cause == "lifecycle" && ${pool} > 6`),
        steps: consequence(`${name} exceeded 6: the form ends and you mark an additional Stress.`) },
      { id: 'surge-rest', trigger: { type: 'event', event: 'effect.expired' }, condition: formula('event.effect.cause == "duration"'),
        steps: consequence(`${name} ends at rest: mark an additional Stress.`) },
    ] };
  }

  /**
   * Task H1: v1 `deathrun` (multi-target dice, Deathrun). v1's host rolls the first weapon damage roll of the run with one more
   * Proficiency die (its Proficiency floored at 0, not 1), stores it on the effect, and every later damage roll of the run reuses
   * it without a die the player removes, until one die is left; the effect counter counts the damage rolls. The `deathrun`
   * option becomes an optional before-roll damage rule offered until the first roll (`state.counter == 0`) with
   * `outgoingDamage {proficiency: 1, minimumProficiency: 0}`; its option tag marks that roll and the weapon dice it scales. The run
   * then lives in the chat: a "Continue" after-roll rule on a roll carrying the tag posts it again without one chosen weapon die
   * (`repostRoll`), an automatic rule ends a run whose roll has at most one weapon die, and the source's `deathrunResult`
   * triggers (collected by `convert`) become "End" after-roll rules of the effect.
   */
  private deathrunRun(input: LegacyObject, automation: LegacyObject, path: string, name: string): Rule[] {
    if (input.counter === undefined)
      reject(`${path}/deathrun`, 'v1-ambiguous', 'v1 counts the damage rolls of a Deathrun on the effect counter; give the effect a counter');
    const options = Array.isArray(input.rollOptions) ? input.rollOptions : [];
    const runs = options.flatMap((option, i) => isObject(option) && option.deathrun !== undefined
      && flag(option.deathrun, `${path}/rollOptions/${i}/deathrun`) ? [{ option, i }] : []);
    if (runs.length !== 1)
      reject(`${path}/deathrun`, 'v1-ambiguous', 'v1 runs a Deathrun through exactly one damage roll option with deathrun');
    const at = `${path}/rollOptions/${runs[0].i}`;
    const option = object(runs[0].option, at, ['id', 'label', 'texts', 'description', 'roll', 'weapon', 'defaultOn', 'deathrun', 'hostOwned']);
    if (option.roll !== 'damage') reject(`${at}/roll`, 'v1-ambiguous', 'v1 reads a Deathrun option only on a damage roll');
    if (option.weapon !== 'any') reject(`${at}/weapon`, 'v1-ambiguous', 'v1 runs a Deathrun with any equipped weapon; set weapon to "any"');
    if (option.hostOwned !== undefined) flag(option.hostOwned, `${at}/hostOwned`);
    const id = identifier(option.id, `${at}/id`);
    automation.rollOptions = options.filter((_, i) => i !== runs[0].i);
    if (!(automation.rollOptions as unknown[]).length) delete automation.rollOptions;
    const tag = `optionTag(${JSON.stringify(id)})`;
    const own = formula(`contains(event.roll.tags, ${tag})`);
    const weaponDice = `locals.die.kept && locals.die.option == ${tag}`;
    const end: Step = { type: 'removeEffect', key: name };
    const rules: Rule[] = [{
      id: `option-${id}`, label: text(option.label, `${at}/label`),
      ...option.description !== undefined && { description: text(option.description, `${at}/description`, true) },
      ...option.texts !== undefined && { texts: texts(option.texts, `${at}/texts`) },
      trigger: { type: 'roll', phase: 'before', on: 'damage', activation: 'optional', audience: 'self', scope: 'any',
        ...option.defaultOn !== undefined && { defaultOn: flag(option.defaultOn, `${at}/defaultOn`) } },
      // v1 offers the run's first roll for any weapon damage roll that is not a spell's, while no damage roll used it yet.
      condition: formula('state.counter == 0 && event.roll.weapon && !contains(event.roll.tags, "spelldamage")'),
      presentation: { mergeRollModifier: true, optionId: id },
      steps: [{ type: 'rollModifier', value: 0 }, { type: 'outgoingDamage', proficiency: 1, minimumProficiency: 0 },
        { type: 'setState', state: 'counter', value: formula('state.counter + 1') }],
    }, {
      // v1 ends an exhausted run (one weapon die left) before the next weapon damage roll; v2 ends it with that roll.
      id: `option-${id}-exhausted`, label: `End ${name}`,
      trigger: { type: 'roll', phase: 'after', on: 'damage', activation: 'automatic', audience: 'self', repeatable: true },
      condition: own,
      presentation: { noReport: true },
      steps: [
        { type: 'forEach', collection: formula('event.roll.dice'), item: 'die', maxIterations: 1000, steps: [],
          collect: formula(`${weaponDice} ? 1 : 0`), as: 'weaponDice' },
        { type: 'branch', condition: formula('sum(results.weaponDice) <= 1'), then: [structuredClone(end)] },
      ],
    }, {
      id: `option-${id}-continue`, label: `Continue ${name}`,
      trigger: { type: 'roll', phase: 'after', on: 'damage', activation: 'optional', audience: 'self', section: 'feature' },
      condition: structuredClone(own),
      // The new roll in chat is the record, as v1's continued roll was.
      presentation: { noReport: true },
      steps: [
        { type: 'repostRoll', where: formula('die.kept && die.option == ' + tag), count: 1,
          prompt: 'Remove one die from the first damage roll',
          consequence: 'Removed one chosen weapon die; reused the remaining first-roll damage.',
          unavailable: 'That die was already removed or {source} has no more targets.', as: 'left' },
        { type: 'setState', state: 'counter', value: formula('state.counter + 1') },
        { type: 'branch', condition: formula('results.left <= 1'), then: [structuredClone(end)] },
      ],
    }];
    for (const entry of this.runEnders) {
      const trigger = object(entry.trigger, entry.path, ['id', 'label', 'texts', 'description', 'on', 'deathrunResult', 'endEffect', 'rollSection', 'hostOwned']);
      if (text(trigger.endEffect, `${entry.path}/endEffect`) !== name) continue;
      entry.consumed = true;
      if (trigger.on !== 'damage') reject(`${entry.path}/on`, 'v1-ambiguous', 'v1 offers a Deathrun result trigger only on a damage roll');
      if (trigger.hostOwned !== undefined) flag(trigger.hostOwned, `${entry.path}/hostOwned`);
      const legacyId = identifier(trigger.id, `${entry.path}/id`);
      rules.push({ id: `trigger-${legacyId}`, label: text(trigger.label, `${entry.path}/label`),
        ...trigger.description !== undefined && { description: text(trigger.description, `${entry.path}/description`, true) },
        ...trigger.texts !== undefined && { texts: texts(trigger.texts, `${entry.path}/texts`) },
        trigger: { type: 'roll', phase: 'after', on: 'damage', activation: 'optional', audience: 'self',
          ...trigger.rollSection !== undefined && { section: oneOf(trigger.rollSection, ['result', 'feature', 'other'], `${entry.path}/rollSection`) } },
        condition: structuredClone(own), steps: [structuredClone(end)] });
    }
    return rules;
  }

  /**
   * Task G3h: v1 `equipEffect` (armor only: `ArmorFeatureRules.normalize` reads the equipped armor's automation on every saved
   * sheet change). When the armor becomes the equipped armor (a different armor, or none, was equipped before) v1 adds the
   * effect unless the sheet holds an effect of that name; while another armor or none is equipped it removes the effect it
   * added. These become two host-applied watch rules on `equipped("armor", source.id)`: on `enter` a literal `applyEffect`
   * (stacking `stack`, as v1 appends) unless `hasEffect(<name>)`, on `exit` a literal `removeEffect` of the effect's key that
   * removes only the effects this armor applied (`fromSource`), as v1 removes only its own.
   */
  private equipEffect(value: unknown, path: string): Rule[] {
    if (this.category !== 'armor') reject(path, 'v1-ambiguous', 'v1 applies equipEffect only from the equipped armor; remove it');
    const effect: Effect = { ...this.effect(value, path), stacking: 'stack' };
    const equipped = formula('equipped("armor", source.id)');
    return [
      { id: 'equip-effect', trigger: { type: 'watch', condition: equipped, edge: 'enter' },
        condition: formula(`!hasEffect(${JSON.stringify(effect.key)})`), steps: [{ type: 'applyEffect', effect }] },
      { id: 'unequip-effect', trigger: { type: 'watch', condition: structuredClone(equipped), edge: 'exit' },
        steps: [{ type: 'removeEffect', key: effect.key, fromSource: true }] },
    ];
  }

  /**
   * Task K5: v1 `armorHalfEffect`, `armorFullHeldEffect` and `armorFullEffect` (armor only; `ArmorFeatureRules.normalize` on every
   * saved sheet change). All three become host-applied watch rules (the G3h producer) on the equipped armor's Armor track:
   * - Half (Beacon of Despair): the effect is kept while at least half of the Armor Slots are marked (`marked * 2 >= max`, v1's
   *   `on >= (slots + 1) / 2`): `enter` applies it, `exit` removes the one this armor applied.
   * - FullHeld (Reinforced): the same while every Armor Slot is marked.
   * - Full (Last Bastion): applied when the track becomes full (unless an effect of that name is held, so ending it early while
   *   full does not recreate it) and removed when the armor stops being the equipped armor.
   * Each condition includes `equipped("armor", source.id)`, so equipping a full armor enters and unequipping exits. Every enter
   * rule applies only unless an effect of that name is held, so an effect v1 added before the entry became v2 is never doubled.
   */
  private armorStateEffect(key: 'armorHalfEffect' | 'armorFullHeldEffect' | 'armorFullEffect', value: unknown, path: string): Rule[] {
    if (this.category !== 'armor') reject(path, 'v1-ambiguous', `v1 applies ${key} only from the equipped armor; remove it`);
    const effect: Effect = { ...this.effect(value, path), stacking: 'stack' };
    const marked = key === 'armorHalfEffect' ? 'actor.tracks.armor.marked * 2 >= actor.tracks.armor.max'
      : 'actor.tracks.armor.marked >= actor.tracks.armor.max';
    const when = () => formula(`equipped("armor", source.id) && actor.tracks.armor.max > 0 && ${marked}`);
    const id = key === 'armorHalfEffect' ? 'armor-half' : key === 'armorFullHeldEffect' ? 'armor-full-held' : 'armor-full';
    const apply: Rule = { id: `${id}-enter`, trigger: { type: 'watch', condition: when(), edge: 'enter' },
      condition: formula(`!hasEffect(${JSON.stringify(effect.key)})`),
      steps: [{ type: 'applyEffect', effect }] };
    const gone = key === 'armorFullEffect' ? formula('equipped("armor", source.id)') : when();
    const remove: Rule = { id: `${id}-exit`, trigger: { type: 'watch', condition: gone, edge: 'exit' },
      steps: [{ type: 'removeEffect', key: effect.key, fromSource: true }] };
    return [apply, remove];
  }

  /**
   * Task K9: v1 `zeroHopeClearArmor: n` (armor only, Last Light Engine; `ArmorFeatureRules.normalize` on every saved sheet change):
   * when a change takes the character's Hope from above 0 to 0 while the same armor was equipped before and after it, v1 clears n
   * marked Armor Slots (never below 0). A host-applied watch rule: `enter` on `actor.tracks.hope.current == 0`, `given` the armor is
   * equipped in both states (v1 `sameArmor`, so equipping it at 0 Hope, a first save or a new sheet never clears), with a literal
   * `change clear` of the Armor track, which the host applies to every Hope drop it saves, whoever made it.
   */
  private zeroHopeClearArmor(value: unknown, path: string): Rule[] {
    if (this.category !== 'armor') reject(path, 'v1-ambiguous', 'v1 clears Armor at zero Hope only from the equipped armor; remove it');
    const amount = numeric(value, path);
    if (!Number.isInteger(amount) || amount < 0 || amount > 100) reject(path, 'v1-bounds', 'zeroHopeClearArmor must be a whole number from 0 to 100');
    // v1 clears nothing for 0.
    if (amount === 0) return [];
    return [{ id: 'zero-hope-clear-armor', trigger: { type: 'watch', condition: formula('actor.tracks.hope.current == 0'), edge: 'enter',
      given: formula('equipped("armor", source.id)') },
      steps: [{ type: 'change', resource: { track: 'armor' }, operation: 'clear', amount }] }];
  }

  /**
   * Task Z4: v1 `overflowHope` (Overflowing): every Armor clear of the character that asks for more slots than are marked gains that
   * much Hope (up to the Hope slots) from the equipped armor (engine.ts `armorOverflowHope`, the host's `armorOverflowHope` and its
   * damage rewards). It becomes the armor's `armor.cleared` rule, which every Armor clear runs: `event.armor.requested >
   * event.armor.cleared` gains the Hope. v1 reads it from the equipped armor only; 0 gains nothing.
   */
  private overflowHope(value: unknown, path: string): Rule[] {
    if (this.category !== 'armor' || this.effectContext)
      reject(path, 'v1-ambiguous', 'v1 gains Overflowing Hope only from the equipped armor; remove it');
    const amount = numeric(value, path);
    // The browser gains a negative amount as a loss and the host ignores it, so only whole amounts from 0 have one meaning.
    if (!Number.isInteger(amount) || amount < 0 || amount > 100) reject(path, 'v1-bounds', 'overflowHope must be a whole number from 0 to 100');
    if (amount === 0) return [];
    return [{ id: 'overflow-hope', trigger: { type: 'event', event: 'armor.cleared' },
      condition: formula('event.armor.requested > event.armor.cleared'),
      steps: [{ type: 'change', resource: { track: 'hope' }, operation: 'gain', amount }] }];
  }

  /**
   * Task I3: v1 `EffectDef.group`. The browser's `addEffect` first removes every effect of the same group that is not DM-managed,
   * whatever its name or source, which v2's `Effect.group` does. v1's host applies an action's effect steps (`applyFeatureSteps`)
   * without reading the group, so a grouped effect a host-run action applies is not converted.
   */
  private effectGroup(value: unknown, path: string): string {
    if (this.hostRun)
      reject(path, 'v1-host-stacking', "v1's host applies an effect step without its group, which v2 always honors; a host-run action's grouped effect is not converted");
    return identifier(value, path);
  }

  /**
   * Browser self actions (`addEffect`) replace any same-named effect that is not DM-managed, whatever its source and
   * `unique`; host-run actions (`applyFeatureSteps`) replace by name only for `unique` effects and otherwise only
   * those of the same source actor and source.
   */
  /**
   * Task K8: v1's host removes, before a host-run action applies an `exclusiveSource` or `endOnSourceSevere` effect, every effect of
   * that caster and source from every character (`removeSevereEffectsFromSource`): stacking `replaceSourceEverywhere`. v1's browser
   * reads neither field, so outside a host-run action `exclusiveSource` does nothing.
   */
  private exclusive(input: LegacyObject, path: string): boolean {
    const exclusive = input.exclusiveSource !== undefined && flag(input.exclusiveSource, `${path}/exclusiveSource`);
    if (input.exclusiveSource !== undefined && !exclusive)
      reject(`${path}/exclusiveSource`, 'v1-ambiguous', 'exclusiveSource is only read when true; remove it');
    if (exclusive && !this.sweep)
      reject(`${path}/exclusiveSource`, 'v1-ambiguous', "v1 reads exclusiveSource only on an effect its host's feature action applies (a host-run action or a roll trigger with a target); remove it");
    if (exclusive && input.group !== undefined)
      reject(`${path}/exclusiveSource`, 'v1-host-stacking', "v1's host applies an effect step without its group; a grouped exclusiveSource effect is not converted");
    const severe = input.endOnSourceSevere !== undefined && flag(input.endOnSourceSevere, `${path}/endOnSourceSevere`);
    // A claimed benefit or Spellcast success the host applies without its feature action's sweep keeps holder-only stacking.
    if (severe && this.hostRun && !this.sweep)
      reject(`${path}/endOnSourceSevere`, 'v1-host-stacking', "v1's host applies this endOnSourceSevere effect with holder-only stacking outside its feature action, which v2 does not distinguish; it is not converted");
    return exclusive || this.sweep && severe;
  }

  private stacking(input: LegacyObject, path: string): Effect['stacking'] {
    const unique = input.unique !== undefined && flag(input.unique, `${path}/unique`);
    return !this.hostRun || unique ? 'replaceKey' : 'replaceSource';
  }

  /**
   * Task Z1: v1 `linkedTokenResource` (InvisibilityEffects): the effect lasts while the caster's token pool (a pool of this source)
   * holds tokens, and its `spend-token` action roll option (v1's host reads that option by ID, `spendSelected`) spends one of the
   * caster's tokens with the holder's roll. The effect binds the caster's pool (`bindPool {actor: "source"}`), the option gets that
   * cost and the effect a `while` on it (in `effect`). v1's host keeps the pool only for an effect its feature action gives a chosen
   * character (the cast trigger's target, `prepareCast`).
   */
  private linkedTokens(input: LegacyObject, automation: LegacyObject, path: string): { id: string; label: string } {
    const at = `${path}/linkedTokenResource`;
    if (!this.sweep)
      reject(at, 'v1-ambiguous', "v1's host keeps a linked token pool only for the effect its targeted feature action gives a character; remove linkedTokenResource");
    const id = identifier(input.linkedTokenResource, at);
    const label = this.resourceLabels.get(id);
    if (label === undefined) reject(at, 'v1-reference', `v1 spends the caster's own pool "${id}"; declare it in this automation's resources`);
    const options = Array.isArray(input.rollOptions) ? input.rollOptions : [];
    const spending = options.filter(option => isObject(option) && option.id === 'spend-token');
    if (spending.length !== 1)
      reject(`${path}/rollOptions`, 'v1-ambiguous', "v1 spends a linked token only through the effect's one roll option spend-token");
    const option = spending[0] as LegacyObject;
    if (option.roll !== 'action' || option.cost !== undefined || option.uses !== undefined)
      reject(`${path}/rollOptions/${options.indexOf(option)}`, 'v1-ambiguous',
        "v1 spends one linked token on a Duality action roll with the option spend-token, which has no cost or uses of its own; set roll \"action\" and remove cost and uses");
    automation.rollOptions = options.map(item => item === option ? { ...option, cost: { [id]: 1 } } : item);
    return { id, label };
  }

  /**
   * Task Z1: the steps v1's host runs before it applies a `linkedTokenResource` effect to the chosen character
   * (`InvisibilityEffects.prepareCast`): the caster's token pool is set to its Spellcast total (never below 0), reported.
   */
  private linkedTokenPreparation(input: LegacyObject, path: string): Step[] {
    const linked = (Array.isArray(input.steps) ? input.steps : []).flatMap(step => isObject(step) && isObject(step.effect)
      && step.effect.linkedTokenResource !== undefined ? [step.effect.linkedTokenResource] : []);
    if (!linked.length) return [];
    if (linked.length > 1 || input.id !== 'cast')
      reject(`${path}/steps`, 'v1-ambiguous', "v1's host prepares the linked token pool of one effect of its cast trigger (id \"cast\") only");
    const id = identifier(linked[0], `${path}/steps`);
    const label = this.resourceLabels.get(id) ?? id;
    const tokens = formula('max(0, actor.stats.spellcast)');
    return [{ type: 'report', text: `Prepared {tokens} ${label.replace(/[{}]/g, brace => brace + brace)} on the caster's card.`, values: { tokens } },
      { type: 'change', resource: { resource: id }, operation: 'set', amount: tokens }];
  }

  /**
   * Task G3a: v1's effect end and lifetime fields become effect end conditions (`ends`) and a `while` condition, which the
   * effect lifecycle runs (lifecycle.ts, the host's EffectLifecycle). The events are produced where v1 checked the fields:
   * `damage.after` and `hp.marked` where the holder's damage is applied (`event.damage.amount` is 0 for a negated hit,
   * `event.damage.severity` is the final severity), `damage.dealt`, `attack.made` and `action.used` when the holder's roll is
   * posted. A roll option of the effect with `preserveEffect` naming the effect keeps it on `damage.dealt`, and
   * `maintainOnAction` names the option that keeps it on `action.used` (`unlessOption`, matched by the roll's option tag).
   */
  private lifecycle(input: LegacyObject, path: string, name: string): {
    ends: NonNullable<Effect['ends']>; while: string[]; tokenResource?: { id: string; path: string } } {
    const ends: NonNullable<Effect['ends']> = [];
    const whiles: string[] = [];
    const preserving = (Array.isArray(input.rollOptions) ? input.rollOptions : []).flatMap((option, i) => {
      if (!isObject(option) || option.preserveEffect === undefined) return [];
      const at = `${path}/rollOptions/${i}/preserveEffect`;
      if (text(option.preserveEffect, at) !== name)
        reject(at, 'v1-unsupported', 'Only an option of the effect itself can preserve it; preserving another effect needs a cross-source lifecycle binding');
      if (input.endOnDealtDamage === undefined || !flag(input.endOnDealtDamage, `${path}/endOnDealtDamage`))
        reject(at, 'v1-ambiguous', 'v1 reads a roll option\'s preserveEffect only for an effect that ends on dealt damage; remove it');
      return [{ id: identifier(option.id, `${path}/rollOptions/${i}/id`), at }];
    });
    if (preserving.length > 1)
      reject(preserving[1].at, 'v1-ambiguous', 'v2 keeps an effect on dealt damage by one of its options; keep one preserving option');
    // Task L2c: the mitigation options of the effect that keep it when the damage would end it (v1 `preserveEffect` keeps an
    // `endOnMarkedHp` effect, `preserveAfterIncomingDamage` an `endAfterIncomingDamage` one); `mitigation` checks the name.
    const keeping = (field: 'preserveEffect' | 'preserveAfterIncomingDamage', end: 'endOnMarkedHp' | 'endAfterIncomingDamage') => {
      const found = (Array.isArray(input.mitigation) ? input.mitigation : []).flatMap((option, i) => {
        if (!isObject(option) || option[field] === undefined) return [];
        const at = `${path}/mitigation/${i}/${field}`;
        if (input[end] === undefined || !flag(input[end], `${path}/${end}`))
          reject(at, 'v1-ambiguous', `v1 reads a mitigation option's ${field} only for an effect with ${end}; remove it`);
        return [{ id: identifier(option.id, `${path}/mitigation/${i}/id`), at }];
      });
      if (found.length > 1) reject(found[1].at, 'v1-ambiguous', `v2 keeps an effect by one of its options; keep one option with ${field}`);
      return found[0]?.id;
    };
    const keepOnHp = keeping('preserveEffect', 'endOnMarkedHp');
    const keepOnDamage = keeping('preserveAfterIncomingDamage', 'endAfterIncomingDamage');
    if (input.endOnDamage !== undefined) {
      const severity = numeric(input.endOnDamage, `${path}/endOnDamage`);
      if (![1, 2, 3, 4].includes(severity)) reject(`${path}/endOnDamage`, 'v1-bounds', 'endOnDamage is a severity from 1 (Minor) to 4 (Massive)');
      ends.push({ event: 'damage.after', when: formula(`event.damage.amount > 0 && event.damage.severity >= ${severity}`) });
    }
    if (input.endAfterIncomingDamage !== undefined && flag(input.endAfterIncomingDamage, `${path}/endAfterIncomingDamage`))
      ends.push({ event: 'damage.after', when: formula('event.damage.amount > 0'), ...keepOnDamage !== undefined && { unlessOption: keepOnDamage } });
    // v1 ends these when damage marks HP (damage.ts); its host also ends endOnMarkedHp when another saved change marks HP
    // without marking Stress (WitchEffects.normalize), but never endOnMarkedHpCount.
    if (input.endOnMarkedHp !== undefined && flag(input.endOnMarkedHp, `${path}/endOnMarkedHp`))
      ends.push({ event: 'hp.marked', when: formula('event.marked.damage || event.marked.stress == 0'),
        ...keepOnHp !== undefined && { unlessOption: keepOnHp } });
    if (input.endOnMarkedHpCount !== undefined) {
      const count = numeric(input.endOnMarkedHpCount, `${path}/endOnMarkedHpCount`);
      if (!Number.isInteger(count) || count < 1 || count > 1000)
        reject(`${path}/endOnMarkedHpCount`, 'v1-bounds', 'endOnMarkedHpCount must be a whole number from 1 to 1000');
      ends.push({ event: 'hp.marked', when: formula(`event.marked.damage && event.marked.count >= ${count}`) });
    }
    if (input.endOnDealtDamage !== undefined && flag(input.endOnDealtDamage, `${path}/endOnDealtDamage`))
      ends.push({ event: 'damage.dealt', ...preserving.length && { unlessOption: preserving[0].id } });
    // Task K2: v1 ends the effect when the actor that applied it takes Severe or Massive damage (the host's damage
    // notification, OnlineSessionServer.removeSourceSevereEffects; the browser for its own unsourced copy). The source's
    // damage.after event carries only the severity: the browser notifies the host of Severe or worse hits only.
    if (input.endOnSourceSevere !== undefined && flag(input.endOnSourceSevere, `${path}/endOnSourceSevere`)) {
      // v1's host also removes, before a host-run action applies the effect again, every effect of that source and caster
      // on any character: the effect's stacking is replaceSourceEverywhere (task K8, `exclusive`).
      ends.push({ event: 'damage.after', actor: 'source', when: formula('event.damage.severity >= 3') });
    }
    if (input.endOnAttack !== undefined && flag(input.endOnAttack, `${path}/endOnAttack`)) ends.push({ event: 'attack.made' });
    if (input.endOnAction !== undefined && flag(input.endOnAction, `${path}/endOnAction`)) ends.push({ event: 'action.used' });
    if (input.maintainOnAction !== undefined) {
      const option = identifier(input.maintainOnAction, `${path}/maintainOnAction`);
      if (!(Array.isArray(input.rollOptions) && input.rollOptions.some(item => isObject(item) && item.id === option)))
        reject(`${path}/maintainOnAction`, 'v1-reference', `The effect has no roll option "${option}" to maintain it`);
      ends.push({ event: 'action.used', unlessOption: option });
    }
    let tokenResource: { id: string; path: string } | undefined;
    if (input.tokenResource !== undefined) {
      const id = identifier(input.tokenResource, `${path}/tokenResource`);
      if (CORE.some(track => track === id.toLowerCase()))
        reject(`${path}/tokenResource`, 'v1-ambiguous', `v1 reads "${id}" from the custom resources map, not the core track; use a custom pool`);
      tokenResource = { id, path: `${path}/tokenResource` };
      whiles.push(`resources[${JSON.stringify(id)}] > 0`);
    }
    if (input.requiresEffect !== undefined) whiles.push(`hasEffect(${JSON.stringify(text(input.requiresEffect, `${path}/requiresEffect`))})`);
    if (input.requiresCompanion !== undefined && flag(input.requiresCompanion, `${path}/requiresCompanion`)) whiles.push('companionAvailable()');
    return { ends, while: whiles, ...tokenResource && { tokenResource } };
  }

  /**
   * Task G3a: v1 `Modifier.consume` on an effect is a prepared bonus. v1 lists it on a matching roll as the effect's row
   * "prepared", ticked, noting "ready - already used up", and removes it from the effect once the roll was sent; the effect
   * ends with its last modifier. It converts to an optional before-roll rule of the effect, on by default, that adds the
   * bonus and removes the effect (`removeEffect` of its own key, committed with the roll's other options after the send).
   * v1 offers it without the modifier's gates, so gated, stat and multiple prepared modifiers, and an effect that keeps other
   * modifiers, are rejected.
   */
  private preparedModifiers(input: LegacyObject, automation: LegacyObject, path: string, name: string): Rule[] {
    if (!Array.isArray(input.modifiers)) return [];
    const prepared = input.modifiers.flatMap((modifier, i) => isObject(modifier) && modifier.consume !== undefined
      && flag(modifier.consume, `${path}/modifiers/${i}/consume`) ? [{ modifier, i }] : []);
    if (!prepared.length) return [];
    if (input.modifiers.length > 1)
      reject(`${path}/modifiers/${prepared[0].i}/consume`, 'v1-ambiguous', 'v1 removes only the used prepared modifier and keeps the effect while others remain; v2 ends the effect, so give the effect a single prepared modifier');
    delete automation.modifiers;
    const { modifier, i } = prepared[0];
    const at = `${path}/modifiers/${i}`;
    const input2 = object(modifier, at, ['roll', 'value', 'dice', 'diceByLevel', 'consume']);
    if (input2.roll === undefined) reject(`${at}/consume`, 'v1-ambiguous', 'v1 offers only a roll modifier as a prepared bonus');
    const on = this.rollTarget(input2.roll, `${at}/roll`);
    if (['any', 'trait', 'duality'].includes(on))
      reject(`${at}/roll`, 'v1-unsupported', 'v1 prepared bonuses require a specific roll or trait target');
    const step: Extract<Step, { type: 'rollModifier' }> = { type: 'rollModifier', value: input2.value === undefined ? 0 : this.amount(input2.value, `${at}/value`) };
    const dice = this.scaledDice(input2, at, false);
    if (dice) step.dice = dice;
    return [{ id: `prepared-${i}`, label: 'prepared', trigger: { type: 'roll', phase: 'before', on, activation: 'optional', defaultOn: true },
      texts: { optionNote: 'ready - already used up' }, presentation: { mergeRollModifier: true, optionId: `prepared-${i}` },
      steps: [step, { type: 'removeEffect', key: name }] }];
  }

  /** Task G3a: v1 `onlineCondition` shows a token condition while the effect lasts; `tokenId` is set by the host only. */
  private tokenCondition(value: unknown, path: string): NonNullable<Effect['onlineCondition']> {
    const input = object(value, path, ['id', 'iconId']);
    const id = identifier(input.id, `${path}/id`);
    if (input.iconId === undefined) return { id };
    return { id, iconId: oneOf(input.iconId, TOKEN_CONDITION_ICONS, `${path}/iconId`) };
  }

  /** v1 `counter {value, max, maxByLevel}`: the value is effect-owned number state; the maximum is derived from the level. */
  private effectCounter(value: unknown, path: string): Extract<Step, { type: 'state' }> {
    const input = object(value, path, ['value', 'max', 'maxByLevel']);
    const initial = numeric(input.value, `${path}/value`);
    const base = numeric(input.max, `${path}/max`);
    if (base < 0) reject(`${path}/max`, 'v1-bounds', 'The counter maximum cannot be negative');
    let max: NumberValue = base;
    if (input.maxByLevel !== undefined) {
      const levels = Object.entries(object(input.maxByLevel, `${path}/maxByLevel`)).map(([key, entry]) => {
        if (!/^(?:[1-9]|10)$/.test(key)) reject(pointer(`${path}/maxByLevel`, key), 'v1-level', 'Expected a level threshold from 1 to 10');
        const amount = numeric(entry, pointer(`${path}/maxByLevel`, key));
        if (amount < 0) reject(pointer(`${path}/maxByLevel`, key), 'v1-bounds', 'The counter maximum cannot be negative');
        return { level: Number(key), amount };
      }).sort((a, b) => a.level - b.level);
      for (const { level, amount } of levels) max = formula(`actor.level >= ${level} ? ${amount} : (${expression(max)})`);
    }
    return { type: 'state', id: 'counter', valueType: 'number', initial, max };
  }

  /**
   * v1 `die`: the Rally-style die is evaluated for the applying actor and substituted for `@die` (`params.die*`).
   * `diceByFeature` follows the host, the only path that resolves `die` today: it matches the caster's own features by
   * name, whereas the browser's `hasFeature` also counts heritage, companion and effect-granted features. `hasFeature`
   * here is the v2 query, so it answers like the browser.
   */
  private effectDie(value: unknown, path: string): Record<string, NumberValue> {
    const input = object(value, path, ['dice', 'diceByLevel', 'diceByFeature']);
    if (input.dice === undefined) reject(`${path}/dice`, 'v1-shape', 'An effect die needs base dice');
    let dice = this.scaledDice(input, path, false)!;
    if (input.diceByFeature !== undefined)
      for (const [feature, entry] of Object.entries(object(input.diceByFeature, `${path}/diceByFeature`)))
        dice = this.conditionalDice(dice, this.dice(entry, pointer(`${path}/diceByFeature`, feature)),
          `hasFeature(${JSON.stringify(feature)})`);
    return { dieCount: dice.count, dieSides: dice.sides, dieBonus: dice.bonus ?? 0 };
  }

  /** v1 offered only the first roll option of a unique effect whose roll target the current roll carries. */
  private uniqueOptions(converted: Automation, input: LegacyObject, path: string): void {
    const options = Array.isArray(input.rollOptions) ? input.rollOptions : [];
    const earlier: string[] = [];
    options.forEach((option, i) => {
      if (!isObject(option)) return;
      const target = text(option.roll, `${path}/rollOptions/${i}/roll`);
      const id = `option-${identifier(option.id, `${path}/rollOptions/${i}/id`)}`;
      const rule = converted.rules.find(item => item.id === id);
      if (!rule) throw new Error(`Unique effect option ${id} was not converted`);
      const gate = [`contains(event.roll.tags, ${JSON.stringify(target)})`,
        ...earlier.map(roll => `!contains(event.roll.tags, ${JSON.stringify(roll)})`)].join(' && ');
      rule.condition = formula(rule.condition === undefined ? gate
        : `(${gate}) && (${typeof rule.condition === 'object' ? rule.condition.expr : String(rule.condition)})`);
      earlier.push(target);
    });
  }

  private steps(value: unknown, path: string, selectedAmount = false): Step[] {
    return array(value, path).flatMap((value, i): Step[] => {
      const at = pointer(path, i);
      const input = object(value, at, ['op', 'resource', 'amount', 'minimumAmount', 'effect', 'fallbackEffect']);
      const op = oneOf(input.op, ['clear', 'gain', 'mark', 'effect'], `${at}/op`);
      // Task G3h: v1 applies the fallback effect instead of the step when no active source defines the step's custom resource
      // (and skips the "Resource unavailable" blocker): the step becomes a branch on hasPool.
      if (input.fallbackEffect !== undefined && op === 'effect')
        reject(`${at}/fallbackEffect`, 'v1-ambiguous', 'An effect step has no resource to fall back from; remove fallbackEffect');
      const fallback = input.fallbackEffect === undefined ? undefined : (steps: Step[]): Step[] => [{ type: 'branch',
        condition: formula(`hasPool(${JSON.stringify(this.customResource(input.resource, `${at}/resource`))})`), then: steps,
        else: [{ type: 'applyEffect', effect: this.effect(input.fallbackEffect, `${at}/fallbackEffect`) }] }];
      if (op === 'effect') {
        for (const field of ['resource', 'amount', 'minimumAmount'])
          if (input[field] !== undefined) reject(pointer(at, field), 'v1-ambiguous', 'Effect steps cannot also change a resource');
        const effect = this.effect(input.effect, `${at}/effect`);
        // Task K8: a unique exclusiveSource effect also replaces any caster's effect of that name on the holder (v1 removes it by
        // name before applying), besides this caster's everywhere (the stacking).
        if (effect.stacking === 'replaceSourceEverywhere' && isObject(input.effect) && input.effect.unique === true)
          return [{ type: 'removeEffect', key: effect.key }, { type: 'applyEffect', effect }];
        return [{ type: 'applyEffect', effect }];
      }
      if (input.effect !== undefined) reject(`${at}/effect`, 'v1-ambiguous', 'Resource steps cannot also apply an effect');
      const resource = this.resource(input.resource, `${at}/resource`, true, ['scars', 'permanentHp']);
      // v1 adds scars and permanently marked HP for both gain and mark (task N2: the core tracks, which are marked), heals
      // scars on clear and ignores clearing permanent HP.
      const ownerless = 'track' in resource && (resource.track === 'scars' || resource.track === 'permanentHp');
      if (ownerless && op === 'clear' && 'track' in resource && resource.track === 'permanentHp')
        reject(`${at}/op`, 'v1-ambiguous', 'v1 ignores clearing permanently marked HP; remove the step');
      if (ownerless && input.amount === 'all')
        reject(`${at}/amount`, 'v1-ambiguous', `v1 reads "all" as 0 for ${input.resource}; use a number`);
      if ('track' in resource && !ownerless && op === 'gain' && resource.track !== 'hope')
        reject(`${at}/op`, 'v1-ambiguous', 'Use mark for HP/Stress/Armor and gain for Hope');
      // Task K6: v1's host clears Hope down to 0 for the actions it applies (applyFeatureSteps), as change clear does.
      if ('track' in resource && resource.track === 'hope' && op !== 'gain' && !(op === 'clear' && this.hostRun))
        reject(`${at}/op`, 'v1-ambiguous', 'This subset gains Hope via steps and spends Hope via cost');
      const operation = ownerless && op === 'gain' ? 'mark' : op;
      let amount: NumberValue | 'all';
      const steps: Step[] = [];
      const minimum = input.minimumAmount === undefined ? 0 : Math.max(0, numeric(input.minimumAmount, `${at}/minimumAmount`));
      if (input.amount === 'all') {
        if (op === 'gain') reject(`${at}/amount`, 'v1-ambiguous', '"all" is only supported for clear or mark');
        amount = 'all';
      } else if (typeof input.amount === 'string' && (/\d*d\d+/i.test(input.amount) || this.effectContext?.die && input.amount === '@die')) {
        const as = `stepRoll${i}`;
        steps.push({ type: 'roll', dice: this.dice(input.amount, `${at}/amount`), as });
        amount = nonnegative(formula(`results.${as}.total`), minimum);
      } else amount = nonnegative(input.amount === undefined ? 1 : this.amount(input.amount, `${at}/amount`, false, selectedAmount), minimum);
      steps.push({ type: 'change', operation, resource, amount });
      return fallback ? fallback(steps) : steps;
    });
  }

  /**
   * v1 `RollOption.effect` (task G2d): selecting the option pays its costs, uses and item and starts the effect; while the effect
   * is active the same row comes back ticked, "active - no cost", with its roll contributions only (v1 skips the blocker, the
   * cost, `steps` and the effect for an `active` selection). It converts to two rules with disjoint conditions: the option itself
   * (gated on the effect being absent, ending in `applyEffect`) and its active variant (gated on the effect, ticked by default,
   * contribution steps only).
   */
  private optionEffect(input: LegacyObject, path: string): { name: string; step: Step; note?: string } {
    for (const field of ['quantity', 'input', 'table', 'check', 'selectAmount', 'resourceRoll', 'hopeDice', 'actionRoll', 'sendRoll',
      'timing', 'damage', 'report', 'uses', 'usesSource', 'costConditions'])
      if (input[field] !== undefined)
        reject(pointer(path, field), 'v1-ambiguous', `v1 starts an option's effect only once and shows it as active afterwards without its ${field}; remove ${field}`);
    const step: Extract<Step, { type: 'applyEffect' }> = { type: 'applyEffect', effect: this.effect(input.effect, `${path}/effect`) };
    // v1 notes "then stays active ..." on the row of an option that costs something, unless the option words its own note, and
    // lists it before the item note, which the surfaces list first.
    const costly = isObject(input.cost) && Object.values(input.cost).some(value => value !== 0);
    const own = isObject(input.texts) && input.texts.optionNote !== undefined;
    if (costly && input.consumeItem !== undefined && flag(input.consumeItem, `${path}/consumeItem`))
      reject(`${path}/consumeItem`, 'v1-ambiguous', 'v1 lists the effect note before the item note on the row, which v2 cannot order; remove the cost or consumeItem');
    return { name: step.effect.name, step, ...(costly && !own && { note: `then stays active ${step.effect.duration === 'scene' ? 'for the scene' : 'as an effect'}` }) };
  }

  /** The option input of an active-effect variant: the contribution fields only (see `optionEffect`). */
  private activeVariant(input: LegacyObject): LegacyObject {
    const variant = { ...input };
    for (const field of ['cost', 'consumeItem', 'steps', 'effect', 'requiresZeroHope', 'minimumHope', 'defaultOn', 'endEffect'])
      delete variant[field];
    // v1 skips the source's uses for an active selection too.
    variant.usesSource = false;
    return variant;
  }

  /**
   * Task K1: the v1 help declarations of a source. `helpAllyDie {die, markedHp?}` (every active source of the helper, v1's host and
   * help dialog) becomes a passive `helpDie` whose rule condition is the marked HP; `helpAllyExperience` (read on loadout cards) a
   * `helpExperiences` marker; `helpAllyEvasion` (read on the active armor, once per scene through the armor's use) a `helpEvasion`
   * marker naming the source counter, whose use the host spends.
   */
  private helpDeclarations(input: LegacyObject, path: string): Rule[] {
    const rules: Rule[] = [];
    if (input.helpAllyDie !== undefined) {
      const at = `${path}/helpAllyDie`;
      // v1 reads it from the sheet's sources (features, cards, gear, beastform features), never from an effect's own automation.
      if (this.effectContext) reject(at, 'v1-ambiguous', "v1 reads helpAllyDie from the helper's sources, not from an effect; remove it");
      const override = object(input.helpAllyDie, at, ['die', 'markedHp']);
      const die = helpDie(override.die, `${at}/die`);
      const marked = override.markedHp === undefined ? 0 : numeric(override.markedHp, `${at}/markedHp`);
      if (!Number.isInteger(marked) || marked < 0 || marked > 1000) reject(`${at}/markedHp`, 'v1-bounds', 'markedHp must be a whole number from 0 to 1000');
      rules.push({ id: 'help-die', trigger: { type: 'passive' }, ...marked > 0 && { condition: formula(`actor.tracks.hp.marked >= ${marked}`) },
        steps: [{ type: 'helpDie', die }] });
    }
    if (input.helpAllyExperience !== undefined && flag(input.helpAllyExperience, `${path}/helpAllyExperience`)) {
      if (this.category !== undefined && this.category !== 'domain-cards' || this.effectContext)
        reject(`${path}/helpAllyExperience`, 'v1-ambiguous', "v1 reads helpAllyExperience only on the helper's loadout cards; remove it");
      rules.push({ id: 'help-experiences', trigger: { type: 'passive' }, steps: [{ type: 'helpExperiences' }] });
    }
    if (input.helpAllyEvasion !== undefined) {
      const at = `${path}/helpAllyEvasion`;
      if (this.category !== undefined && this.category !== 'armor' || this.effectContext)
        reject(at, 'v1-ambiguous', "v1 reads helpAllyEvasion only on the helper's active armor; remove it");
      const amount = numeric(input.helpAllyEvasion, at);
      if (!Number.isInteger(amount) || amount < 1 || amount > 100) reject(at, 'v1-bounds', 'helpAllyEvasion must be a whole number from 1 to 100');
      // v1 gives the Evasion once per scene: it marks the armor's use (its own help action's, or a fixed 1 per scene for any
      // other help), so the armor's uses must be that one use per scene.
      const uses = input.uses === undefined ? undefined : object(input.uses, `${path}/uses`);
      if (!uses || uses.max !== 1 || uses.per !== 'scene' || Object.keys(uses).some(key => key !== 'max' && key !== 'per'))
        reject(at, 'v1-ambiguous', 'v1 gives helpAllyEvasion once per scene through the armor\x27s use; give the armor uses {max: 1, per: "scene"}');
      this.helpEvasion = true;
      rules.push({ id: 'help-evasion', trigger: { type: 'passive' }, steps: [{ type: 'helpEvasion', amount, counter: 'source' }] });
    }
    return rules;
  }

  /**
   * Task K1 (v1 `ActionDef.helpAlly`): the v1 sheet button of a help action opens the core Help an Ally dialog and returns before
   * anything else, and v1's host (`resolveHelpAlly`) pays only the action's `cost`, its own `uses` and the source use
   * (`usesSource`) before it builds the ally's help. So the action's `sendRoll`, `report` and `steps` are never sent, posted or
   * applied: they are documented no-ops here. The rule keeps the cost, uses and availability checks (v1's `actionBlocker`) and ends
   * with a `helpAlly` step; `helpAlly.description` (shown nowhere by v1) is kept as the rule's description. A source with
   * `helpAllyEvasion` defers the source use (the host spends it when it gives the Evasion, as v1 marks the armor use then).
   */
  /**
   * Task I6: v1 `ancestryChoice` (Shapeshifter). v1's sheet button (offered whatever the action's timing, as `actionBlocker` exempts
   * it) and its rest move (downtime timing only) ask an ancestry and one of its features (`ancestry`), or another feature of the
   * current ancestry (`feature`), and replace the ancestry keeping that feature (rules.ts `replaceAncestry`). v2: `choose` steps over
   * the ancestry catalog collections (`ancestries()`, `ancestryFeatures()`), the core-owned `replaceAncestry` step and v1's sheet
   * line "Used a downtime move: <ancestry> - <feature>" (`explicitReport`), as a sheet action rule and, with downtime timing, the
   * same steps as a downtime rule `<id>-downtime`. v1's sheet ignores every other action field while its rest runs them, so they reject.
   */
  private ancestryChoiceAction(value: LegacyObject, path: string): Rule[] {
    const { ancestryChoice, timing, ...rest } = value;
    for (const key of Object.keys(rest))
      if (!['id', 'label', 'description', 'texts'].includes(key))
        reject(pointer(path, key), 'v1-ambiguous', `v1's sheet replaces the ancestry and ignores ${key}, which its rest runs; remove it`);
    const choice = oneOf(ancestryChoice, ['ancestry', 'feature'], `${path}/ancestryChoice`);
    const when = timing === undefined ? 'action' : oneOf(timing, ['action', 'downtime', 'rest'], `${path}/timing`);
    const sheet = this.action(rest, path, 'action');
    const chosen = (as: string) => formula(`coalesce(first(results.${as}), "")`);
    const ancestry = choice === 'ancestry' ? chosen('ancestry') : formula('character.ancestry');
    const steps: Step[] = [
      ...choice === 'ancestry' ? [{ type: 'choose' as const, prompt: 'Ancestry', as: 'ancestry', min: 1, max: 1,
        optionsFrom: { collection: formula('ancestries()'), item: 'ancestry', id: formula('locals.ancestry'), label: formula('locals.ancestry') } }] : [],
      { type: 'choose', prompt: 'Retained ancestry feature', as: 'feature', min: 1, max: 1,
        optionsFrom: { collection: formula(`ancestryFeatures(${ancestry.expr})`), item: 'feature', id: formula('locals.feature'),
          label: formula('locals.feature'),
          // v1's Only Skin Deep offers the features of the current ancestry but the one the character keeps.
          ...choice === 'feature' && { condition: formula('locals.feature != coalesce(character.ancestryFeature, "")') } } },
      { type: 'replaceAncestry', ancestry, feature: chosen('feature') },
      { type: 'report', text: 'Used a downtime move: {ancestry} - {feature}', values: { ancestry, feature: chosen('feature') } },
    ];
    const action: Rule = { ...sheet, trigger: { type: 'action', timing: 'action', visibility: 'sheet' }, steps: [...sheet.steps, ...steps],
      presentation: { ...sheet.presentation, explicitReport: true } };
    if (when !== 'downtime') return [action];
    const id = `${sheet.id}-downtime`;
    if (id.length > 128) reject(`${path}/id`, 'v1-id', 'ID is too long to retain its action namespace in v2');
    if (this.ids.has(id)) reject(`${path}/id`, 'v1-ambiguous', `Duplicate action ID "${id}"`);
    this.ids.add(id);
    return [action, { ...structuredClone(action), id, trigger: { type: 'action', timing: 'downtime', visibility: 'sheet' } }];
  }

  private helpAction(value: LegacyObject, path: string): Rule {
    const { helpAlly, sendRoll: _sendRoll, report: _report, steps: _steps, ...rest } = value;
    for (const key of Object.keys(rest))
      if (!COMMON.includes(key))
        reject(pointer(path, key), 'v1-ambiguous', `v1 opens Help an Ally for this action and ignores ${key}; remove it`);
    const at = `${path}/helpAlly`;
    const help = object(helpAlly, at, ['die', 'spellcastOnly', 'description']);
    // v1 helps with a d6 when the action names no die.
    const die = help.die === undefined ? 6 : helpDie(help.die, `${at}/die`);
    const spellcastOnly = help.spellcastOnly !== undefined && flag(help.spellcastOnly, `${at}/spellcastOnly`);
    const rule = this.action(rest, path, 'action');
    rule.steps.push({ type: 'helpAlly', die, ...spellcastOnly && { spellcastOnly: true } });
    if (help.description !== undefined) {
      if (rule.description !== undefined) reject(`${at}/description`, 'v1-ambiguous', 'The action has a description of its own; remove one of them');
      rule.description = text(help.description, `${at}/description`, true);
    }
    const sourceUse = rule.steps.find((step): step is Extract<Step, { type: 'use' }> => step.type === 'use' && step.counter === 'source');
    if (this.helpEvasion && sourceUse) {
      // v1 marks the armor use with its own help action and gives the Evasion only when that help cost Hope.
      const cost = isObject(rest.cost) ? rest.cost.hope : undefined;
      if (typeof cost !== 'number' || cost <= 0)
        reject(`${path}/cost`, 'v1-ambiguous', 'v1 spends the armor\x27s use without giving the Evasion when its help costs no Hope; give the action a Hope cost or set usesSource to false');
      sourceUse.deferred = true;
    }
    return rule;
  }

  /**
   * Task RD1: v1 `downtime` of a downtime action becomes the rule's `restConfig` (the rest kind it is offered in, its own slot, its
   * result table, the consumable the host crafts or the host's forage roll), read by the rest resolution (rest.ts), and a consumed
   * item becomes a trailing `consumeItem` step (a consumable already consumes one: v1 consumes once). See "Rest and downtime
   * actions (RD1)" in docs/AUTOMATION_V2_SCHEMA.md.
   */
  private downtime(value: unknown, path: string, rule: Rule, afterRefresh = false): void {
    if (rule.trigger.type !== 'action' || rule.trigger.timing !== 'downtime')
      reject(path, 'v1-ambiguous', 'v1 reads downtime only on an action with downtime timing (the rest dialog lists no other); remove it');
    const input = object(value, path, ['rest', 'additional', 'consumeItem', 'craft', 'table']);
    const config: Extract<Step, { type: 'restConfig' }> = { type: 'restConfig' };
    if (input.rest !== undefined) config.rest = oneOf(input.rest, ['short', 'long'], `${path}/rest`);
    if (input.additional !== undefined && flag(input.additional, `${path}/additional`)) config.additional = true;
    // Task J5: v1 brews the mutagens of the rest after its changes (rest.ts), which the declaration `afterRefresh` keeps.
    if (afterRefresh) config.afterRefresh = true;
    if (input.craft !== undefined) {
      config.craft = identifier(input.craft, `${path}/craft`);
      if (this.category !== 'items' && this.category !== 'consumables')
        reject(`${path}/craft`, 'v1-ambiguous', 'v1\'s host crafts only from an inventory recipe; only an item can carry it');
    }
    if (input.table !== undefined) {
      const at = `${path}/table`;
      const table = object(input.table, at, ['expression', 'outcomes', 'repeat', 'forage']);
      const outcomes = array(table.outcomes, `${at}/outcomes`).map((outcome, i) => text(outcome, `${at}/outcomes/${i}`));
      if (!outcomes.length || outcomes.length > 100) reject(`${at}/outcomes`, 'v1-bounds', 'A downtime table has 1 to 100 outcomes');
      text(table.expression, `${at}/expression`);
      if (table.forage !== undefined && flag(table.forage, `${at}/forage`)) {
        // v1's host rolls the forage with its own consumables; the browser reads neither the dice nor the outcome texts.
        if (this.category !== 'domain-cards')
          reject(`${at}/forage`, 'v1-ambiguous', 'v1\'s host forages only for a loadout card; only a domain card can carry it');
        if (table.repeat !== undefined) reject(`${at}/repeat`, 'v1-ambiguous', 'v1\'s host forages once; remove repeat');
        if (config.craft !== undefined) reject(`${at}/forage`, 'v1-ambiguous', 'v1 adds the crafted consumable and forages; keep one of them');
        config.forage = true;
      } else {
        if (config.craft !== undefined) reject(`${at}`, 'v1-ambiguous', 'v1 adds the crafted consumable and rolls the table; keep one of them');
        config.table = { dice: this.tableDice(table.expression, `${at}/expression`), outcomes,
          ...table.repeat !== undefined && { repeat: this.tableDice(table.repeat, `${at}/repeat`) } };
      }
    }
    if (input.consumeItem !== undefined && flag(input.consumeItem, `${path}/consumeItem`) && !rule.steps.some(step => step.type === 'consumeItem')) {
      if (this.category !== 'items' && this.category !== 'consumables')
        reject(`${path}/consumeItem`, 'v1-ambiguous', 'Only an inventory source can consume its own stock');
      rule.steps.push({ type: 'consumeItem', amount: 1 });
    }
    if (Object.keys(config).length > 1) rule.steps.unshift(config);
  }

  /** Task RD1: a downtime table's dice text (`NdS`, an optional `+N`, `-N` or `+@value`), as v1's rest evaluates it. */
  private tableDice(value: unknown, path: string): Dice {
    const input = text(value, path).replace(/\s/g, '');
    const match = /^(\d*)d(\d+)(?:([+-])(\d+|@[\w-]+))?$/i.exec(input);
    if (!match) reject(path, 'v1-dice', 'A downtime table rolls a single NdS pool with an optional +N, -N or +@value');
    const count = Number(match[1] || 1);
    const sides = Number(match[2]);
    if (count < 1 || count > 100 || sides < 2 || sides > 1000) reject(path, 'v1-dice', 'A downtime table rolls 1-100 dice of 2-1000 sides');
    if (match[3] === undefined) return { count, sides };
    const bonus = match[4].startsWith('@') ? this.amount(`${match[3]}${match[4]}`, path) : Number(`${match[3]}${match[4]}`);
    return { count, sides, bonus };
  }

  /**
   * Task RD1: v1 `Automation.rest`. `extraMoves` and `longMovesInShort` become a passive `restConfig`; each of the `passives` (v1
   * `RestBenefit`, a switch of the rest dialog) becomes an optional rule on the rest event at which v1 applies it: `rest.started`
   * (extra moves, before the moves; reroll), `rest.move` (a move benefit, after that move), `rest.completed` (the other benefits,
   * after the moves and before the rest's own resets) or `rest.ended` (v1 `noRecovery`, after the resets). Task RD2: each of the
   * `modifiers` (v1 `RestMoveModifier`, always on) becomes an automatic rule on `rest.move` (see `restModifier`).
   */
  private rest(value: unknown, path: string): Rule[] {
    const input = object(value, path, ['extraMoves', 'longMovesInShort', 'passives', 'modifiers']);
    const rules: Rule[] = [];
    const config: Extract<Step, { type: 'restConfig' }> = { type: 'restConfig' };
    if (input.extraMoves !== undefined) {
      const moves = numeric(input.extraMoves, `${path}/extraMoves`);
      if (!Number.isInteger(moves) || moves < 0 || moves > 16) reject(`${path}/extraMoves`, 'v1-bounds', 'extraMoves must be a whole number from 0 to 16');
      if (moves > 0) config.extraMoves = moves;
    }
    if (input.longMovesInShort !== undefined && flag(input.longMovesInShort, `${path}/longMovesInShort`)) config.longMovesInShort = true;
    if (Object.keys(config).length > 1) rules.push({ id: 'rest-config', trigger: { type: 'passive' }, steps: [config] });
    if (input.passives !== undefined)
      array(input.passives, `${path}/passives`).forEach((benefit, i) => rules.push(this.restBenefit(benefit, `${path}/passives/${i}`)));
    if (input.modifiers !== undefined)
      array(input.modifiers, `${path}/modifiers`).forEach((modifier, i) => rules.push(this.restModifier(modifier, `${path}/modifiers/${i}`, i)));
    return rules;
  }

  /**
   * Task RD2: one v1 `RestMoveModifier`: an automatic rule on `rest.move` whose `restConfig` names the move (and the rest it applies
   * in and its `bonus`) and whose steps run after that move, as v1 runs them (`execute` of a "Rest move benefit"). `target: "ally"`
   * is the condition `event.rest.ally` (v1 applies the modifier only to a move aimed at an ally); `bonus` is then added to the
   * move's total only under it. v1's host clears Armor Slots of the other characters for `repairAllies` and prints `note` as a line
   * of its own; v2's rest runs on the resting character's sheet and reports one line per rule, so both stay v1 (named blockers).
   */
  private restModifier(value: unknown, path: string, index: number): Rule {
    const input = object(value, path, ['repairAllies', 'move', 'rest', 'target', 'bonus', 'steps', 'note']);
    const repair = input.repairAllies === undefined ? 0 : numeric(input.repairAllies, `${path}/repairAllies`);
    if (repair > 0) {
      // Task Z2: v1's host clears up to `repairAllies` Armor Slots of every other active character with a sheet when the resting
      // character takes the move (not aimed at an ally); the rest request carries those operations (cross-actor rest operations).
      if (!Number.isInteger(repair) || repair > 100) reject(`${path}/repairAllies`, 'v1-bounds', 'repairAllies must be a whole number from 1 to 100');
      for (const key of ['target', 'bonus', 'steps', 'note'])
        if (input[key] !== undefined)
          reject(pointer(path, key), 'v1-ambiguous', `v1's host repairs the allies' armor apart from the modifier's ${key}, which its browser applies under another gate; keep ${key} in another modifier`);
      const config: Extract<Step, { type: 'restConfig' }> = { type: 'restConfig', move: text(input.move, `${path}/move`) };
      if (input.rest !== undefined) config.rest = oneOf(input.rest, ['short', 'long'], `${path}/rest`);
      return { id: `rest-modifier-${index}`, label: 'Rest move benefit', trigger: { type: 'event', event: 'rest.move', activation: 'automatic' },
        condition: formula('!event.rest.ally'), steps: [config,
          { type: 'selectTargets', prompt: 'Every other character', all: true, from: 'allActors', includeSelf: false, min: 0, max: 100, as: 'allies' },
          { type: 'forEach', collection: formula('results.allies'), item: 'ally', maxIterations: 100, steps: [
            { type: 'change', resource: { track: 'armor' }, operation: 'clear', amount: repair, target: formula('locals.ally') }] }] };
    }
    if (input.note !== undefined)
      reject(`${path}/note`, 'v1-ambiguous', 'v1 prints a modifier\'s note as a line of its own beside the line of its steps; a v2 rest rule reports one line');
    const config: Extract<Step, { type: 'restConfig' }> = { type: 'restConfig', move: text(input.move, `${path}/move`) };
    if (input.rest !== undefined) config.rest = oneOf(input.rest, ['short', 'long'], `${path}/rest`);
    if (input.target !== undefined) oneOf(input.target, ['ally'], `${path}/target`);
    if (input.bonus !== undefined) {
      const bonus = numeric(input.bonus, `${path}/bonus`);
      if (!Number.isInteger(bonus) || bonus < -100 || bonus > 100) reject(`${path}/bonus`, 'v1-bounds', 'A rest move bonus is a whole number from -100 to 100');
      if (bonus !== 0) config.bonus = bonus;
    }
    if (input.steps === undefined && config.bonus === undefined)
      reject(path, 'v1-ambiguous', 'v1 applies nothing for a modifier without steps or a bonus; remove it');
    const body = this.action({ id: `modifier-${index}`, label: 'Rest move benefit', ...input.steps !== undefined && { steps: input.steps } }, path, 'action');
    return { ...body, id: `rest-modifier-${index}`, trigger: { type: 'event', event: 'rest.move', activation: 'automatic' },
      ...input.target !== undefined && { condition: formula('event.rest.ally') }, steps: [config, ...body.steps] };
  }

  /** Task RD1: one v1 `RestBenefit` (see `rest`). Its cost, uses, steps, table and report convert as an action's do. */
  private restBenefit(value: unknown, path: string): Rule {
    const input = object(value, path, ['id', 'label', 'texts', 'rest', 'move', 'bonus', 'cost', 'costConditions', 'uses', 'steps',
      'condition', 'defaultOn', 'extraMoves', 'reroll', 'table', 'selectAmount', 'confirm', 'report', 'timing', 'chatOnly', 'actionRoll',
      // Task RD2: gates, item use and the fields with a named blocker.
      'minHope', 'consumeItem', 'keepItem', 'usesSource', 'requiresResource', 'resourceEmpty', 'requiresEffect', 'excludesEffect',
      'requiresFeature', 'excludesFeature', 'minimumHope', 'requiresZeroHope', 'loadoutDomain', 'weaponRange', 'weaponRanges',
      'chooseAlly', 'castBeforeRest', 'ancestryChoice', 'hostOwned', 'refreshUses']);
    // Task I6: only a downtime action's move and the sheet button read an ancestry choice; v1's rest ignores a benefit's (inert).
    if (input.ancestryChoice !== undefined)
      reject(`${path}/ancestryChoice`, 'v1-ambiguous', 'v1\'s rest neither offers nor runs the ancestry choice of a rest benefit; remove it');
    // Task Z2: the host pays and grants an ally's benefit in v1's rest request (a cross-actor rest choice), and v1's dialog casts a
    // host action before the rest (a pre-rest cast).
    if (input.chooseAlly !== undefined && flag(input.chooseAlly, `${path}/chooseAlly`)) return this.allyRestBenefit(input, path);
    if (input.hostOwned !== undefined)
      reject(`${path}/hostOwned`, 'v1-ambiguous', 'v1\'s rest reads hostOwned only beside chooseAlly (its host grants the benefit); remove it');
    if (input.castBeforeRest !== undefined) return this.castRestBenefit(input, path);
    const config: Extract<Step, { type: 'restConfig' }> = { type: 'restConfig' };
    if (input.rest !== undefined) config.rest = oneOf(input.rest, ['short', 'long'], `${path}/rest`);
    const extraMoves = input.extraMoves === undefined ? 0 : numeric(input.extraMoves, `${path}/extraMoves`);
    if (!Number.isInteger(extraMoves) || extraMoves < 0 || extraMoves > 16) reject(`${path}/extraMoves`, 'v1-bounds', 'extraMoves must be a whole number from 0 to 16');
    if (extraMoves > 0) config.extraMoves = extraMoves;
    const reroll = input.reroll !== undefined && flag(input.reroll, `${path}/reroll`);
    if (reroll) config.reroll = true;
    const move = input.move === undefined ? undefined : text(input.move, `${path}/move`);
    if (move !== undefined) config.move = move;
    if (input.bonus !== undefined) {
      const bonus = numeric(input.bonus, `${path}/bonus`);
      if (!Number.isInteger(bonus) || bonus < -100 || bonus > 100) reject(`${path}/bonus`, 'v1-bounds', 'A rest move bonus is a whole number from -100 to 100');
      // v1 adds a bonus only to the move the benefit names.
      if (move === undefined) reject(`${path}/bonus`, 'v1-ambiguous', 'v1 reads bonus only beside move; remove it');
      if (bonus !== 0) config.bonus = bonus;
    }
    const condition = input.condition === undefined ? undefined : oneOf(input.condition, ['noRecovery', 'armorMarked', 'noArmorMarked'], `${path}/condition`);
    const defaultOn = input.defaultOn !== undefined && flag(input.defaultOn, `${path}/defaultOn`);
    // v1 applies a benefit at exactly one point of the rest; a combination it applies at two points, or not at all, is ambiguous.
    const points = [extraMoves > 0 && 'extraMoves', move !== undefined && 'move', reroll && 'reroll', condition !== undefined && 'condition']
      .filter((point): point is string => !!point);
    if (points.length > 1) reject(`${path}/${points[1]}`, 'v1-ambiguous', `v1 applies ${points[0]} and ${points[1]} at different points of the rest (or ignores one of them); keep one`);
    if (reroll && ['cost', 'costConditions', 'uses', 'steps', 'table', 'report'].some(key => input[key] !== undefined))
      reject(`${path}/reroll`, 'v1-ambiguous', 'v1 never runs the steps, costs or uses of a reroll benefit; remove them');
    // v1's rest ignores chatOnly, confirm and timing and checks only the selected amount's and Spellcast roll's availability.
    const blockers = this.rollRowBlockers({ chatOnly: input.chatOnly, confirm: input.confirm, selectAmount: input.selectAmount,
      actionRoll: input.actionRoll }, path).sort((a, b) => a.rank - b.rank).map(item => item.step);
    if (input.timing !== undefined) oneOf(input.timing, ['action', 'downtime', 'rest'], `${path}/timing`);
    // Task RD2: v1's actionBlocker hides the benefit for each gate below (leading require steps), reads `usesSource`, and ignores
    // `keepItem` (only the sheet button reads it); `weaponRange(s)` reject as inert, as on any plain action.
    if (input.keepItem !== undefined) flag(input.keepItem, `${path}/keepItem`);
    this.restPath = path;
    let body: Rule;
    try {
      body = this.action(Object.fromEntries(Object.entries({ id: input.id, label: input.label, texts: input.texts, cost: input.cost,
        costConditions: input.costConditions, uses: input.uses, steps: input.steps, table: input.table, report: input.report,
        usesSource: input.usesSource, requiresResource: input.requiresResource, resourceEmpty: input.resourceEmpty,
        requiresEffect: input.requiresEffect, excludesEffect: input.excludesEffect, requiresFeature: input.requiresFeature,
        excludesFeature: input.excludesFeature, minimumHope: input.minimumHope, requiresZeroHope: input.requiresZeroHope,
        loadoutDomain: input.loadoutDomain, weaponRange: input.weaponRange, weaponRanges: input.weaponRanges, refreshUses: input.refreshUses })
        .filter(([, item]) => item !== undefined)), path, 'action');
    } finally { this.restPath = undefined; }
    const legacyId = identifier(input.id, `${path}/id`);
    const id = `rest-${legacyId}`;
    if (this.ids.has(id)) reject(`${path}/id`, 'v1-ambiguous', `Duplicate rest benefit ID "${legacyId}"`);
    this.ids.add(id);
    const event = extraMoves > 0 || reroll ? 'rest.started' : move !== undefined ? 'rest.move'
      : condition === 'noRecovery' ? 'rest.ended' : 'rest.completed';
    // Task RD2: v1 consumes one of the source's item after the benefit's own run (extra-move, move and other benefits; a noRecovery or
    // reroll benefit never consumes) and skips an "other" benefit with a report while the Hope as the rest started is below `minHope`.
    let leading = 0;
    while (body.steps[leading]?.type === 'require') leading++;
    let run: Step[] = body.steps.slice(leading);
    if (input.consumeItem !== undefined && flag(input.consumeItem, `${path}/consumeItem`)) {
      if (this.category !== 'items' && this.category !== 'consumables')
        reject(`${path}/consumeItem`, 'v1-ambiguous', 'Only an inventory source can consume its own stock');
      if (event === 'rest.ended' || reroll)
        reject(`${path}/consumeItem`, 'v1-ambiguous', 'v1 never consumes the item of a noRecovery or reroll benefit; remove consumeItem');
      run = [...run, { type: 'consumeItem', amount: 1 }];
    }
    const minHope = input.minHope === undefined ? 0 : numeric(input.minHope, `${path}/minHope`);
    if (!Number.isInteger(minHope) || minHope < 0 || minHope > 1000) reject(`${path}/minHope`, 'v1-bounds', 'minHope must be a whole number from 0 to 1000');
    if (minHope > 0) {
      if (event !== 'rest.completed')
        reject(`${path}/minHope`, 'v1-ambiguous', 'v1 reads minHope only on a benefit applied after the moves; remove it');
      run = [{ type: 'branch', condition: formula(`event.rest.start.hope >= ${minHope}`), then: run,
        else: [{ type: 'report', text: `requires ${minHope} Hope; skipped.` }] }];
    }
    const rule: Rule = { ...body, id, trigger: { type: 'event', event, activation: 'optional', ...defaultOn && { defaultOn: true } },
      steps: [...Object.keys(config).length > 1 ? [config] : [], ...blockers, ...body.steps.slice(0, leading), ...run] };
    // v1 skips the benefit silently when its condition fails as it applies (the switch is offered whatever the condition).
    if (condition === 'armorMarked') rule.condition = formula('actor.tracks.armor.marked > 0');
    if (condition === 'noArmorMarked') rule.condition = formula('event.rest.start.armor == 0');
    if (condition === 'noRecovery')
      rule.condition = formula('actor.tracks.hp.marked == event.rest.start.hp && actor.tracks.stress.marked == event.rest.start.stress');
    return rule;
  }

  /**
   * Task Z2: a v1 rest benefit with `chooseAlly` (Recovery). v1's browser rest skips it and its host, in the rest request, pays the
   * benefit's cost from the resting character and applies its steps to the ally the dialog chose (`applyFeatureSteps`, host
   * stacking), only in a short rest. v2: an optional `rest.completed` choice that pays the cost, asks for one other character with a
   * sheet (`selectTargets`, answered in the rest dialog) and runs the steps on it; the rest request carries those operations, which
   * the host applies to the ally's saved sheet in the rest's transaction ("Cross-actor rest operations" in the schema reference).
   */
  private allyRestBenefit(input: LegacyObject, path: string): Rule {
    for (const key of Object.keys(input))
      if (!['id', 'label', 'texts', 'rest', 'defaultOn', 'cost', 'steps', 'chooseAlly', 'hostOwned'].includes(key))
        reject(pointer(path, key), 'v1-ambiguous', `v1's host grants an ally benefit with its cost and steps only and ignores ${key}; remove it`);
    if (input.hostOwned !== undefined) flag(input.hostOwned, `${path}/hostOwned`);
    if (input.rest !== 'short')
      reject(`${path}/rest`, 'v1-ambiguous', 'v1\'s host refuses an ally benefit in a long rest; offer it in short rests (rest "short")');
    const defaultOn = input.defaultOn !== undefined && flag(input.defaultOn, `${path}/defaultOn`);
    const legacyId = identifier(input.id, `${path}/id`);
    const id = `rest-${legacyId}`;
    if (this.ids.has(id)) reject(`${path}/id`, 'v1-ambiguous', `Duplicate rest benefit ID "${legacyId}"`);
    this.ids.add(id);
    const body = this.action(Object.fromEntries(Object.entries({ id: input.id, label: input.label, texts: input.texts, cost: input.cost })
      .filter(([, item]) => item !== undefined)), path, 'action');
    const hostRun = this.hostRun;
    this.hostRun = true;
    let steps: Step[];
    try { steps = input.steps === undefined ? [] : this.steps(input.steps, `${path}/steps`); } finally { this.hostRun = hostRun; }
    if (!steps.length) reject(path, 'v1-ambiguous', 'v1\'s host gives the ally nothing without steps; remove the benefit');
    return { ...body, id, trigger: { type: 'event', event: 'rest.completed', activation: 'optional', ...defaultOn && { defaultOn: true } },
      steps: [{ type: 'restConfig', rest: 'short' }, ...body.steps,
        { type: 'selectTargets', prompt: 'Choose an ally', from: 'allActors', includeSelf: false, min: 1, max: 1, as: 'allies' },
        { type: 'forEach', collection: formula('results.allies'), item: 'ally', maxIterations: 1,
          steps: this.retarget(steps, formula('locals.ally'), `${path}/steps`) }] };
  }

  /**
   * Task Z2: a v1 rest benefit with `castBeforeRest` (Safe Haven). While it is on, v1's dialog runs the source's action through its
   * host before the rest, requires the effect the benefit excludes to be held then, and resolves the rest without the benefit (the
   * effect it excludes now hides it; the effect's own rest declaration gives the slot). v2: an optional `rest.started` choice whose
   * `restConfig.cast` names the action rule the dialog runs and commits first; its `extraMoves`, cost and gate only shape the dialog
   * before the cast, as v1's.
   */
  private castRestBenefit(input: LegacyObject, path: string): Rule {
    for (const key of Object.keys(input))
      if (!['id', 'label', 'texts', 'rest', 'defaultOn', 'cost', 'extraMoves', 'castBeforeRest', 'excludesEffect'].includes(key))
        reject(pointer(path, key), 'v1-ambiguous', `v1's dialog casts this benefit's action instead of applying the benefit and ignores ${key}; remove it`);
    if (input.excludesEffect === undefined)
      reject(`${path}/castBeforeRest`, 'v1-ambiguous', 'v1\'s dialog refuses the rest unless the cast grants the effect the benefit excludes; add excludesEffect');
    const config: Extract<Step, { type: 'restConfig' }> = { type: 'restConfig', cast: `action-${identifier(input.castBeforeRest, `${path}/castBeforeRest`)}` };
    if (input.rest !== undefined) config.rest = oneOf(input.rest, ['short', 'long'], `${path}/rest`);
    if (input.extraMoves !== undefined) {
      const moves = numeric(input.extraMoves, `${path}/extraMoves`);
      if (!Number.isInteger(moves) || moves < 0 || moves > 16) reject(`${path}/extraMoves`, 'v1-bounds', 'extraMoves must be a whole number from 0 to 16');
      if (moves > 0) config.extraMoves = moves;
    }
    const defaultOn = input.defaultOn !== undefined && flag(input.defaultOn, `${path}/defaultOn`);
    const legacyId = identifier(input.id, `${path}/id`);
    const id = `rest-${legacyId}`;
    if (this.ids.has(id)) reject(`${path}/id`, 'v1-ambiguous', `Duplicate rest benefit ID "${legacyId}"`);
    this.ids.add(id);
    const body = this.action(Object.fromEntries(Object.entries({ id: input.id, label: input.label, texts: input.texts, cost: input.cost,
      excludesEffect: input.excludesEffect }).filter(([, item]) => item !== undefined)), path, 'action');
    return { ...body, id, trigger: { type: 'event', event: 'rest.started', activation: 'optional', ...defaultOn && { defaultOn: true } },
      steps: [config, ...body.steps] };
  }

  /** Task K9: v1 `Automation.lunarPhases`: each entry's faces (1 to 6, each face once) and the effect a die of those faces gives. */
  private lunarPhaseList(value: unknown, path: string): { faces: number[]; effect: LegacyObject; path: string }[] {
    const seen = new Set<number>();
    const phases = array(value, path).map((item, i) => {
      const at = `${path}/${i}`;
      const phase = object(item, at, ['faces', 'effect']);
      const faces = array(phase.faces, `${at}/faces`).map((face, j) => {
        const n = numeric(face, `${at}/faces/${j}`);
        if (!Number.isInteger(n) || n < 1 || n > 6) reject(`${at}/faces/${j}`, 'v1-bounds', 'A Lunar Phases face is a whole number from 1 to 6');
        if (seen.has(n)) reject(`${at}/faces/${j}`, 'v1-ambiguous', `v1 gives face ${n} the first phase that lists it; list each face once`);
        seen.add(n);
        return n;
      });
      const effect = object(phase.effect, `${at}/effect`);
      for (const field of ['group', 'counter', 'until'])
        if (effect[field] !== undefined) reject(`${at}/effect/${field}`, 'v1-ambiguous', `v1 sets the ${field} of a Lunar Phases effect itself; remove it`);
      return { faces, effect, path: `${at}/effect` };
    });
    // v1 finds the held phase by its group and the next action reads it; v2 reads it by its key (the effect name), so one name.
    if (new Set(phases.map(phase => phase.effect.name)).size > 1)
      reject(path, 'v1-ambiguous', 'v1 reads the held Lunar Phases effect by its group; give every phase effect the same name');
    return phases;
  }

  /**
   * Task K9: v1 `witchAction: "lunarRoll" | "lunarAdvance"` (engine.ts runActionDetailed). The action runs as any sheet action (its
   * cost and uses); `lunarRoll` rolls a d6, `lunarAdvance` takes the held Lunar Phases die one up (a 6 becomes a 1; v1 reads the held
   * effect's counter: `effectState`) and requires a held phase ("Roll your Lunar Phases die first", v1 actionBlocker). The phase of
   * the face is applied as v1 adds it: the source's phase effect with group `lunar-phases`, until the end of the session, and the
   * face as its counter (number state `counter`, at most 6); its line is v1's ("Lunar Phases: rolled N. <text>").
   */
  private lunarAction(value: LegacyObject, path: string): Rule {
    const { witchAction, ...rest } = value;
    const kind = oneOf(witchAction, ['lunarRoll', 'lunarAdvance'] as const, `${path}/witchAction`);
    const phases = this.lunarPhases;
    if (!phases?.length) reject(`${path}/witchAction`, 'v1-reference', 'v1 applies the effect of the source\x27s lunarPhases; add lunarPhases');
    // v1 applies the phase before the action's steps and report and checks its blocker between the other gates; only the plain
    // action fields convert beside it.
    for (const key of Object.keys(rest))
      if (!['id', 'label', 'description', 'texts', 'uses', 'usesSource', 'cost'].includes(key))
        reject(pointer(path, key), 'v1-ambiguous', `v1 runs the Lunar Phases die for this action; ${key} beside it does not convert, so remove it`);
    const rule = this.action(rest, path, 'action');
    const name = text(phases[0].effect.name, `${phases[0].path}/name`);
    if (kind === 'lunarAdvance')
      rule.steps.unshift({ type: 'require', when: formula(`hasEffect(${JSON.stringify(name)})`), unavailable: 'Roll your Lunar Phases die first' });
    rule.steps.push(kind === 'lunarRoll'
      ? { type: 'roll', dice: { count: 1, sides: 6 }, label: 'Lunar Phases', as: 'lunarDie' }
      : { type: 'let', value: formula(`(coalesce(effectState(${JSON.stringify(name)}, "counter"), 0) % 6) + 1`), as: 'lunarDie' });
    const face = kind === 'lunarRoll' ? 'results.lunarDie.total' : 'results.lunarDie';
    const verb = kind === 'lunarRoll' ? 'rolled' : 'increased to';
    for (let n = 1; n <= 6; n++) {
      const phase = phases.find(item => item.faces.includes(n));
      const then: Step[] = phase
        ? [{ type: 'applyEffect', effect: this.effect({ ...structuredClone(phase.effect), group: 'lunar-phases', until: 'session', counter: { value: n, max: 6 } }, phase.path) },
          { type: 'report', text: `Lunar Phases: ${verb} ${n}. ${typeof phase.effect.text === 'string' ? phase.effect.text : ''}`.trim().replace(/[{}]/g, brace => brace + brace) }]
        : [{ type: 'require', when: false, unavailable: `No Lunar Phases effect configured for ${n}.` }];
      rule.steps.push({ type: 'branch', condition: formula(`${face} == ${n}`), then });
    }
    rule.presentation = { ...rule.presentation, explicitReport: true };
    return rule;
  }

  /**
   * Task Z1: v1 `witchAction: "talisman" | "lifeblood"` (v1's host feature action, `OnlineSessionServer.handleFeature`): the action's
   * cost and uses, then (talisman) an amount of Hope from 1 to the Hope held (v1's dialog; "Not enough Hope" below 1), spent and
   * set as the source's token pool `enchanted-talisman`, and the grant effect whose linked effect goes to the holder of the
   * talisman item the host creates (`witchGrant`, see `LINKED_GRANTS`); a new talisman replaces the character's earlier one (v1
   * removes the earlier grant by name). v1's report lines are kept (`explicitReport`).
   */
  private witchItemAction(value: LegacyObject, path: string): Rule {
    const { witchAction, bloodAutomation, ...rest } = value;
    const kind = oneOf(witchAction, ['talisman', 'lifeblood'] as const, `${path}/witchAction`);
    // bloodAutomation is v1's host-capability gate of the button only (task G3e).
    if (bloodAutomation !== undefined) flag(bloodAutomation, `${path}/bloodAutomation`);
    for (const key of Object.keys(rest))
      if (!['id', 'label', 'description', 'texts', 'uses', 'usesSource', 'cost'].includes(key))
        reject(pointer(path, key), 'v1-ambiguous', `v1's host creates the ${kind} item for this action and ignores ${key}; remove it`);
    if (kind === 'talisman' && !this.resources.has('enchanted-talisman'))
      reject(`${path}/witchAction`, 'v1-reference', 'v1 stores the talisman\'s tokens in the source\'s pool "enchanted-talisman"; declare it in resources');
    const rule = this.action(rest, path, 'action');
    const marker = (name: string, until: string, extra: LegacyObject = {}) =>
      this.effect({ name, kind: 'buff', until, witchGrant: kind, ...extra }, `${path}/witchAction`);
    if (kind === 'talisman') {
      rule.steps.push(
        { type: 'requestAmount', prompt: 'Hope to spend', min: 1, max: formula('actor.tracks.hope.current'), maxLimit: 1000, as: 'amount',
          unavailable: 'Not enough Hope', submit: 'Imbue talisman' },
        { type: 'spend', resource: { track: 'hope' }, amount: formula('results.amount') },
        { type: 'change', resource: { resource: 'enchanted-talisman' }, operation: 'set', amount: formula('results.amount') },
        { type: 'applyEffect', effect: marker('Enchanted Talisman source', 'rest', { tokenResource: 'enchanted-talisman' }) },
        { type: 'report', text: 'Spent {amount} Hope to create an Enchanted Talisman with {amount} {tokens}.',
          values: { amount: formula('results.amount'), ...countedNoun('token', 'tokens', 'results.amount', 'tokens').values } });
    } else {
      rule.steps.push(
        { type: 'applyEffect', effect: marker('Lifeblood Talisman source', 'manual') },
        { type: 'report', text: 'Created a Lifeblood Talisman. Give it from Loot to transfer its protection.' });
    }
    rule.presentation = { ...rule.presentation, explicitReport: true };
    return rule;
  }

  private action(value: unknown, path: string, kind: 'action' | 'option' | 'trigger', active?: { name: string }): Rule {
    if (kind === 'action' && isObject(value) && value.helpAlly !== undefined) return this.helpAction(value, path);
    if (kind === 'action' && isObject(value) && (value.witchAction === 'lunarRoll' || value.witchAction === 'lunarAdvance'))
      return this.lunarAction(value, path);
    if (kind === 'action' && isObject(value) && (value.witchAction === 'talisman' || value.witchAction === 'lifeblood'))
      return this.witchItemAction(value, path);
    // Task RD4: v1's sheet routes a death-move action to the death-move dialog before it reads any other field.
    if (kind === 'action' && isObject(value) && value.deathMove !== undefined) return this.deathMoveAction(value, path);
    if (kind !== 'action' && isObject(value) && value.deathMove !== undefined)
      reject(`${path}/deathMove`, 'v1-ambiguous', 'v1 reads deathMove only on a sheet action; remove it');
    const extra = kind === 'action' ? ['timing', 'chatOnly', 'keepItem', 'weaponRange', 'weaponRanges', 'downtime',
      'table', 'selectAmount', 'actionRoll', 'confirm', 'costConditions', 'magicOnly', 'sendRoll', 'resourceRoll', 'hopeDice', 'damage', 'check',
      'shiftStance', 'refocus', 'hostOwned', 'hostRollAction', 'deferSourceUse', 'followUpAction', 'chatDamage', 'portions', 'layerRoll', 'selectedAmount',
      // Task G3e: the sheet action's own effect end, effect toggle and the Blood host-capability flag.
      'endEffect', 'toggleEffect', 'bloodAutomation',
      // Task G3b2: chat benefits and their invitation fields (task K9: a claim limit from the selected amount).
      'chatBenefits', 'allowSourceOwner', 'chatBenefitLimit', 'excludeSourceActor', 'benefitsPerAmount',
      // Task I2: the Warlock's Patron Dice and Favor spending.
      'patronDice', 'spendFavor',
      // Task I5: the special card actions v1's host resolves by kind.
      'specialAction',
      // Task I7: the Druid's channel and aura actions and the Warlock's Menacing Reach.
      'channel', 'aura', 'menacingReach',
      // Task J0: summon Entities into the circles the sheet's `entity` sources unlock.
      'summon',
      // Task J3: Copycat's card borrowing.
      'copycat',
      // Task J4: card vaulting (the Codex swap, Channel Raw Power) and chosen effects (Transcendence).
      'codexSwap', 'channelRawPower', 'chooseEffects',
      // Task J2: companion actions and their availability check.
      'requiresCompanion', 'companion',
      // Task K3: Splendor's host workflow (every kind but one is rejected with its named blocker).
      'splendorAction',
      // Task J1: Beastform, Evolution and an item's fixed Beastform.
      'beastform', 'evolution', 'assumeBeastform',
      // Task J5: Blood Hunter's paired mutagen downtime action.
      'mutagens',
      // Task K7: another party member as the action's target, and Hope given to other characters.
      'target', 'transferHope', 'distributeHope',
      // Task RD4: the Doomsday Potion's rolls.
      'doomsday',
      // Task Z3: roll the source's dice pool.
      'rollDicePool',
      // Task Z2: limited uses refreshed as if after a rest.
      'refreshUses']
      : kind === 'option' ? ['roll', 'value', 'dice', 'diceByLevel', 'defaultOn', 'required', 'weapon', 'consumeItem',
        'advantage', 'ignoreDisadvantage', 'advantageDie', 'hopeDie', 'fearDie', 'traitValue', 'condition', 'excludeRolls',
        'derivedProficiency', 'weaponRange', 'weaponRanges', 'weaponName', 'diceByFeature', 'diceConditions',
        'quantity', 'resourceMultiplier', 'exclusive', 'dieSizes', 'traitChoices', 'chooseTrait', 'input', 'experience', 'effectValue',
        'timing', 'chatOnly', 'table', 'costConditions', 'selectAmount', 'confirm', 'actionRoll', 'magicOnly',
        'proficiency', 'damageDie', 'multiplier', 'magicDamage', 'maximizeDie', 'secondaryWeaponDie', 'hopeDice',
        'linkedDamageTrait', 'linkedDamageMultiplier', 'allResourceDice', 'combo', 'resourceRoll', 'sendRoll', 'check',
        'keepItem', 'effect', 'matchingDice', 'requiresRollOutcome', 'hostOwned', 'expendOn', 'extraHopeDie', 'damage', 'endEffect',
        // Task I4b: dice of a pool (rollModifier.diceResource) and damage dice rerolled below a value (outgoingDamage.rerollBelow).
        'diceResource', 'rerollBelow', 'rerollBelowProficiency',
        // Task J2: the companion's availability check (v1 actionBlocker).
        'requiresCompanion',
        // Task G3a: read by the enclosing effect's lifecycle (`ends[].unlessOption`); the option itself is unchanged.
        ...this.effectContext ? ['preserveEffect'] : []]
        : ['timing', 'chatOnly', 'magicOnly', 'hopeDice', 'on', 'when', 'die', 'matchResource', 'audience', 'automatic', 'criticalOnly', 'failedOnly', 'successIfKnown',
          'hostOwned', 'damage', 'sendRoll', 'resourceRoll', 'hostRollAction', 'halfProficiencyDamage',
          'difficulty', 'outcome', 'addDice', 'excludeRolls', 'rollSection', 'weaponAttack', 'anyWeapon', 'primaryWeapon',
          'magicAction', 'weaponRange', 'weaponRanges', 'weapon', 'damageSource', 'spellDomain',
          'reroll', 'advantage', 'disadvantage', 'swapDuality', 'rerollDualityDie', 'dualityDieBonus', 'containsDie', 'weaponDamage', 'banishDifficulty',
          'exclusiveRollGroup', 'repeatable', 'spendHopeAmount', 'choices', 'tokenGain', 'endEffect', 'keepItem',
          'table', 'costConditions', 'selectAmount', 'confirm', 'actionRoll', 'check', 'advanceEffect', 'followUpAction', 'chatDamage',
          // Task G3e: Fear a trigger gives or removes and the Blood host-capability flag.
          'giveFear', 'removeFear', 'bloodAutomation',
          // Task G3b2: chat benefits and their invitation fields.
          'chatBenefits', 'allowSourceOwner', 'chatBenefitLimit', 'excludeSourceActor',
          // Task I2: the Warlock's Favor spending after a roll.
          'spendFavor',
          // Task K3: Splendor's host workflow after a roll.
          'splendorAction',
          // Task I4b: picked dice of the posted roll (selectDice + editDice) and a pool's dice showing 1 (RollDie.resource).
          'damageDice', 'damageDiceBelow', 'rerollAnyDie', 'rerollResourceDice',
          // Task J4: the source's card goes to the vault after a roll (Counterspell).
          'vaultSource',
          // Task J2: the companion's availability check (v1 actionBlocker).
          'requiresCompanion',
          // Task K7: another party member as the trigger's target.
          'target',
          // Task K8: a roll another player posted (audience otherPlayer).
          'otherPlayerOnly'];
    // A host-owned action's sendRoll is rolled by v1's host instead of the sheet (task G2c, `hostSendRoll`).
    // Task K3: a Splendor kind with a named blocker is reported as such before any other field is.
    if (isObject(value) && typeof value.splendorAction === 'string' && value.splendorAction in SPLENDOR_BLOCKERS)
      reject(`${path}/splendorAction`, 'v1-splendor', SPLENDOR_BLOCKERS[value.splendorAction]!);
    const hostSent = kind === 'action' && isObject(value) && value.hostOwned === true && value.actionRoll === undefined;
    if (kind === 'action' && isObject(value) && value.sendRoll !== undefined) {
      const preempting = SEND_ROLL_PREEMPTED_BY.find(field => value[field] !== undefined && !(hostSent && field === 'hostOwned'));
      if (preempting)
        reject(`${path}/sendRoll`, 'v1-ambiguous', `v1 handles ${preempting} instead and never sends this roll; remove sendRoll or ${preempting}`);
    }
    if (kind === 'action' && isObject(value) && (value.resourceRoll !== undefined || value.hopeDice !== undefined)) {
      if (value.resourceRoll !== undefined && value.hopeDice !== undefined)
        reject(`${path}/hopeDice`, 'v1-ambiguous', 'v1 opens the resourceRoll dialog and ignores hopeDice beside it; remove one of them');
      const ignored = RESOURCE_ROLL_IGNORES.find(field => value[field] !== undefined);
      if (ignored)
        reject(`${path}/${ignored}`, 'v1-ambiguous', `v1 handles ${ignored} on its own path around the ${value.resourceRoll !== undefined ? 'resourceRoll' : 'hopeDice'} dialog (before it, or not at all), which v2 cannot reproduce in one rule; remove it`);
    }
    const input = object(value, path, [...COMMON, ...extra]);
    // Task J0: v1's sheet opens the summon dialog before it reaches confirm, rolls and every later action field (view.ts), and
    // handles the fields checked before it (help, Splendor, amounts, host, special, Copycat, Witch) instead of summoning.
    if (kind === 'action' && input.summon !== undefined)
      for (const key of Object.keys(input))
        if (key !== 'summon' && !COMMON.includes(key))
          reject(pointer(path, key), 'v1-ambiguous', `v1 handles summon and ignores ${key} beside it (or ${key} instead of the summon); remove one of them`);
    // Task J4: v1's sheet runs a Codex swap, Channel Raw Power or chosen effects on its own path (after `confirm`), ignoring every
    // other action field, and requires a domain card (swap) or the sheet's loadout.
    if (kind === 'action') for (const field of ['codexSwap', 'channelRawPower', 'chooseEffects'] as const) if (input[field] !== undefined) {
      for (const key of Object.keys(input))
        if (key !== field && key !== 'confirm' && !COMMON.includes(key))
          reject(pointer(path, key), 'v1-ambiguous', `v1 handles ${field} and ignores ${key} beside it (or ${key} instead of ${field}); remove one of them`);
    }
    if (kind === 'action' && input.codexSwap !== undefined) {
      if (!flag(input.codexSwap, `${path}/codexSwap`)) reject(`${path}/codexSwap`, 'v1-ambiguous', 'codexSwap is only read when true; remove it');
      if (this.category !== 'domain-cards')
        reject(`${path}/codexSwap`, 'v1-ambiguous', 'v1 swaps the card the action lives on; only a domain card has one');
    }
    const special = kind === 'action' && input.specialAction !== undefined ? this.specialAction(input, path) : undefined;
    const copycat = kind === 'action' && input.copycat !== undefined ? this.copycatAction(input, path) : undefined;
    const modeAction = kind === 'action' ? this.modeAction(input, path) : undefined;
    const mutagens = kind === 'action' && input.mutagens !== undefined ? this.mutagens(input, path) : undefined;
    if (kind === 'action') for (const key of ['weaponRange', 'weaponRanges', 'magicOnly'])
      if (input[key] !== undefined)
        reject(pointer(path, key), 'v1-ambiguous', `${key} is only read by roll options and triggers; v1 actions ignore it, so remove it`);
    // v1 `hostOwned` (task G2c): the sheet sends a host-owned action without an action roll to its host, which pays it, applies it
    // and rolls its damage or sendRoll itself; v2 batches are host transactions for every action, so only those host forms
    // differ. On a roll option (paid with the roll) and a trigger (always run by the host) it selects nothing else.
    const hostOwned = input.hostOwned !== undefined && flag(input.hostOwned, `${path}/hostOwned`);
    const hostAction = kind === 'action' && hostOwned && input.actionRoll === undefined;
    const portions = kind === 'action' && input.portions !== undefined ? this.portionPool(input.portions, `${path}/portions`) : undefined;
    if (kind === 'action' && input.selectedAmount !== undefined) this.selectedAmountField(input, path);
    const rowBlockers: Gate[] = kind === 'action' ? [] : this.rollRowBlockers(input, path);
    this.hostRun = kind === 'action' && (input.target !== undefined || input.check !== undefined
      || input.chatBenefits !== undefined && input.actionRoll === undefined || hostAction
      // Task I2: v1's host runs a Patron Dice or Favor action, steps included.
      || input.patronDice !== undefined || input.spendFavor !== undefined
      // Task I7: and Menacing Reach (resolveWarlockAction).
      || input.menacingReach !== undefined);
    this.sweep = this.hostRun || kind === 'trigger' && input.target !== undefined;
    const legacyId = identifier(input.id, `${path}/id`);
    const id = `${kind}-${legacyId}${active ? '-active' : ''}`;
    if (id.length > 128) reject(`${path}/id`, 'v1-id', 'ID is too long to retain its action/option/trigger namespace in v2');
    if (this.ids.has(id)) reject(`${path}/id`, 'v1-ambiguous', `Duplicate ${kind} ID "${legacyId}", including conditional entries`);
    this.ids.add(id);
    const { conditions: gates, blockers: gateBlockers } = this.gates(input, path, kind);
    // Task I7: the Druid's channel and aura actions and the Warlock's Menacing Reach (their availability checks are row blockers).
    const druid = kind === 'action' ? this.druidAction(input, path) : undefined;
    if (druid?.blocker) gateBlockers.push(druid.blocker);
    const reach = kind === 'action' ? this.menacingReach(input, path) : undefined;
    if (reach) gateBlockers.push(...reach.blockers);
    const comfort = kind === 'action' ? this.companionAction(input, path) : undefined;
    if (comfort) gateBlockers.push(comfort.blocker);
    const transform = kind === 'action' ? this.transformAction(input, path) : undefined;
    const effectOption = kind === 'option' && !active && input.effect !== undefined ? this.optionEffect(input, path) : undefined;
    if (effectOption) gates.push(`!hasEffect(${JSON.stringify(effectOption.name)})`);
    if (active) gates.push(`hasEffect(${JSON.stringify(active.name)})`);
    let trigger: Trigger;
    if (kind === 'action') trigger = { type: 'action',
      timing: input.timing === undefined ? 'action' : oneOf(input.timing, ['action', 'downtime', 'rest'], `${path}/timing`),
      visibility: input.chatOnly !== undefined && flag(input.chatOnly, `${path}/chatOnly`) ? 'chat' : 'sheet' };
    else {
      const required = kind === 'option' && input.required !== undefined && flag(input.required, `${path}/required`);
      const automatic = kind === 'trigger' && input.automatic !== undefined && flag(input.automatic, `${path}/automatic`);
      trigger = { type: 'roll', phase: kind === 'option' ? 'before' : 'after',
        on: this.rollTarget(input[kind === 'option' ? 'roll' : 'on'], `${path}/${kind === 'option' ? 'roll' : 'on'}`),
        activation: automatic ? 'automatic' : required ? 'required' : 'optional',
        audience: input.audience === undefined ? 'self' : oneOf(input.audience, ['self', 'ally', 'any'], `${path}/audience`),
        scope: this.category === 'weapons' ? 'sourceWeapon' : 'any' };
      // Task K8: v1 `otherPlayerOnly` (Reassurance) also refuses a roll that a character of the same player posted (v1's chat card
      // compares the message's `fromId` with the viewing player; its host with the acting character's owner), which is the
      // `otherPlayer` audience. On a roll of the character itself (audience self) v1 never offered it.
      if (kind === 'trigger' && input.otherPlayerOnly !== undefined && flag(input.otherPlayerOnly, `${path}/otherPlayerOnly`)) {
        if (trigger.audience === 'self')
          reject(`${path}/otherPlayerOnly`, 'v1-ambiguous', 'v1 never offers an otherPlayerOnly trigger on the character\'s own roll; give it audience "ally"');
        trigger.audience = 'otherPlayer';
      }
      // Task J2: v1 offers a trigger on a companion roll only while the companion is available (triggerApplies).
      if (kind === 'trigger' && input.on === 'companion') gates.push('companionAvailable()');
      if (kind === 'option' && trigger.on === 'any')
        reject(`${path}/roll`, 'v1-unsupported', 'v1 options do not have an any-roll selector');
      if (kind === 'option' && input.weapon !== undefined) {
        const weapon = oneOf(input.weapon, ['source', 'primary', 'secondary', 'any'], `${path}/weapon`);
        trigger.scope = weapon === 'source' ? 'sourceWeapon' : weapon === 'primary' ? 'primaryWeapon' : weapon === 'secondary' ? 'secondaryWeapon' : 'any';
        if (weapon === 'any') gates.push('event.roll.weapon && !contains(event.roll.tags, "spelldamage")');
      }
      if (input.anyWeapon !== undefined && flag(input.anyWeapon, `${path}/anyWeapon`)) trigger.scope = 'anyWeapon';
      if (input.primaryWeapon !== undefined && flag(input.primaryWeapon, `${path}/primaryWeapon`)) trigger.scope = 'primaryWeapon';
      if (input.defaultOn !== undefined) {
        const defaultOn = flag(input.defaultOn, `${path}/defaultOn`);
        if (!required) trigger.defaultOn = defaultOn;
      }
      if (input.rollSection !== undefined) trigger.section = oneOf(input.rollSection, ['result', 'feature', 'other'], `${path}/rollSection`);
      if (kind === 'trigger') {
        this.triggerGates(input, path, gates);
        this.triggerClaims(input, path, trigger);
      }
      // v1 offers the option only while the attack the damage dialog was opened from rolled with Hope or critically.
      if (kind === 'option' && input.requiresRollOutcome !== undefined) {
        oneOf(input.requiresRollOutcome, ['hopeOrCritical'], `${path}/requiresRollOutcome`);
        gates.push('event.roll.attackOutcome == "hope" || event.roll.attackOutcome == "critical"');
      }
      if (kind === 'option' && input.excludeRolls !== undefined)
        array(input.excludeRolls, `${path}/excludeRolls`).forEach((target, i) =>
          gates.push(`!contains(event.roll.tags, ${JSON.stringify(text(target, `${path}/excludeRolls/${i}`))})`));
      if (kind === 'trigger' && input.magicAction !== undefined && flag(input.magicAction, `${path}/magicAction`))
        gates.push('contains(event.roll.tags, "spellcast") || (contains(event.roll.tags, "attack") && event.roll.magic)');
      this.weaponGates(input, path, kind, gates);
      if (input.magicOnly !== undefined && flag(input.magicOnly, `${path}/magicOnly`)) {
        // v1 options read the selected weapon's own damage type; event.roll.magic covers it only for own weapons. Every
        // damage roll tags a magic weapon `magicdamage` (companion included), so a damage option matches exactly.
        if (kind === 'option' && input.roll !== 'damage')
          reject(`${path}/magicOnly`, 'v1-ambiguous', 'An option reads the damage type of the selected weapon, which event.roll.magic does not report for a companion weapon on an attack; only damage options convert');
        gates.push('event.roll.magic');
      }
    }
    if (active && trigger.type === 'roll' && trigger.activation === 'optional') trigger.defaultOn = true;
    const rule: Rule = { id, label: text(input.label, `${path}/label`), trigger, steps: [...rowBlockers, ...gateBlockers].sort((a, b) => a.rank - b.rank).map(item => item.step) };
    const posted = kind === 'trigger' ? this.postedRollChanges(input, path, gates) : undefined;
    if (posted) rule.steps.push(...posted.leading);
    if (input.description !== undefined) rule.description = text(input.description, `${path}/description`, true);
    if (input.texts !== undefined) rule.texts = texts(input.texts, `${path}/texts`);
    if (active) rule.texts = { ...rule.texts, optionNote: 'active - no cost' };
    else if (effectOption?.note) rule.texts = { ...rule.texts, optionNote: effectOption.note };
    // v1's chat card asks for a roll trigger's choice and amounts before the host pays anything.
    const chosen = kind === 'trigger' ? this.triggerInputs(input, path, rule) : undefined;
    // Task I4b: dice the player picks on the chat card before anything is paid, and the edits of the posted roll made after it.
    const dicePicked = kind === 'trigger' ? this.triggerDice(input, path, rule, gates) : [];
    const selectedAmount = kind === 'action' && input.selectAmount !== undefined;
    if (selectedAmount) {
      const selection = object(input.selectAmount, `${path}/selectAmount`, ['resource', 'label', 'min']);
      const resource = text(selection.resource, `${path}/selectAmount/resource`);
      const min = selection.min === undefined ? 1 : numeric(selection.min, `${path}/selectAmount/min`);
      if (!Number.isInteger(min) || min < 1 || min > 1000)
        reject(`${path}/selectAmount/min`, 'v1-bounds', 'Amount minimum must be an integer from 1 to 1000');
      rule.steps.push({ type: 'requestAmount', prompt: text(selection.label, `${path}/selectAmount/label`),
        min, max: this.available(resource, `${path}/selectAmount/resource`), maxLimit: 1000, as: 'amount',
        unavailable: this.notEnough(resource) });
    }
    // A host-owned action's resource roll is v1's host roll (`hostRolls`, task Z5), not the sheet's dialog.
    const resourceRoll = kind === 'action' && !hostAction ? this.resourceRoll(input, path) : undefined;
    if (resourceRoll) {
      // v1 replaces a declared cost of the rolled resource by the chosen amount but keeps previewing the declared cost on the button.
      if (isObject(input.cost) && input.cost[resourceRoll.resource] !== undefined)
        reject(`${path}/cost/${resourceRoll.resource}`, 'v1-ambiguous', `v1 pays the chosen amount in place of this cost and keeps previewing it; remove the ${resourceRoll.resource} cost`);
      if (Array.isArray(input.costConditions) && input.costConditions.some(condition => isObject(condition) && isObject(condition.cost)
          && condition.cost[resourceRoll.resource] !== undefined))
        reject(`${path}/costConditions`, 'v1-ambiguous', `v1 replaces a conditional ${resourceRoll.resource} cost by the chosen amount; remove it`);
    }
    if (resourceRoll) {
      rule.steps.push(resourceRoll.amount, resourceRoll.roll);
      rule.presentation = { ...rule.presentation, noReport: true };
    }
    const favor = kind === 'option' ? undefined : this.warlockFavor(input, path, kind) ?? this.splendorAction(input, path, kind);
    if (favor) rule.steps.push(...favor.ask);
    if (favor?.gate) gates.push(favor.gate);
    // The report keeps the cost line ("spent N Favor") and the rule's own lines; without it the roll and the change would repeat them.
    if (favor && !('replacesSteps' in favor && favor.replacesSteps) && kind === 'action' && input.steps === undefined) rule.presentation = { ...rule.presentation, explicitReport: true };
    // v1's host rolls a host-owned action's or a roll trigger's damage, sendRoll and resource roll itself, then pays (task G2c).
    const hostRoll = kind === 'trigger' || hostAction ? this.hostRolls(input, path, kind, hostOwned, legacyId, rule) : undefined;
    // v1's host rolls a host-owned action's layers (task G3d); the roll's result decides the pool, so the run rolls it itself.
    if (kind === 'action' && input.layerRoll !== undefined) this.layerRoll(input, path, hostAction, rule);
    // v1 sends the roll (reading the sheet as it is) before it pays anything, so the step precedes every spend and use.
    if (kind === 'action' && !hostAction && input.sendRoll !== undefined) {
      rule.steps.push(this.sendRoll(input.sendRoll, `${path}/sendRoll`));
    }
    // v1 opens the damage dialog before it pays anything, like the sheet's sendRoll, and charges the action once the roll was sent.
    if (kind === 'action' && !hostAction && input.damage !== undefined) {
      rule.steps.push(this.damage(input, path));
      // v1 logs no report for a damage action: the roll card in the chat is its record.
      rule.presentation = { ...rule.presentation, noReport: true };
    }
    if (kind === 'action') this.hostActionChecks(input, path, hostAction);
    if (kind === 'action' && input.confirm !== undefined)
      rule.presentation = { ...rule.presentation, confirm: text(input.confirm, `${path}/confirm`, true) };
    // Task RD4: v1's sheet asks the player of a Mask death move's token gain to confirm it at the table (view.ts actionButton).
    if (kind === 'action' && this.deathKind === 'mask' && Array.isArray(input.steps)
        && input.steps.some(step => isObject(step) && step.op === 'gain' && step.resource === 'death-mask')) {
      if (input.confirm !== undefined)
        reject(`${path}/confirm`, 'v1-ambiguous', 'v1 asks this confirmation and then the Mask token confirmation; remove confirm');
      rule.presentation = { ...rule.presentation, confirm: 'Confirm at the table that you have earned this Mask token.' };
    }
    if (kind === 'option') {
      rule.presentation = { ...rule.presentation, mergeRollModifier: true, optionId: legacyId,
        ...(input.uses !== undefined && { optionOwnUses: true }) };
      if (input.traitValue !== undefined || input.traitChoices !== undefined || input.derivedProficiency
          || input.resourceMultiplier !== undefined || input.input !== undefined)
        rule.presentation = { ...rule.presentation,
          optionValue: input.value === undefined ? 0 : this.amount(input.value, `${path}/value`) };
      if (input.exclusive !== undefined)
        rule.presentation = { ...rule.presentation, selectionGroup: text(input.exclusive, `${path}/exclusive`) };
      let quantity: LegacyObject | undefined;
      let quantityResource: string | undefined;
      if (input.quantity !== undefined) {
        quantity = object(input.quantity, `${path}/quantity`, ['resource', 'label', 'max']);
        quantityResource = text(quantity.resource, `${path}/quantity/resource`);
        const max = quantity.max === undefined ? undefined : numeric(quantity.max, `${path}/quantity/max`);
        if (max !== undefined && (!Number.isInteger(max) || max < 1 || max > 1000))
          reject(`${path}/quantity/max`, 'v1-bounds', 'Quantity maximum must be an integer from 1 to 1000');
        let available = input.input === undefined ? this.quantityAvailable(quantityResource, `${path}/quantity/resource`) : 1;
        if (max !== undefined) available = formula(`min(${expression(available)}, ${max})`);
        if (input.input === undefined) rule.steps.push({ type: 'requestAmount', prompt: text(quantity.label, `${path}/quantity/label`),
          min: 1, max: available, maxLimit: 1000, as: 'quantity', inline: true,
          costSuffix: quantityResource === 'stress' ? ' per use' : ' per token', bonusSuffix: ' per token' });
        else text(quantity.label, `${path}/quantity/label`);
      }
      if (input.input !== undefined) {
        const at = `${path}/input`;
        const amount = object(input.input, at, ['label', 'default', 'min', 'max', 'source']);
        const min = numeric(amount.min, `${at}/min`), max = numeric(amount.max, `${at}/max`);
        const initial = numeric(amount.default, `${at}/default`);
        if (![min, max, initial].every(Number.isInteger) || min < 0 || max < 0 || min > 1000 || max > 1000)
          reject(at, 'v1-bounds', 'Inline amounts require whole-number bounds from 0 to 1000 and a whole-number default');
        const source = amount.source === undefined ? undefined : oneOf(amount.source, ['attackFear'], `${at}/source`);
        rule.steps.push({ type: 'requestAmount', prompt: text(amount.label, `${at}/label`), min, max, default: initial,
          ...source && { initialFrom: source }, as: 'quantity', inline: true,
          ...quantity && { costSuffix: quantityResource === 'stress' ? ' per use' : ' per token', bonusSuffix: ' per token' } });
      }
      const chosenTrait = this.traitSelector(input, path, rule, gates);
      let sizes: number[] | undefined;
      if (input.dieSizes !== undefined) {
        sizes = array(input.dieSizes, `${path}/dieSizes`).map((size, i) => {
          const value = numeric(size, `${path}/dieSizes/${i}`);
          if (!Number.isInteger(value) || value < 2 || value > 1000)
            reject(`${path}/dieSizes/${i}`, 'v1-bounds', 'Die sizes must be whole numbers from 2 to 1000');
          return value;
        });
        if (!sizes.length || sizes.length > 256 || new Set(sizes).size !== sizes.length)
          reject(`${path}/dieSizes`, 'v1-choice', 'Die sizes must contain 1-256 distinct sizes');
      }
      // v1 offers the option only while the Secondary weapon has a damage die, and that die replaces every other dice field.
      const secondaryDie = input.secondaryWeaponDie !== undefined && flag(input.secondaryWeaponDie, `${path}/secondaryWeaponDie`);
      if (secondaryDie) {
        for (const field of ['dice', 'diceByLevel', 'diceByFeature', 'diceConditions', 'dieSizes', 'quantity', 'input', 'resourceMultiplier', 'traitValue', 'derivedProficiency'])
          if (input[field] !== undefined)
            reject(pointer(path, field), 'v1-ambiguous', `v1 ignores ${field} beside secondaryWeaponDie; remove one of them`);
        gates.push('weaponDie("secondary") > 0');
      }
      // v1 rolls every die of the pool the option names (it takes precedence over each other dice field) and blocks the roll
      // while the pool is empty.
      let poolDice: Dice | undefined;
      let poolRequire: Step | undefined;
      if (input.allResourceDice !== undefined) {
        const at = `${path}/allResourceDice`;
        const pool = object(input.allResourceDice, at, ['resource', 'sides']);
        const resource = this.customResource(pool.resource, `${at}/resource`);
        const sides = numeric(pool.sides, `${at}/sides`);
        if (!Number.isInteger(sides) || sides < 2 || sides > 1000) reject(`${at}/sides`, 'v1-dice', 'Dice require 2-1000 sides');
        for (const field of ['dice', 'diceByLevel', 'diceByFeature', 'diceConditions', 'dieSizes', 'quantity', 'input', 'secondaryWeaponDie'])
          if (input[field] !== undefined)
            reject(pointer(path, field), 'v1-ambiguous', `v1 rolls the whole pool of allResourceDice instead of ${field}; remove one of them`);
        poolDice = { count: formula(`resources[${JSON.stringify(resource)}]`), sides };
        // Not a leading step: v1 reports a short pool only at the send, after the uses and cost blockers the row shows.
        poolRequire = { type: 'require', when: formula(`resources[${JSON.stringify(resource)}] >= 1`), unavailable: '{source}: no dice left' };
      }
      const dice = poolDice ?? (secondaryDie ? { count: 1, sides: formula('weaponDie("secondary")') } as Dice
        : this.optionDice(sizes && input.dice === undefined ? { ...input, dice: `1d${sizes[0]}` } : input, path));
      let selectedDice = dice;
      if (sizes) {
        rule.steps.push({ type: 'choose', prompt: 'Die size', as: 'dieSize', min: 1, max: 1,
          options: sizes.map(size => ({ id: String(size), label: `d${size}` })),
          inline: { default: String(sizes[0]), ariaLabel: '{sourceAction} die size' } });
        const chosen = `coalesce(first(results.dieSize), ${JSON.stringify(String(sizes[0]))})`;
        const sides = sizes.slice(0, -1).reduceRight((otherwise, size) =>
          `${chosen} == ${JSON.stringify(String(size))} ? ${size} : (${otherwise})`, String(sizes[sizes.length - 1]));
        selectedDice = { count: 1, sides: formula(sides) };
        rule.presentation = { ...rule.presentation, optionDice: dice ?? { count: 0, sides: 6 } };
      }
      let resourceValue: NumberValue | undefined;
      if (input.resourceMultiplier !== undefined) {
        const multiplier = object(input.resourceMultiplier, `${path}/resourceMultiplier`, ['resource', 'value']);
        const resource = this.customResource(multiplier.resource, `${path}/resourceMultiplier/resource`);
        const value = numeric(multiplier.value, `${path}/resourceMultiplier/value`);
        gates.push(`resources[${JSON.stringify(resource)}] > 0`);
        resourceValue = formula(`resources[${JSON.stringify(resource)}] * ${value}`);
      }
      if (input.traitValue !== undefined) oneOf(input.traitValue, TRAITS, `${path}/traitValue`);
      const traitValueFormula = chosenTrait?.total ?? (input.traitValue === undefined ? undefined : `actor.stats.traits.${input.traitValue}`);
      if (input.derivedProficiency !== undefined) flag(input.derivedProficiency, `${path}/derivedProficiency`);
      const effectValue = input.effectValue !== undefined && flag(input.effectValue, `${path}/effectValue`);
      if (effectValue) {
        if (!this.effectContext)
          reject(`${path}/effectValue`, 'v1-ambiguous', 'v1 reads effectValue only from roll options an effect provides, so it is inert here; remove it');
        for (const field of ['resourceMultiplier', 'traitValue', 'derivedProficiency', 'quantity', 'input'] as const)
          if (input[field] !== undefined)
            reject(pointer(path, field), 'v1-ambiguous', `effectValue replaces the option value, which v1 then ignores in favor of ${field}; remove one`);
        if (input.value !== undefined) this.amount(input.value, `${path}/value`);
      }
      rule.steps.push({ type: 'rollModifier',
        ...(effectValue ? { value: this.effectContext!.counter ? formula('state.counter') : 0 }
          : resourceValue !== undefined ? { value: resourceValue }
          : traitValueFormula !== undefined ? { value: formula(traitValueFormula) }
            : input.derivedProficiency !== undefined && flag(input.derivedProficiency, `${path}/derivedProficiency`)
              ? { value: formula('actor.stats.proficiency') }
              : input.input !== undefined ? { value: formula('results.quantity') }
              : input.value !== undefined ? { value: this.amount(input.value, `${path}/value`) }
                : !selectedDice ? { value: 0 } : {}),
        ...(selectedDice ? { dice: selectedDice } : {}),
        ...(quantity ? {
          ...(resourceValue === undefined && traitValueFormula === undefined && !input.derivedProficiency
              && input.input === undefined && input.value !== undefined
            ? { value: formula(`(${expression(this.amount(input.value, `${path}/value`))}) * results.quantity`) } : {}),
          ...(selectedDice && input.dieSizes === undefined ? { dice: this.quantityDice(selectedDice, 'quantity') } : {}),
        } : {}),
        // v1 writes a "Dice resource" note naming the pool on the option's contribution (task I4b).
        ...(input.diceResource !== undefined ? { diceResource: this.diceResource(input.diceResource, `${path}/diceResource`, !!selectedDice) } : {}) });
      if (poolRequire) rule.steps.push(poolRequire);
      if (input.allResourceDice !== undefined && input.required !== undefined && flag(input.required, `${path}/required`))
        reject(`${path}/required`, 'v1-unsupported', 'v1 keeps a required row ticked and blocks the whole roll while the pool is empty; v2 leaves a blocked row out of the roll. Remove required');
      if (input.linkedDamageMultiplier !== undefined && input.linkedDamageTrait === undefined)
        reject(`${path}/linkedDamageMultiplier`, 'v1-ambiguous', 'v1 reads linkedDamageMultiplier only beside linkedDamageTrait; remove it');
      if (input.proficiency !== undefined || input.damageDie !== undefined || input.multiplier !== undefined
          || input.magicDamage !== undefined || input.maximizeDie !== undefined || input.combo !== undefined || input.matchingDice !== undefined
          || input.linkedDamageTrait !== undefined || input.rerollBelow !== undefined || input.rerollBelowProficiency !== undefined) {
        const step: Extract<Step, { type: 'outgoingDamage' }> = { type: 'outgoingDamage' };
        // Task I4b: v1 sends the largest selected value as damageRules.rerollBelow with a weapon damage request: the character's
        // Proficiency at the send for rerollBelowProficiency, else rerollBelow (a falsy value sends nothing).
        const belowProficiency = input.rerollBelowProficiency !== undefined && flag(input.rerollBelowProficiency, `${path}/rerollBelowProficiency`);
        if (belowProficiency && input.rerollBelow !== undefined)
          reject(`${path}/rerollBelow`, 'v1-ambiguous', 'v1 rerolls below Proficiency and ignores rerollBelow beside rerollBelowProficiency; remove one of them');
        if (belowProficiency) step.rerollBelow = formula('actor.stats.proficiency');
        else if (input.rerollBelow !== undefined) {
          const below = numeric(input.rerollBelow, `${path}/rerollBelow`);
          if (!Number.isInteger(below) || below < 0 || below > 1000)
            reject(`${path}/rerollBelow`, 'v1-bounds', 'rerollBelow must be a whole number from 0 to 1000');
          if (below > 0) step.rerollBelow = below;
        }
        if (input.proficiency !== undefined) {
          const value = numeric(input.proficiency, `${path}/proficiency`);
          if (!Number.isInteger(value) || value < 1 || value > 100)
            reject(`${path}/proficiency`, 'v1-bounds', 'Proficiency bonuses must be whole numbers from 1 to 100');
          step.proficiency = value;
        }
        if (input.damageDie !== undefined) {
          const value = numeric(input.damageDie, `${path}/damageDie`);
          if (!Number.isInteger(value) || value < 2 || value > 1000)
            reject(`${path}/damageDie`, 'v1-bounds', 'The damage die must be a whole number from 2 to 1000');
          step.damageDie = value;
        }
        if (input.multiplier !== undefined) {
          if (numeric(input.multiplier, `${path}/multiplier`) !== 2)
            reject(`${path}/multiplier`, 'v1-bounds', 'v1 only doubles damage; the multiplier must be 2');
          step.multiplier = 2;
        }
        if (input.magicDamage !== undefined && flag(input.magicDamage, `${path}/magicDamage`)) step.magic = true;
        if (input.maximizeDie !== undefined && flag(input.maximizeDie, `${path}/maximizeDie`)) step.maximizeDie = true;
        if (input.combo !== undefined && flag(input.combo, `${path}/combo`)) step.combo = true;
        if (input.matchingDice !== undefined && flag(input.matchingDice, `${path}/matchingDice`)) step.matchingDice = true;
        if (input.linkedDamageTrait !== undefined) {
          const trait = oneOf(input.linkedDamageTrait, TRAITS, `${path}/linkedDamageTrait`);
          const multiplier = input.linkedDamageMultiplier === undefined ? 2 : numeric(input.linkedDamageMultiplier, `${path}/linkedDamageMultiplier`);
          if (!Number.isInteger(multiplier) || multiplier < 1 || multiplier > 100)
            reject(`${path}/linkedDamageMultiplier`, 'v1-bounds', 'The linked damage multiplier must be a whole number from 1 to 100');
          // v1 scales the multiplier by the chosen quantity (and only by a quantity), then multiplies the trait total.
          step.linkedDamage = formula(`${multiplier} * ${input.quantity !== undefined ? 'results.quantity * ' : ''}actor.stats.traits.${trait}`);
        }
        if (Object.keys(step).length > 1) rule.steps.push(step);
      }
      if (input.experience !== undefined) {
        const at = `${path}/experience`;
        const experience = object(input.experience, at, ['resource', 'multiplier']);
        rule.steps.push({ type: 'experienceCost', resource: oneOf(experience.resource, ['stress'], `${at}/resource`),
          multiplier: numeric(experience.multiplier, `${at}/multiplier`) });
      }
      if (input.advantage !== undefined) {
        const advantage = oneOf(input.advantage, ['advantage', 'disadvantage'], `${path}/advantage`);
        rule.steps.push({ type: 'dualityDice', operation: advantage });
      }
      if (input.ignoreDisadvantage !== undefined && flag(input.ignoreDisadvantage, `${path}/ignoreDisadvantage`))
        rule.steps.push({ type: 'dualityDice', operation: 'ignoreDisadvantage' });
      if (input.advantageDie !== undefined) {
        const size = numeric(input.advantageDie, `${path}/advantageDie`);
        if (![4, 6, 8, 10, 12, 20, 100].includes(size))
          reject(`${path}/advantageDie`, 'v1-bounds', 'advantageDie must be one of 4, 6, 8, 10, 12, 20 or 100');
        rule.steps.push({ type: 'dualityDice', operation: 'advantageDie', size });
      }
      for (const die of ['hopeDie', 'fearDie'] as const) if (input[die] !== undefined) {
        if (numeric(input[die], `${path}/${die}`) !== 20) reject(`${path}/${die}`, 'v1-bounds', `${die} must be 20`);
        rule.steps.push({ type: 'dualityDice', operation: 'replaceDie', die: die === 'hopeDie' ? 'hope' : 'fear', size: 20 });
      }
      if (input.condition !== undefined) gates.push(...this.sheetCondition(input.condition, `${path}/condition`));
    }
    // A roll v1's host made replaces the action report (its lines are shown on the roll's card, `hostRolls`, or not at all).
    const report = input.report === undefined || hostRoll ? undefined : object(input.report, `${path}/report`, ['text', 'amount', 'dice', 'resource', 'per']);
    if (report) {
      if (['amount', 'dice', 'resource'].filter(key => report[key] !== undefined).length > 1)
        reject(`${path}/report`, 'v1-ambiguous', 'A report must select only one amount source');
      if (report.per !== undefined && report.resource === undefined)
        reject(`${path}/report/per`, 'v1-ambiguous', 'per requires resource');
      if (report.resource !== undefined) {
        const resource = this.customResource(report.resource, `${path}/report/resource`);
        const per = report.per === undefined ? 1 : numeric(report.per, `${path}/report/per`);
        rule.steps.push({ type: 'let', as: 'reportAmount', value: formula(`max(0, resources[${JSON.stringify(resource)}]) * ${per}`) });
      }
    }
    const costs = new Map<string, NumberValue>();
    if (input.cost !== undefined) for (const [key, value] of Object.entries(object(input.cost, `${path}/cost`)))
      costs.set(key, this.amount(value, pointer(`${path}/cost`, key), false, selectedAmount));
    // v1's host marks one Stress for Mass Disguise whether or not the action declares that cost (task I5).
    if (special?.kind === 'massDisguise') costs.set('stress', 1);
    // Task J3: v1's host charges half the borrowed card's printed level (rounded up) in Hope, whatever cost the action declares.
    if (copycat) costs.set('hope', formula('ceil(results.copied.level / 2)'));
    // v1 scales only the base cost by an option's quantity; a matched condition cost replaces it unscaled, and the roll
    // row keeps previewing the unscaled, unconditioned base cost (spend.preview).
    // v1 pays the chosen amount of the roll's resource in place of any cost it declares for that resource.
    if (resourceRoll) costs.set(resourceRoll.resource, resourceRoll.cost);
    // v1's host adds a roll trigger's selected amount to the cost of its resource (ArcanaSageRules.selectAmount), and so it does
    // for a host-owned action's selected amount and a roll trigger's resource roll (task G2c).
    const hostAmount = chosen?.amount?.resource ?? hostRoll?.amount
      ?? (hostAction && input.selectAmount !== undefined ? text(object(input.selectAmount, `${path}/selectAmount`).resource, `${path}/selectAmount/resource`) : undefined);
    if (hostAmount !== undefined) costs.set(hostAmount, costs.has(hostAmount)
      ? formula(`(${expression(costs.get(hostAmount)!)}) + results.amount`) : formula('results.amount'));
    // v1's host pays the chosen Favor on top of the declared cost (a Vengeance die count is paid by the declared cost alone).
    if (favor?.pays) {
      const paid = (favor as { resource?: string }).resource ?? 'favor';
      costs.set(paid, costs.has(paid) ? formula(`(${expression(costs.get(paid)!)}) + results.amount`) : formula('results.amount'));
    }
    const scaled = kind === 'option' && isObject(input.quantity);
    const base = new Map(costs);
    if (scaled) for (const [key, value] of costs) costs.set(key, formula(`(${expression(value)}) * results.quantity`));
    // A roll trigger's conditional cost only disables its chat button in v1 (actionBlocker reads actionCost); the host pays the
    // declared cost (applyFeatureCost reads `cost` only). So it becomes an availability check before the spends.
    if (kind === 'trigger' && input.costConditions !== undefined) rule.steps.push(...this.triggerCostChecks(input, path, costs));
    else if (input.costConditions !== undefined) array(input.costConditions, `${path}/costConditions`).forEach((value, i) => {
      const at = `${path}/costConditions/${i}`;
      const condition = object(value, at, ['markedHp', 'feature', 'unmarkedHp', 'stressFull', 'cost']);
      const when = this.sheetCondition(Object.fromEntries(Object.entries(condition).filter(([key]) => key !== 'cost')), at)
        .map(part => `(${part})`).join(' && ') || 'true';
      for (const [key, value] of Object.entries(object(condition.cost, `${at}/cost`))) {
        const amount = this.amount(value, pointer(`${at}/cost`, key));
        if (typeof amount === 'number' && amount < 0) reject(`${at}/cost/${key}`, 'v1-cost', 'Costs cannot be negative');
        costs.set(key, formula(`${when} ? (${expression(amount)}) : (${expression(costs.get(key) ?? 0)})`));
      }
    });
    // Task J3: the player chooses the card before the Hope for it is paid.
    if (copycat) rule.steps.push(copycat.ask);
    // Task K7: the target (or the Hope's recipients) is chosen after the costs and uses, which v1's sheet checks before it asks.
    const targeting = kind === 'option' ? undefined : this.targeting(input, path, kind);
    const spends: Step[] = [];
    for (const [key, value] of costs) {
      let amount = value;
      if (typeof amount === 'number' && amount < 0) reject(pointer(`${path}/cost`, key), 'v1-cost', 'Costs cannot be negative');
      const preview = kind === 'option' && input.costConditions !== undefined ? base.get(key) ?? 0 : undefined;
      if (input.costConditions !== undefined && kind !== 'trigger') {
        const as = `cost${spends.length}`;
        rule.steps.push({ type: 'let', as, value: amount });
        amount = formula(`results.${as}`);
      }
      // Task J1: v1 pays the Beastform action's Stress after the form is chosen, unless an item waives it for that form.
      if (transform?.waivable && key === 'stress') {
        if (typeof amount !== 'number' || !Number.isInteger(amount) || amount > 100)
          reject(pointer(`${path}/cost`, key), 'v1-cost', 'The Stress cost of a Beastform action must be a whole number from 0 to 100');
        if (amount > 0) transform.step.stress = amount;
        continue;
      }
      // v1 pays a gold cost from the character's coins (task N2: the gold core track).
      spends.push({ type: 'spend', resource: this.resource(key, pointer(`${path}/cost`, key), true, ['gold']), amount,
        ...(preview !== undefined && { preview }) });
    }
    rule.steps.push(...spends);
    const usesSource = input.usesSource === undefined || flag(input.usesSource, `${path}/usesSource`);
    // v1 `deferSourceUse` (task G2c): the action needs a source use left but leaves it to a later roll trigger of the source.
    const deferred = kind === 'action' && input.deferSourceUse !== undefined && flag(input.deferSourceUse, `${path}/deferSourceUse`);
    if (deferred && (input.uses !== undefined || !usesSource || !this.sourceLimit))
      reject(`${path}/deferSourceUse`, 'v1-ambiguous', 'deferSourceUse defers the use of the source limit, so it needs a source uses limit and no uses or usesSource of its own');
    if (input.uses !== undefined) {
      this.limit(input.uses, `${path}/uses`, id);
      rule.steps.push({ type: 'use', counter: id });
    } else if (usesSource && this.sourceLimit) rule.steps.push({ type: 'use', counter: 'source', ...deferred && { deferred: true } });
    // Task Z3: v1's runAction rolls the dice pool after the cost and uses, before the action's steps, and reports only its lines.
    if (kind === 'action' && input.rollDicePool !== undefined && flag(input.rollDicePool, `${path}/rollDicePool`)) {
      if (!this.dicePool) reject(`${path}/rollDicePool`, 'v1-ambiguous', 'v1 rolls the dice pool of the same automation and does nothing without one; add Automation.dicePool');
      if (input.steps !== undefined)
        reject(`${path}/rollDicePool`, 'v1-ambiguous', 'v1 reports the dice pool roll beside the other lines of the action; keep rollDicePool in an action of its own');
      rule.steps.push(...rollDicePoolSteps(this.dicePool));
      rule.presentation = { ...rule.presentation, explicitReport: true };
    }
    if (chosen) rule.steps.push(...chosen.paid);
    if (hostRoll?.paid) rule.steps.push(...hostRoll.paid);
    // v1's host resolves the Patron Dice (or reports the Favor spent) after the cost and uses, before the action's own steps.
    if (favor) rule.steps.push(...favor.resolve);
    if (favor && 'explicit' in favor && favor.explicit) rule.presentation = { ...rule.presentation, explicitReport: true };
    // Task Z5: a Splendor kind that offers a claim (Zone of Protection's "Join") invites it from the run's report.
    const splendorInvite = (favor as { invite?: Invite } | undefined)?.invite;
    if (splendorInvite) rule.invite = splendorInvite;
    // Task I7: v1's host resolves Menacing Reach after the cost and uses, as it does the Patron Dice.
    if (reach) {
      rule.steps.push(...reach.resolve);
      rule.presentation = { ...rule.presentation, explicitReport: true };
    }
    // v1's host reports a host-owned action's selected amount ("Selected N <resource>.") unless a roll it made replaces the report.
    if (hostAction && input.selectAmount !== undefined && !hostRoll && hostAmount !== undefined)
      rule.steps.push({ type: 'report', ...this.selected(hostAmount) });
    if (report && report.resource === undefined) {
      if (report.dice !== undefined) {
        rule.steps.push({ type: 'roll', dice: this.dice(report.dice, `${path}/report/dice`), as: 'reportRoll' });
        rule.steps.push({ type: 'let', as: 'reportAmount', value: formula('results.reportRoll.total') });
      } else rule.steps.push({ type: 'let', as: 'reportAmount',
        value: report.amount === undefined ? 0 : this.amount(report.amount, `${path}/report/amount`, true) });
    }
    if (posted) rule.steps.push(...posted.dice);
    rule.steps.push(...dicePicked);
    // v1's host replaces a trigger's addDice by the selected amount (addToRoll) or by the chosen benefit's own addDice.
    if (chosen?.amount?.addToRoll) rule.steps.push({ type: 'rollModifier', value: formula('results.amount') });
    else if (input.addDice !== undefined && !chosen?.choices) rule.steps.push(this.addDice(input.addDice, `${path}/addDice`));
    if (kind === 'action' && input.actionRoll !== undefined) {
      const at = `${path}/actionRoll`;
      const spec = object(input.actionRoll, at, ['trait', 'attack', 'reaction', 'difficulty']);
      const attack = spec.attack !== undefined && flag(spec.attack, `${at}/attack`);
      // v1 rolls an attack with the feature weapon of the source's damage action, or else (task G2e) of the first damage action of
      // the first effect the action applies (a pending effect, found again by the source's name): `weaponEffect` names that effect.
      const pending = attack && !this.attackDamage && Array.isArray(input.steps) ? input.steps
        .map(step => isObject(step) && isObject(step.effect) && Array.isArray(step.effect.actions) ? step.effect : undefined)
        .find(effect => effect?.actions && (effect.actions as unknown[]).some(action => isObject(action) && action.damage !== undefined)) : undefined;
      const pendingAction = pending ? (pending.actions as unknown[]).find(action => isObject(action) && action.damage !== undefined) as LegacyObject : undefined;
      const pendingWeapon = pending && pendingAction && typeof pending.name === 'string' && typeof pendingAction.id === 'string'
        ? { weapon: `action-${pendingAction.id}`, weaponEffect: pending.name } : undefined;
      if (pending && !pendingWeapon)
        reject(`${path}/actionRoll`, 'v1-chat-damage', "The damage of the effect this attack applies has no named effect or damage action ID");
      rule.steps.push({ type: 'requestRoll',
        action: legacyId,
        ...(spec.trait !== undefined ? { trait: oneOf(spec.trait, ROLL_TRAITS, `${at}/trait`) } : {}),
        ...(spec.attack !== undefined ? { attack } : {}),
        ...(spec.reaction !== undefined ? { reaction: flag(spec.reaction, `${at}/reaction`) } : {}),
        ...(spec.difficulty !== undefined ? { difficulty: numeric(spec.difficulty, `${at}/difficulty`) } : {}),
        ...(attack && this.attackDamage ? { weapon: this.attackDamage } : {}), ...pendingWeapon,
        as: 'actionRoll' });
    }
    if (input.outcome !== undefined) {
      rule.steps.push({ type: 'rollOutcome', outcome: oneOf(input.outcome, ['hope', 'fear'], `${path}/outcome`) });
      gates.push('event.roll.hasDuality && !event.roll.critical');
    }
    if (kind === 'trigger' && input.banishDifficulty !== undefined && flag(input.banishDifficulty, `${path}/banishDifficulty`)) {
      // v1 (the host's feature action) rolls Spellcast-total d20s, stores the highest as the card's Banish difficulty and
      // reports it (task N2). The roll is staged like any v2 roll (the G1 roll trust boundary).
      if (!this.banishState)
        reject(`${path}/banishDifficulty`, 'v1-ambiguous', 'v1 stores the Banish difficulty on a card that shows the field; add Automation.banishDifficulty');
      rule.steps.push(
        { type: 'require', when: formula('actor.stats.spellcast >= 1'), unavailable: 'Banish requires a positive Spellcast trait to roll d20s.' },
        { type: 'roll', dice: { count: formula('actor.stats.spellcast'), sides: 20 }, as: 'banishRoll' },
        { type: 'forEach', collection: formula('results.banishRoll.dice'), item: 'banishDie', maxIterations: 1000, steps: [],
          collect: formula('locals.banishDie.face'), as: 'banishFaces' },
        { type: 'setState', state: 'banishDifficulty', value: formula('maxOf(results.banishFaces, 0)') },
        { type: 'report', text: 'Banish difficulty: {amount}.', values: { amount: formula('maxOf(results.banishFaces, 0)') } });
    }
    // Task K7: a Splendor healing kind's host workflow replaces the steps (v1's host reads only their resource).
    let actionSteps = special ? special.steps : copycat ? copycat.steps : mutagens ? mutagens : input.steps === undefined || favor && 'replacesSteps' in favor && favor.replacesSteps ? []
      : this.steps(input.steps, `${path}/steps`, selectedAmount);
    // Night Terror's damage roll card carries its lines; only the branch without Fear stolen reports (task I5).
    if (special?.kind === 'nightTerror') rule.presentation = { ...rule.presentation, explicitReport: true };
    if (effectOption) actionSteps = [...actionSteps, effectOption.step];
    // Task I7: the channel effect carries its element's tags; an aura action then applies its aura request (see druidAction).
    if (druid) actionSteps = druid.finish(actionSteps);
    // Task J2: v1's runAction applies the companion action after the cost, toggle and uses, before the action's steps.
    if (comfort) {
      actionSteps = [...comfort.steps, ...actionSteps];
      if (comfort.explicit) rule.presentation = { ...rule.presentation, explicitReport: true };
    }
    // v1's sheet runs endEffect after the steps (every effect of the name that is not DM-managed ends); its host removes it before
    // the steps (a roll trigger's too, `triggerInputs`), which is the order of a host-run action.
    const ended = kind === 'trigger' || input.endEffect === undefined ? undefined
      : { type: 'removeEffect' as const, key: text(input.endEffect, `${path}/endEffect`) };
    if (ended && input.check !== undefined)
      reject(`${path}/endEffect`, 'v1-ambiguous', 'v1 resolves a check before it reaches endEffect and never ends the effect; remove endEffect');
    if (ended && kind === 'action' && this.hostRun) actionSteps = [ended, ...actionSteps];
    // v1's runAction toggles right after paying the cost: an active non-DM-managed effect of the name ends, otherwise it starts.
    if (kind === 'action' && input.toggleEffect !== undefined) {
      const toggled = this.effect(input.toggleEffect, `${path}/toggleEffect`);
      actionSteps = [{ type: 'branch', condition: formula(`hasEffect(${JSON.stringify(toggled.key)}, false)`),
        then: [{ type: 'removeEffect', key: toggled.key }], else: [{ type: 'applyEffect', effect: toggled }] }, ...actionSteps];
    }
    // Task K7: the action's steps apply to each chosen target, after v1's host gave the Hope it transfers or distributes.
    // Task Z1: v1's host prepares the caster's linked token pool before it applies the effect to the target.
    const linkedPreparation = kind === 'option' ? [] : this.linkedTokenPreparation(input, path);
    if (linkedPreparation.length && !targeting)
      reject(`${path}/steps`, 'v1-ambiguous', "v1's host prepares a linked token pool only for the chosen target of its cast trigger; add a target");
    if (targeting) actionSteps = [...targeting.select, ...linkedPreparation, ...targeting.wrap(actionSteps)];
    if (kind === 'trigger' && input.advanceEffect !== undefined) rule.steps.push(...this.advanceEffect(input, path));
    if (input.check !== undefined) {
      if (kind === 'option') this.checkSpec(input.check, `${path}/check`);
      else actionSteps = this.check(input, path, kind, actionSteps, legacyId);
    }
    // Task Z2: v1's runAction refreshes the other sources' uses after its cost, uses and table roll and before its steps.
    if (kind === 'action' && input.refreshUses !== undefined) {
      const through = oneOf(input.refreshUses, ['short', 'long'], `${path}/refreshUses`);
      if (input.table !== undefined || input.doomsday !== undefined)
        reject(`${path}/refreshUses`, 'v1-ambiguous', 'v1 refreshes uses between the table roll and its outcome steps; keep refreshUses without a table or doomsday');
      rule.steps.push({ type: 'refreshUses', through });
    }
    if (kind !== 'trigger' && input.table !== undefined)
      rule.steps.push(this.table(input.table, `${path}/table`, actionSteps, selectedAmount));
    else if (chosen) rule.steps.push(...chosen.effects(actionSteps));
    else rule.steps.push(...actionSteps);
    if (ended && !(kind === 'action' && this.hostRun)) rule.steps.push(ended);
    // Task RD4: v1's runActionDetailed rolls the Doomsday Potion after the action's steps and reports its own lines.
    if (kind === 'action' && input.doomsday !== undefined) {
      rule.steps.push(...this.doomsday(input, path));
      rule.presentation = { ...rule.presentation, explicitReport: true };
    }
    if (kind === 'trigger') this.triggerFear(input, path, rule);
    if (input.bloodAutomation !== undefined) flag(input.bloodAutomation, `${path}/bloodAutomation`);
    if (report) rule.steps.push({ type: 'report', text: text(report.text, `${path}/report/text`, true),
      values: { amount: formula('max(0, results.reportAmount)') } });
    // Task J0: v1 summonEntities runs the action (cost, uses, steps, report) and then adds the chosen Entities.
    if (kind === 'action' && input.summon !== undefined) {
      const summon = object(input.summon, `${path}/summon`, ['count']);
      rule.steps.push({ type: 'summonEntities', count: this.amount(summon.count, `${path}/summon/count`) });
    }
    // Task J4: card vaulting and chosen effects run after the action's cost, uses, steps and report (v1's runActionDetailed).
    if (kind === 'action' && input.codexSwap !== undefined)
      rule.steps.push({ type: 'moveCard', operation: 'swap', prompt: 'Choose a card from your vault.' });
    if (kind === 'action' && input.channelRawPower !== undefined) rule.steps.push(...this.channelRawPower(input.channelRawPower, `${path}/channelRawPower`));
    if (kind === 'action' && input.chooseEffects !== undefined) {
      rule.steps.push(...this.chooseEffects(input.chooseEffects, `${path}/chooseEffects`));
      // The report lists v1's "Gained <effect>: <benefit>." lines, not the applied effects.
      rule.presentation = { ...rule.presentation, explicitReport: true };
    }
    if (kind === 'trigger' && input.vaultSource !== undefined) {
      if (!flag(input.vaultSource, `${path}/vaultSource`)) reject(`${path}/vaultSource`, 'v1-ambiguous', 'vaultSource is only read when true; remove it');
      // v1's host vaults the card of a feature action after its roll (a card source, or the Copycat row a borrowed card lives on).
      if (this.category !== 'domain-cards')
        reject(`${path}/vaultSource`, 'v1-ambiguous', 'v1 vaults a domain card after its roll; only a domain card can be vaulted');
      rule.steps.push({ type: 'moveCard', operation: 'vault' });
    }
    // Task J1: v1 adds the form effect after running the action (cost, uses, steps, report). v1 logs no line for the form effect it
    // adds or replaces, only its own: without steps of the action's own, the report keeps the cost line and the report steps.
    if (transform) {
      rule.steps.push(transform.step);
      if (input.steps === undefined && input.toggleEffect === undefined && input.endEffect === undefined)
        rule.presentation = { ...rule.presentation, explicitReport: true };
    }
    // v1 sends the reroll from the chat card once the host has paid for the trigger.
    if (posted?.repeat) rule.steps.push(posted.repeat);
    if (modeAction === 'shiftStance') this.shiftStance(rule, path);
    if (modeAction === 'refocus') this.refocus(rule, path);
    if (kind === 'option' && input.consumeItem !== undefined && flag(input.consumeItem, `${path}/consumeItem`)
        && this.category !== 'items' && this.category !== 'consumables')
      reject(`${path}/consumeItem`, 'v1-ambiguous', 'Only an inventory source can consume its own stock');
    const keepItem = input.keepItem !== undefined && flag(input.keepItem, `${path}/keepItem`);
    // Task RD1: v1's rest consumes one of a consumable whatever its keepItem; only the sheet button reads keepItem.
    if (kind === 'action' && this.category === 'consumables' && keepItem && rule.trigger.type === 'action' && rule.trigger.timing === 'downtime')
      reject(`${path}/keepItem`, 'v1-ambiguous', 'v1\'s rest consumes the consumable of a downtime move whatever keepItem says; remove keepItem');
    // Task RD2: a rest benefit consumes its item only through its own `consumeItem` (v1's rest, `restBenefit`).
    if (kind === 'action' && this.category === 'consumables' && !keepItem && this.restPath !== path) rule.steps.push(...this.consumeUnit(portions));
    else if (kind === 'option' && input.consumeItem !== undefined && flag(input.consumeItem, `${path}/consumeItem`))
      rule.steps.push({ type: 'consumeItem', amount: 1 });
    if (kind === 'action' && (input.downtime !== undefined || mutagens)) this.downtime(input.downtime ?? {}, `${path}/downtime`, rule, !!mutagens);
    if (gates.length) rule.condition = formula(gates.map(gate => `(${gate})`).join(' && '));
    if (kind !== 'option' && (input.followUpAction !== undefined || input.chatDamage !== undefined)) this.chatFollowUp(input, path, kind, rule);
    if (kind !== 'option') this.chatInvite(input, path, rule);
    if (kind === 'option' && !active) this.optionConsequences(input, path, rule, legacyId);
    return rule;
  }

  /**
   * Task RD4: v1 `Automation.deathMove`, read by the host's death resolution (`DeathMoves`, `deathSources`) from the source's row,
   * becomes a death-move declaration in an unconditional passive rule (`death-move`); the resolution stays code-owned. The source's
   * `uses` become the declaration's `counter` for the kinds whose use the host spends (`DeathMoves.use`). A `lifeWard` source declares
   * nothing itself: v1 reads its kind only to run its targeted action's ward (the ward effect declares it, see `effect`).
   */
  private deathMoveDeclaration(input: LegacyObject, path: string): Rule | undefined {
    if (this.effectContext || this.attached)
      reject(path, 'v1-ambiguous', 'v1 reads a death move only from a character\'s feature, heritage, card, armor or item row; remove deathMove');
    if (this.category === 'weapons')
      reject(path, 'v1-ambiguous', 'v1 reads no death move from a weapon; remove deathMove');
    const definition = object(input.deathMove, path, ['kind', 'moves', 'bonus']);
    const kind = oneOf(definition.kind, DEATH_MOVE_KINDS, `${path}/kind`);
    this.deathKind = kind;
    const step: Extract<Step, { type: 'deathMove' }> = { type: 'deathMove', kind };
    if (definition.moves !== undefined) {
      const moves = array(definition.moves, `${path}/moves`).map((move, i) => oneOf(move, ['risk', 'avoid'] as const, `${path}/moves/${i}`));
      if (!moves.length || new Set(moves).size !== moves.length) reject(`${path}/moves`, 'v1-shape', 'moves lists risk and/or avoid once each');
      step.moves = moves;
    }
    if (definition.bonus !== undefined) {
      const bonus = numeric(definition.bonus, `${path}/bonus`);
      if (!Number.isInteger(bonus) || bonus < -100 || bonus > 100) reject(`${path}/bonus`, 'v1-bounds', 'bonus must be a whole number from -100 to 100');
      step.bonus = bonus;
    }
    if (input.uses !== undefined) {
      // v1's host checks and spends the source's use for these kinds only; for the others it shows a spent use without honoring it.
      if (!['hopeSpend', 'mask', 'spectral', 'egg', 'battleHardened', 'unbreakable'].includes(kind))
        reject(`${path}/kind`, 'v1-ambiguous', `v1's host never spends a use of a ${kind} death move but shows it as blocked once the source's uses are spent; remove uses`);
      step.counter = 'source';
    }
    if (kind === 'lifeWard') {
      if (step.moves !== undefined || step.bonus !== undefined)
        reject(path, 'v1-ambiguous', 'v1 reads neither moves nor bonus of a Life Ward; remove them');
      return undefined;
    }
    return { id: 'death-move', trigger: { type: 'passive' }, steps: [step] };
  }

  /**
   * Task RD4: a v1 action with `deathMove` is a button that opens the death-move dialog with that move chosen (view.ts
   * `routeDeathAction`), resolved by the host: a `deathMove {move}` action. v1's button is blocked by the death state checks of
   * `actionBlocker` (the sheet's `deathMoveAvailability`) and then the source's spent uses, which a deferred use reads without
   * spending (the host spends it when the dialog's move is confirmed).
   */
  private deathMoveAction(input: LegacyObject, path: string): Rule {
    for (const key of Object.keys(input))
      if (!['id', 'label', 'description', 'texts', 'deathMove', 'usesSource'].includes(key))
        reject(pointer(path, key), 'v1-ambiguous', `v1 opens the death-move dialog for this action and ignores ${key}; remove it`);
    const legacyId = identifier(input.id, `${path}/id`);
    const id = `action-${legacyId}`;
    if (this.ids.has(id)) reject(`${path}/id`, 'v1-ambiguous', `Duplicate action ID "${legacyId}", including conditional entries`);
    this.ids.add(id);
    const move = oneOf(input.deathMove, DEATH_MOVES, `${path}/deathMove`);
    const usesSource = input.usesSource === undefined || flag(input.usesSource, `${path}/usesSource`);
    const rule: Rule = { id, label: text(input.label, `${path}/label`), trigger: { type: 'action', timing: 'action', visibility: 'sheet' }, steps: [
      ...usesSource && this.sourceLimit ? [{ type: 'use', counter: 'source', deferred: true } as const] : [],
      { type: 'deathMove', move }] };
    if (input.description !== undefined) rule.description = text(input.description, `${path}/description`, true);
    if (input.texts !== undefined) rule.texts = texts(input.texts, `${path}/texts`);
    return rule;
  }

  /**
   * Task RD4: v1 `doomsday` (rollDoomsday): a d12 per Hope slot in turn (2d12 keep the higher while the slot is marked); below 12 the slot
   * is crossed out, a 12 stops the rolls, clears every recoverable HP and all Stress and adds the effect; the scars are marked at the end.
   * Without a repeat-until step the slots' dice are rolled at once (each slot reads only its own dice, so the results before the first 12
   * are what v1 rolls one at a time) and the run reports and applies the slots up to the first 12, as v1 does.
   */
  private doomsday(input: LegacyObject, path: string): Step[] {
    for (const key of Object.keys(input))
      if (!['id', 'label', 'description', 'texts', 'doomsday', 'cost', 'uses', 'usesSource', 'keepItem', 'confirm'].includes(key))
        reject(pointer(path, key), 'v1-ambiguous', `v1 reports the Doomsday rolls in its own lines, which v2 keeps only without ${key}; keep ${key} in another action`);
    const definition = object(input.doomsday, `${path}/doomsday`, ['effect']);
    const effect = this.effect(definition.effect, `${path}/doomsday/effect`);
    const index = 'locals.doomDie.index';
    const result = `coalesce(at(results.doomResults, ${index}), 0)`;
    return [
      { type: 'let', as: 'doomSlots', value: formula('actor.tracks.hope.max') },
      { type: 'let', as: 'doomMarked', value: formula('actor.tracks.hope.current') },
      { type: 'branch', condition: formula('results.doomSlots > 0'), else: [{ type: 'report', text: 'no Hope slots to roll' }], then: [
        { type: 'roll', dice: { count: formula('results.doomSlots'), sides: 12 }, as: 'doomFirst' },
        { type: 'roll', dice: { count: formula('results.doomSlots'), sides: 12 }, as: 'doomSecond' },
        { type: 'forEach', collection: formula('results.doomFirst.dice'), item: 'doomDie', maxIterations: 100, steps: [],
          collect: formula(`${index} < results.doomMarked ? max(locals.doomDie.face, coalesce(at(results.doomSecond.faces, ${index}), 0)) : locals.doomDie.face`),
          as: 'doomResults' },
        { type: 'forEach', collection: formula('results.doomFirst.dice'), item: 'doomDie', maxIterations: 100, steps: [],
          collect: formula(`${result} >= 12 ? ${index} : results.doomSlots`), as: 'doomStops' },
        { type: 'let', as: 'doomStop', value: formula('minOf(results.doomStops, results.doomSlots)') },
        { type: 'forEach', collection: formula('results.doomFirst.dice'), item: 'doomDie', maxIterations: 100, steps: [
          { type: 'branch', condition: formula(`${index} <= results.doomStop`), then: [
            { type: 'report', text: 'Hope slot {slot}{marked}: {result}: {outcome}', values: {
              slot: formula(`${index} + 1`),
              marked: formula(`${index} < results.doomMarked ? " (marked, 2d12 keep highest)" : ""`),
              result: formula(result),
              outcome: formula(`${index} == results.doomStop ? "stopped rolling" : "crossed out (scar)"`) } },
            { type: 'branch', condition: formula(`${index} == results.doomStop`), then: [
              { type: 'change', resource: { track: 'hp' }, operation: 'clear', amount: 'all', as: 'doomHp' },
              { type: 'change', resource: { track: 'stress' }, operation: 'clear', amount: 'all', as: 'doomStress' },
              { type: 'report', text: 'cleared {hp} HP and {stress} Stress', values: { hp: formula('results.doomHp'), stress: formula('results.doomStress') } },
              { type: 'applyEffect', effect },
              { type: 'report', text: `gained ${effect.name.replace(/[{}]/g, brace => brace + brace)}` },
            ] },
          ] },
        ] },
        { type: 'branch', condition: formula('results.doomStop > 0'), then: [
          { type: 'change', resource: { track: 'scars' }, operation: 'mark', amount: formula('results.doomStop') },
          { type: 'report', text: 'gained {count} scar{plural}', values: { count: formula('results.doomStop'), plural: formula('results.doomStop == 1 ? "" : "s"') } },
        ] },
      ] },
    ];
  }

  /**
   * Task J5: v1 `ActionDef.mutagens` (Blood Hunter's Mutagens, a downtime move whose brew the rest adds after its refresh). The player
   * picks a trait to raise, a different trait to lower and the benefits (`choose` steps the rest dialog asks); the rule applies the
   * trait effect `Mutagens` (modifiers of `traitBonus`, raised by `traitBonusByFeature`), each picked benefit's effect and, when
   * more than one benefit was picked, pays `extraBenefitCost` and applies the HP lock `Volatile Toxins` (`lockedHp` of that HP cost). v1
   * runs the action's cost, uses and steps around its brew; a rule without the fields v1 would run there is the only form converted.
   */
  private mutagens(input: LegacyObject, path: string): Step[] {
    const at = `${path}/mutagens`;
    if (input.timing !== 'downtime') reject(`${path}/timing`, 'v1-ambiguous', 'v1 brews mutagens only as a downtime move of the rest; set timing to "downtime"');
    for (const key of Object.keys(input))
      if (!['id', 'label', 'description', 'texts', 'timing', 'downtime', 'mutagens'].includes(key))
        reject(pointer(path, key), 'v1-ambiguous', `v1 pays its own cost around the brew and runs ${key} beside it; keep ${key} out of a mutagens action`);
    if (isObject(input.downtime)) for (const key of Object.keys(input.downtime))
      if (!['rest', 'additional'].includes(key)) reject(`${path}/downtime/${key}`, 'v1-ambiguous', `v1 brews mutagens after the rest and never reads downtime.${key} for it`);
    const definition = object(input.mutagens, at, ['traitBonus', 'traitBonusByFeature', 'maxBenefitsByFeature', 'extraBenefitCost', 'benefits']);
    const whole = (value: unknown, where: string, min: number, max: number) => {
      const n = numeric(value, where);
      if (!Number.isInteger(n) || n < min || n > max) reject(where, 'v1-bounds', `Expected a whole number from ${min} to ${max}`);
      return n;
    };
    // v1 starts from the base value and lets each feature it holds override it in the declared order (mutagenChoices).
    const byFeature = (field: 'traitBonusByFeature' | 'maxBenefitsByFeature', base: number, max: number): NumberValue => {
      if (definition[field] === undefined) return base;
      const entries = Object.entries(object(definition[field], `${at}/${field}`));
      if (entries.length > 16) reject(`${at}/${field}`, 'v1-bounds', 'At most 16 features can override a mutagen value');
      return formula(entries.reduce((otherwise, [feature, value]) =>
        `hasFeature(${JSON.stringify(text(feature, `${at}/${field}`))}) ? ${whole(value, `${at}/${field}/${feature}`, 1, max)} : (${otherwise})`, String(base)));
    };
    const bonus = byFeature('traitBonusByFeature', whole(definition.traitBonus, `${at}/traitBonus`, 1, 100), 100);
    const maxBenefits = byFeature('maxBenefitsByFeature', 1, 64);
    const benefitList = array(definition.benefits, `${at}/benefits`);
    if (!benefitList.length || benefitList.length > 64) reject(`${at}/benefits`, 'v1-bounds', 'A mutagen action offers 1-64 benefits');
    const ids = new Set<string>();
    const names = new Set<string>(['Mutagens', 'Volatile Toxins']);
    const benefits = benefitList.map((value, i) => {
      const where = `${at}/benefits/${i}`;
      const item = object(value, where, ['id', 'requiresFeature', 'effect']);
      const id = identifier(item.id, `${where}/id`);
      if (ids.has(id)) reject(`${where}/id`, 'v1-ambiguous', `Duplicate mutagen benefit "${id}"`);
      ids.add(id);
      const effect = this.effect(item.effect, `${where}/effect`);
      if (names.has(effect.name)) reject(`${where}/effect/name`, 'v1-ambiguous', `v1 replaces an effect of the same name, so "${effect.name}" cannot be offered twice or as the trait effect`);
      names.add(effect.name);
      if (effect.duration !== 'rest') reject(`${where}/effect/until`, 'v1-ambiguous', 'A mutagen effect lasts until the next rest');
      return { id, effect, ...item.requiresFeature !== undefined && { requiresFeature: text(item.requiresFeature, `${where}/requiresFeature`) } };
    });
    const traitEffect: Effect = { key: 'Mutagens', name: 'Mutagens', kind: 'buff', duration: 'rest', stacking: 'replaceKey',
      text: '+{bonus} {increase}, -{bonus} {decrease}.',
      bindings: { increase: formula('coalesce(first(results.increase), "")'), decrease: formula('coalesce(first(results.decrease), "")'), bonus },
      automation: { rules: [{ id: 'mutagen-traits', trigger: { type: 'passive' }, steps: TRAITS.map(trait => ({ type: 'modify' as const,
        stat: `trait.${trait}` as Stat,
        value: formula(`params.increase == ${JSON.stringify(trait)} ? params.bonus : (params.decrease == ${JSON.stringify(trait)} ? -params.bonus : 0)`) })) }] } };
    const picks = (as: string, prompt: string): Step => ({ type: 'choose', prompt, options: TRAITS.map(trait => ({ id: trait, label: trait })), min: 1, max: 1, as });
    const steps: Step[] = [picks('increase', 'Trait to increase'), picks('decrease', 'Trait to decrease'),
      { type: 'choose', prompt: 'Mutagen benefits', min: 1, max: maxBenefits, ...typeof maxBenefits === 'object' && { maxLimit: benefits.length }, as: 'benefits',
        options: benefits.map(({ id, effect, requiresFeature }) => ({ id, label: effect.name,
          ...requiresFeature !== undefined && { condition: formula(`hasFeature(${JSON.stringify(requiresFeature)})`) } })) },
      { type: 'require', when: formula('coalesce(first(results.increase), "") != coalesce(first(results.decrease), "")'), unavailable: 'Mutagens: choose two different traits to increase and decrease.' }];
    // v1 pays the extra cost when more than one benefit is picked, and then locks the HP that cost marked until the next rest.
    const extra = definition.extraBenefitCost === undefined ? [] : Object.entries(object(definition.extraBenefitCost, `${at}/extraBenefitCost`));
    const spends: Step[] = extra.map(([key, value]) => {
      const amount = this.amount(value, `${at}/extraBenefitCost/${key}`);
      if (typeof amount === 'number' && amount < 0) reject(`${at}/extraBenefitCost/${key}`, 'v1-cost', 'Costs cannot be negative');
      return { type: 'spend', resource: this.resource(key, `${at}/extraBenefitCost/${key}`, true), amount };
    });
    const hp = extra.find(([key]) => key === 'hp')?.[1];
    if (hp !== undefined && typeof hp !== 'number') reject(`${at}/extraBenefitCost/hp`, 'v1-ambiguous', 'The HP an extra benefit locks is a whole number');
    const manyBenefits = formula('count(results.benefits) > 1');
    if (spends.length) steps.push({ type: 'branch', condition: manyBenefits, then: spends });
    steps.push({ type: 'applyEffect', effect: traitEffect });
    for (const { id, effect } of benefits)
      steps.push({ type: 'branch', condition: formula(`contains(results.benefits, ${JSON.stringify(id)})`), then: [{ type: 'applyEffect', effect }] });
    if (typeof hp === 'number' && hp > 0)
      steps.push({ type: 'branch', condition: manyBenefits, then: [{ type: 'applyEffect', effect: { key: 'Volatile Toxins', name: 'Volatile Toxins',
        kind: 'debuff', duration: 'rest', stacking: 'replaceKey', lockedHp: whole(hp, `${at}/extraBenefitCost/hp`, 1, 1000),
        text: 'This marked HP cannot be cleared until your next rest.' } }] });
    return steps;
  }

  /**
   * Task K4: v1 `Automation.partyDowntime` (Martial Preparation: v1's host, `WarriorAutomation.synchronizeDowntime`, gives every other
   * party sheet an effect carrying a copy of the source's downtime actions). The source keeps only two host-applied watch rules: while
   * it is held, a manual grant effect (applied when the source appears, unless one is held) that links an effect named after the source to the whole party (`Effect.linked {to: party}`,
   * K2's `LinkedGrants`), and the removal of the grant when the source leaves. The linked effect carries
   * the source's actions, so each member (the source's owner too) takes the move from the rest dialog (RD1 lists the downtime actions
   * of active v2 effects).
   */
  private partyDowntime(input: LegacyObject, path: string): Rule[] {
    const at = `${path}/partyDowntime`;
    if (!flag(input.partyDowntime, at)) reject(at, 'v1-ambiguous', 'partyDowntime is only read when true; remove it');
    if (this.category !== undefined && this.category !== 'classes')
      reject(at, 'v1-ambiguous', 'v1\'s host reads partyDowntime from the features of a character only (a class or subclass feature)');
    const name = this.sourceName;
    if (!name) reject(at, 'v1-ambiguous', 'The shared move is named after its source, which is not known here');
    const actions = Array.isArray(input.actions) ? input.actions : [];
    if (!actions.length || actions.some(action => !isObject(action) || action.timing !== 'downtime'))
      reject(`${path}/actions`, 'v1-ambiguous', 'partyDowntime shares the downtime actions of the source with the party; every action of the source must have timing "downtime"');
    if (input.conditionalActions !== undefined)
      reject(`${path}/conditionalActions`, 'v1-ambiguous', 'v1\'s host shares the actions of the source only, not its conditional actions');
    const shared = new SourceConverter(undefined, { counter: false, die: false, name }).convert({ actions }, path);
    const link: Effect = { key: name, name, kind: 'buff', duration: 'manual', stacking: 'replaceKey',
      text: `Your party can take the ${name} downtime move.`, automation: shared };
    const grantKey = `${name} (party)`;
    const grant: Effect = { key: grantKey, name: grantKey, kind: 'buff', duration: 'manual', stacking: 'replaceKey',
      text: `The ${name} downtime move is shared with the party.`, linked: { to: 'party', effect: link } };
    return [
      { id: 'party-downtime-grant', trigger: { type: 'watch', condition: formula('true'), edge: 'enter' },
        condition: formula(`!hasEffect(${JSON.stringify(grantKey)})`), steps: [{ type: 'applyEffect', effect: grant }] },
      { id: 'party-downtime-revoke', trigger: { type: 'watch', condition: formula('true'), edge: 'exit' },
        steps: [{ type: 'removeEffect', key: grantKey, fromSource: true }] },
    ];
  }

  /**
   * Task J2: v1 `requiresCompanion` and `companion` on a sheet action. Both block the action with "Your companion is unavailable"
   * (actionBlocker, after the Hope minimum). `comfortHope` gains one Hope (capped, "gained N Hope"); `comfortStress` clears one
   * owner Stress and one companion Stress (the `companionStress` track) and reports v1's single line "cleared N owner Stress and
   * M companion Stress" (`explicitReport`), so beside it only the fields whose report lines v1 also omits or puts first (the
   * cost) may appear.
   */
  private companionAction(input: LegacyObject, path: string): { blocker: Gate; steps: Step[]; explicit: boolean } | undefined {
    const requires = input.requiresCompanion !== undefined && flag(input.requiresCompanion, `${path}/requiresCompanion`);
    const kind = input.companion === undefined ? undefined : oneOf(input.companion, ['comfortHope', 'comfortStress'], `${path}/companion`);
    if (!requires && !kind) return undefined;
    const blocker: Gate = { rank: 44, step: { type: 'require', when: formula('companionAvailable()'), unavailable: 'Your companion is unavailable' } };
    if (kind === 'comfortHope')
      return { blocker, explicit: false, steps: [{ type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: 1 }] };
    if (kind === 'comfortStress') {
      const allowed = ['id', 'label', 'description', 'texts', 'uses', 'usesSource', 'cost', 'requiresResource', 'resourceEmpty',
        'requiresEffect', 'excludesEffect', 'requiresFeature', 'excludesFeature', 'minimumHope', 'requiresZeroHope', 'loadoutDomain',
        'confirm', 'timing', 'chatOnly', 'requiresCompanion', 'companion'];
      for (const key of Object.keys(input)) if (!allowed.includes(key))
        reject(pointer(path, key), 'v1-ambiguous', `v1 reports comfortStress as one line before the lines of ${key}; keep ${key} in another action`);
      return { blocker, explicit: true, steps: [
        { type: 'change', resource: { track: 'stress' }, operation: 'clear', amount: 1, as: 'ownerCleared' },
        { type: 'change', resource: { track: 'companionStress' }, operation: 'clear', amount: 1, as: 'companionCleared' },
        { type: 'report', text: 'cleared {owner} owner Stress and {companion} companion Stress',
          values: { owner: formula('results.ownerCleared'), companion: formula('results.companionCleared') } },
      ] };
    }
    return { blocker, explicit: false, steps: [] };
  }

  /**
   * Task K7: v1 `ActionDef.target`, `transferHope` and `distributeHope` (v1's host, `OnlineSessionServer.handleFeature`), with the
   * host-linked actor data (schema reference, "Host-linked actors (K7)"): the sheet stages another character from its host-linked
   * copy and the batch applies the change to that character's live sheet.
   * - `target: "actor"` asks for one character of a connected player (`selectTargets from: "connectedParty"`; not the acting
   *   character with `excludeSourceActor` or `transferHope`) after the costs and uses (which v1's sheet checks before it asks; the
   *   run commits nothing before it completes), and runs the action's steps on it: its core
   *   track changes and its effects (`forEach` over the choice, each step's `target`). v1's host reads a step's amount from the
   *   target's sheet, so only literal and dice amounts convert.
   * - `transferHope` (with `target: "actor"`) asks how much Hope to give (1 to the smaller of the character's Hope and the target's
   *   Hope room; v1 refuses an amount the target cannot receive), spends it and gives it to the target.
   * - `distributeHope: N` asks for 1 to N other characters with a saved sheet (`allActors`) and the Hope each gains (each at least 1
   *   and within the character's Hope room, at most N in all), as v1's host checks the allocations.
   * Task K8: `party` and `allActors` run the steps on every connected party member or every character with a saved sheet, the
   * acting character included, without a prompt (`selectTargets {all: true}`); `anyActor` asks for any active actor, NPC tokens
   * included (`selectTargets from: "anyActor"`, identity-only `sheetless` snapshots).
   */
  private targeting(input: LegacyObject, path: string, kind: 'action' | 'trigger'): { select: Step[]; wrap(steps: Step[]): Step[] } | undefined {
    if (input.splendorAction !== undefined) return undefined;
    const transfer = input.transferHope !== undefined && flag(input.transferHope, `${path}/transferHope`);
    if (input.transferHope !== undefined && !transfer) reject(`${path}/transferHope`, 'v1-ambiguous', 'transferHope is only read when true; remove it');
    const exclude = input.excludeSourceActor !== undefined && flag(input.excludeSourceActor, `${path}/excludeSourceActor`);
    const allowed = [...COMMON, 'target', 'excludeSourceActor', 'transferHope', 'distributeHope', 'timing', 'confirm', 'chatOnly', 'keepItem',
      'endEffect', 'hostOwned', ...kind === 'trigger' ? ['on', 'when', 'die', 'criticalOnly', 'failedOnly', 'successIfKnown', 'audience',
        'exclusiveRollGroup', 'repeatable', 'rollSection', 'difficulty', 'excludeRolls', 'weaponAttack', 'anyWeapon', 'primaryWeapon',
        'magicAction', 'weaponRange', 'weaponRanges', 'weapon', 'damageSource', 'spellDomain', 'containsDie', 'matchResource'] : []];
    if (input.distributeHope !== undefined) {
      if (kind !== 'action') reject(`${path}/distributeHope`, 'v1-ambiguous', 'v1 distributes Hope only from a sheet action');
      if (input.target !== undefined || transfer || exclude)
        reject(`${path}/distributeHope`, 'v1-ambiguous', 'v1 distributes Hope among the characters it lists and ignores a target beside it; remove target, transferHope and excludeSourceActor');
      for (const key of Object.keys(input)) if (!allowed.includes(key))
        reject(pointer(path, key), 'v1-ambiguous', `v1 opens the Hope distribution for this action and ignores ${key}; keep ${key} in another action`);
      const total = numeric(input.distributeHope, `${path}/distributeHope`);
      if (!Number.isInteger(total) || total < 1 || total > 100)
        reject(`${path}/distributeHope`, 'v1-bounds', 'distributeHope must be a whole number from 1 to 100');
      const room = 'locals.recipient.tracks.hope.max - locals.recipient.tracks.hope.current';
      return {
        select: [{ type: 'selectTargets', prompt: `Choose other characters to gain Hope (${total} Hope in all)`, from: 'allActors',
          includeSelf: false, min: 1, max: total, as: 'recipients' }],
        wrap: steps => [
          { type: 'forEach', collection: formula('results.recipients'), item: 'recipient', maxIterations: total, steps: [
            { type: 'require', when: formula(`${room} >= 1`), unavailable: 'That character cannot receive that much Hope.' },
            { type: 'requestAmount', prompt: 'Hope to give', min: 1, max: formula(`min(${total} - count(results.recipients) + 1, ${room})`),
              maxLimit: total, as: 'share', unavailable: 'That character cannot receive that much Hope.' },
            { type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: formula('results.share'), target: formula('locals.recipient') },
          ], collect: formula('results.share'), as: 'shares' },
          { type: 'require', when: formula(`sum(results.shares) <= ${total}`), unavailable: `Distribute 1 to ${total} Hope.` },
          ...steps],
      };
    }
    if (input.target === undefined) {
      if (transfer) reject(`${path}/transferHope`, 'v1-ambiguous', 'v1 transfers Hope only to the chosen target of an action with target "actor"');
      return undefined;
    }
    const mode = oneOf(input.target, ['actor', 'anyActor', 'party', 'allActors'] as const, `${path}/target`);
    if (transfer && mode !== 'actor') reject(`${path}/transferHope`, 'v1-ambiguous', 'v1 transfers Hope only to the one chosen target of target "actor"');
    if ((mode === 'party' || mode === 'allActors') && exclude)
      reject(`${path}/excludeSourceActor`, 'v1-ambiguous', `v1's ${mode} targets always include the acting character, so excludeSourceActor refuses every use; remove it`);
    if (transfer && kind !== 'action') reject(`${path}/transferHope`, 'v1-ambiguous', 'v1 transfers Hope only from a sheet action');
    for (const key of Object.keys(input)) if (!allowed.includes(key) && key !== 'distributeHope')
      reject(pointer(path, key), 'v1-ambiguous', `v1's host applies a target action's steps to the target and resolves ${key} on its own path; keep ${key} in another action`);
    if (input.steps !== undefined) array(input.steps, `${path}/steps`).forEach((step, i) => {
      if (isObject(step) && typeof step.amount === 'string' && step.amount.includes('@'))
        reject(`${path}/steps/${i}/amount`, 'v1-ambiguous', "v1's host reads a targeted step's amount from the target's sheet; use a number or dice");
    });
    // Task RD4: v1's host resolves a Life Ward source's target itself: another player's character, offline ones included, never the
    // caster (its lifeWard branch of the feature action), which is a character with a saved sheet other than the caster.
    if (this.deathKind === 'lifeWard') {
      if (mode !== 'actor' || transfer || exclude || kind !== 'action')
        reject(`${path}/target`, 'v1-ambiguous', 'v1\'s host gives a Life Ward to one chosen ally, whatever the target mode; use target "actor"');
      return {
        select: [{ type: 'selectTargets', prompt: 'Choose an ally', from: 'allActors', includeSelf: false, min: 1, max: 1, as: 'targets' }],
        wrap: steps => [{ type: 'forEach', collection: formula('results.targets'), item: 'target', maxIterations: 1,
          steps: this.retarget(steps, formula('locals.target'), `${path}/steps`) }],
      };
    }
    // Task K8: `party` (every character of a connected player, v1 `resolveFeatureTargets`) and `allActors` (every active character
    // with a saved sheet), the acting character included, without a prompt: the steps run on each of them.
    if (mode === 'party' || mode === 'allActors') return {
      select: [{ type: 'selectTargets', prompt: mode === 'party' ? 'The connected party' : 'Every character', all: true,
        from: mode === 'party' ? 'connectedParty' : 'allActors', includeSelf: true, min: 0, max: 100, as: 'targets' }],
      wrap: steps => [{ type: 'forEach', collection: formula('results.targets'), item: 'target', maxIterations: 100,
        steps: this.retarget(steps, formula('locals.target'), `${path}/steps`) }],
    };
    // Task K8: `anyActor` asks for any active actor, NPC tokens and characters without a sheet included (known by identity only,
    // so only effects convert for it: a track change on such an actor fails the run, as v1's host had no track to change).
    return {
      select: [{ type: 'selectTargets', prompt: 'Choose a character', from: mode === 'anyActor' ? 'anyActor' : 'connectedParty',
        includeSelf: !exclude && !transfer, min: 1, max: 1, as: 'targets' }],
      wrap: steps => [{ type: 'forEach', collection: formula('results.targets'), item: 'target', maxIterations: 1, steps: [
        ...transfer ? [
          { type: 'require', when: formula('locals.target.tracks.hope.current < locals.target.tracks.hope.max'), unavailable: 'The ally cannot receive that much Hope.' },
          { type: 'requestAmount', prompt: 'Hope to give', min: 1, maxLimit: 1000, as: 'amount', unavailable: 'The ally cannot receive that much Hope.',
            max: formula('min(actor.tracks.hope.current, locals.target.tracks.hope.max - locals.target.tracks.hope.current)') },
          { type: 'spend', resource: { track: 'hope' }, amount: formula('results.amount') },
          { type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: formula('results.amount'), target: formula('locals.target') },
        ] as Step[] : [],
        ...this.retarget(steps, formula('locals.target'), `${path}/steps`)] }],
    };
  }

  /** Task K7: the steps of a target action, run on the target (`target` of each core track change and effect step). */
  private retarget(steps: Step[], target: Expression, path: string): Step[] {
    return steps.map((step): Step => {
      switch (step.type) {
        case 'change':
          if (!('track' in step.resource) || !(CORE as readonly string[]).includes(step.resource.track))
            return reject(path, 'v1-ambiguous', "v1's host changes a target's custom resources from the target's own definitions; only core tracks convert");
          return { ...step, target };
        case 'applyEffect': return { ...step, target };
        case 'removeEffect':
          if (step.self) return reject(path, 'v1-ambiguous', 'An effect that ends itself has no target');
          return { ...step, target };
        case 'roll': case 'let': case 'report': return step;
        case 'branch': return { ...step, then: this.retarget(step.then, target, path), ...step.else && { else: this.retarget(step.else, target, path) } };
        default: return reject(path, 'v1-ambiguous', `v1's host applies a target action's steps to the target; a ${step.type} step has no target`);
      }
    });
  }

  /**
   * v1 `chatBenefits` (task G3b2): v1's host attaches the benefits to the report of an action it runs or of a roll trigger
   * (`actionBenefits` on the chat message), and other characters claim one from the chat. Each benefit becomes a claim rule of
   * the source, which the rule's `invite` names; `allowSourceOwner`, `chatBenefitLimit` and `excludeSourceActor` become the
   * invitation's fields.
   */
  private chatInvite(input: LegacyObject, path: string, rule: Rule): void {
    if (input.chatBenefits === undefined) {
      for (const field of ['allowSourceOwner', 'chatBenefitLimit', 'benefitsPerAmount'])
        if (input[field] !== undefined) reject(pointer(path, field), 'v1-ambiguous', `v1 reads ${field} only beside chatBenefits; remove it`);
      // v1's Splendor workflow also reads excludeSourceActor of a target action (task K3); a target action's chooses another
      // character (task K7, `targeting`).
      if (input.excludeSourceActor !== undefined && input.target === undefined)
        reject(`${path}/excludeSourceActor`, 'v1-unsupported', 'excludeSourceActor of an action without chatBenefits belongs to the Splendor workflow; no lossless conversion is defined');
      return;
    }
    const at = `${path}/chatBenefits`;
    // v1's host attaches the benefits of an action roll to the roll's own chat card; v2 invites from the run's report, which the
    // run posts once the roll is in chat (a documented difference of placement).
    if (rule.presentation?.noReport)
      reject(at, 'v1-ambiguous', 'v1 offers the benefits on the chat card of the roll its host makes for this rule, which has no report to carry an invitation');
    const benefits = array(input.chatBenefits, at);
    const claims = benefits.map((benefit, i) => this.chatBenefit(benefit, `${at}/${i}`, `${rule.id}-claim`));
    this.extraRules.push(...claims);
    const invite: NonNullable<Rule['invite']> = { rules: claims.map(claim => claim.id) };
    if (input.allowSourceOwner !== undefined && flag(input.allowSourceOwner, `${path}/allowSourceOwner`)) invite.allowSourceOwner = true;
    if (input.chatBenefitLimit !== undefined) {
      const limit = numeric(input.chatBenefitLimit, `${path}/chatBenefitLimit`);
      if (!Number.isInteger(limit) || limit < 1 || limit > 100)
        reject(`${path}/chatBenefitLimit`, 'v1-bounds', 'chatBenefitLimit must be a whole number from 1 to 100');
      invite.maxClaims = limit;
    }
    // Task K9: v1 `benefitsPerAmount` (Conjured Steeds): v1's host allows one claim per amount selected beyond the first (its
    // chatBenefitLimit, max(0, amount - 1)), replacing a declared chatBenefitLimit.
    if (input.benefitsPerAmount !== undefined && flag(input.benefitsPerAmount, `${path}/benefitsPerAmount`)) {
      if (input.selectAmount === undefined || input.actionRoll !== undefined || input.hostOwned !== true)
        reject(`${path}/benefitsPerAmount`, 'v1-ambiguous', "v1 limits the claims by the amount its host selects for a host-owned action with selectAmount; elsewhere it ignores benefitsPerAmount, so remove it");
      if (input.chatBenefitLimit !== undefined)
        reject(`${path}/chatBenefitLimit`, 'v1-ambiguous', 'v1 replaces chatBenefitLimit by the limit of benefitsPerAmount; remove one of them');
      invite.maxClaims = formula('max(0, results.amount - 1)');
    }
    if (input.excludeSourceActor !== undefined && flag(input.excludeSourceActor, `${path}/excludeSourceActor`)) invite.excludeSourceActor = true;
    if (invite.rules.length > 20) reject(at, 'v1-bounds', 'A report offers at most 20 benefits');
    rule.invite = invite;
  }

  /**
   * v1 `Automation.actionBenefits` (task G3b2): benefits a class feature adds to the report of another source's action, keyed by that
   * source's tag (`feat:Rally`). v1's host reads them from the character's features only. Each becomes a claim rule invited by that
   * tag (`trigger.invitedBy`).
   */
  private actionBenefits(value: unknown, path: string): void {
    if (this.category !== 'classes' || this.effectContext)
      reject(path, 'v1-ambiguous', "v1's host reads actionBenefits only from the character's class features; remove it");
    for (const [key, list] of Object.entries(object(value, path))) {
      const at = pointer(path, key);
      if (!/^(feat|card|weapon|armor|item):.+$/.test(key) || key.length > 300)
        reject(at, 'v1-reference', 'actionBenefits must be keyed by a source tag such as feat:<name>');
      const prefix = `claim-${key.replace(/[^A-Za-z0-9_-]/g, '-')}`.slice(0, 100);
      array(list, at).forEach((benefit, i) => {
        const claim = this.chatBenefit(benefit, `${at}/${i}`, prefix);
        if (claim.trigger.type === 'claim') claim.trigger.invitedBy = key;
        this.extraRules.push(claim);
      });
    }
  }

  /**
   * One v1 `ChatBenefit` as a claim rule: the claimant pays its `cost` and the host applies its `steps` (host effect stacking) and
   * reports its `report` line, titled by the benefit's label. `transferStress` (task G3c, Share the Burden) is the claimant's Stress
   * moved to the inviting character, who gains that much Hope; `featureAction` becomes `trigger.opens` (task G3x).
   */
  private chatBenefit(value: unknown, path: string, prefix: string): Rule {
    const input = object(value, path, ['id', 'label', 'texts', 'cost', 'steps', 'report', 'exclusiveClaim', 'sourceOnly',
      'transferStress', 'featureAction']);
    const id = `${prefix}-${identifier(input.id, `${path}/id`)}`;
    if (id.length > 128) reject(`${path}/id`, 'v1-id', 'ID is too long to retain its claim namespace in v2');
    if (this.ids.has(id)) reject(`${path}/id`, 'v1-ambiguous', `The claim rule "${id}" collides with another rule`);
    this.ids.add(id);
    const trigger: Extract<Trigger, { type: 'claim' }> = { type: 'claim' };
    if (input.exclusiveClaim !== undefined && flag(input.exclusiveClaim, `${path}/exclusiveClaim`)) trigger.exclusive = true;
    if (input.sourceOnly !== undefined && flag(input.sourceOnly, `${path}/sourceOnly`)) trigger.sourceOnly = true;
    const rule: Rule = { id, label: text(input.label, `${path}/label`), trigger, steps: [] };
    if (input.texts !== undefined) rule.texts = texts(input.texts, `${path}/texts`);
    const costs = input.cost === undefined ? [] : Object.entries(object(input.cost, `${path}/cost`));
    for (const [key, value] of costs) {
      const resource = this.resource(key, pointer(`${path}/cost`, key), true);
      if (!('track' in resource)) reject(pointer(`${path}/cost`, key), 'v1-unsupported', 'A claim pays only from the claimant\x27s core tracks');
      const amount = this.amount(value, pointer(`${path}/cost`, key));
      if (typeof amount === 'number' && amount < 0) reject(pointer(`${path}/cost`, key), 'v1-cost', 'Costs cannot be negative');
      rule.steps.push({ type: 'spend', resource, amount });
    }
    const hostRun = this.hostRun, sweep = this.sweep, claimEffects = this.claimEffects;
    // v1's host applies a claimed benefit's steps (applyFeatureSteps): host effect stacking, without the feature action's sweep.
    // Task K9: its effects may require the caster's effect (requiresSourceEffect).
    this.hostRun = true; this.sweep = false; this.claimEffects = true;
    const transfer = input.transferStress !== undefined && flag(input.transferStress, `${path}/transferStress`);
    // v1's host transfers Stress instead of applying the benefit's steps.
    if (transfer && input.steps !== undefined && array(input.steps, `${path}/steps`).length)
      reject(`${path}/steps`, 'v1-ambiguous', "v1's host applies a transferStress benefit's transfer and ignores its steps; remove them");
    const steps = transfer ? this.stressTransfer() : input.steps === undefined ? [] : this.steps(input.steps, `${path}/steps`);
    this.hostRun = hostRun; this.sweep = sweep; this.claimEffects = claimEffects;
    walkV2(steps, step => {
      if ((step.type === 'change' || step.type === 'spend') && !('track' in step.resource))
        reject(`${path}/steps`, 'v1-unsupported', 'A claim changes only the claimant\x27s core tracks');
    });
    // v1 refuses a paid claim that would clear HP when no HP can be recovered, before it pays ("There is no recoverable HP to clear.
    // No Stress was marked."). The first step clears the HP first, so a run that cleared nothing fails before the spends; the
    // order of two different tracks changes nothing else.
    const clearsHp = (step: Step) => step.type === 'change' && step.operation === 'clear' && 'track' in step.resource && step.resource.track === 'hp';
    let walked = false;
    walkV2(steps, step => { walked ||= clearsHp(step); });
    if (rule.steps.length && walked) {
      const first = steps[0];
      if (!first || !clearsHp(first) || first.type !== 'change' || typeof first.amount !== 'number' || first.amount < 1
          || rule.steps.some(step => step.type === 'spend' && 'track' in step.resource && step.resource.track === 'hp'))
        reject(`${path}/cost`, 'v1-ambiguous', 'v1 refuses a paid claim that clears HP when no HP can be recovered, before it pays; v2 checks it only when the benefit first clears a fixed amount of HP and pays no HP');
      rule.steps.unshift({ ...first, as: 'claimedHp' },
        { type: 'require', when: formula('results.claimedHp > 0'), unavailable: 'There is no recoverable HP to clear. No Stress was marked.' });
      steps.shift();
    }
    rule.steps.push(...steps);
    if (input.featureAction !== undefined) trigger.opens = this.claimOpens(input.featureAction, rule.steps, `${path}/featureAction`);
    if (input.report !== undefined) {
      const report = object(input.report, `${path}/report`, ['text']);
      rule.steps.push({ type: 'report', text: text(report.text, `${path}/report/text`, true) });
    }
    return rule;
  }

  /**
   * Task G3x: v1 `ChatBenefit.featureAction {name, id}` opens, once the benefit is claimed, the action `id` of the feature `name`
   * on the claimant's sheet (`bus.featureAction`: it finds the sheet's active feature of that name, an effect-granted one included).
   * The benefit's own effect grants the feature in every catalog use, so it becomes `trigger.opens` (the effect, the feature's index
   * and the action rule); any other feature cannot be named.
   */
  private claimOpens(value: unknown, steps: readonly Step[], path: string): { effect: string; feature: number; rule: string } {
    const input = object(value, path, ['name', 'id']);
    const name = text(input.name, `${path}/name`);
    const rule = `action-${identifier(input.id, `${path}/id`)}`;
    let found: { effect: string; feature: number; rules: readonly Rule[] } | undefined;
    walkV2(steps, step => {
      if (found || step.type !== 'applyEffect') return;
      const index = step.effect.features?.findIndex(feature => feature.name === name) ?? -1;
      if (index >= 0) found = { effect: step.effect.key, feature: index, rules: step.effect.features![index].automation?.rules ?? [] };
    });
    if (!found)
      reject(path, 'v1-reference', `featureAction names the feature "${name}", which the benefit's own effect does not grant; v2 opens only a feature of the effect the claim applies`);
    const target = found!.rules.find(item => item.id === rule);
    if (!target || target.trigger.type !== 'action' || target.trigger.visibility === 'chat')
      reject(`${path}/id`, 'v1-reference', `The feature "${name}" has no sheet action "${input.id as string}"`);
    return { effect: found!.effect, feature: found!.feature, rule };
  }

  /**
   * v1's `transferStress` claim (Share the Burden): the claimant chooses a whole number from 1 to their marked Stress and the
   * inviting character's free Stress slots, clears it, the inviting character marks it and gains as much Hope (capped by its Hope
   * track). The claimant's sheet stages the inviting character's side from the invitation's tracks (`event.claim.source`) and the
   * host applies it to the character's live sheet.
   */
  private stressTransfer(): Step[] {
    const source = formula('event.claim.source');
    const amount = formula('results.amount');
    return [
      { type: 'require', when: formula('actor.tracks.stress.marked >= 1 && event.claim.source.tracks.stress.available >= 1'),
        unavailable: 'There is no Stress to transfer.' },
      { type: 'requestAmount', prompt: 'Stress to transfer', min: 1,
        max: formula('min(actor.tracks.stress.marked, event.claim.source.tracks.stress.available)'), maxLimit: 1000, as: 'amount' },
      { type: 'change', resource: { track: 'stress' }, operation: 'clear', amount },
      { type: 'change', resource: { track: 'stress' }, operation: 'mark', amount, target: source },
      { type: 'change', resource: { track: 'hope' }, operation: 'gain', amount, target: source, as: 'hope' },
      { type: 'report', text: 'Transferred {amount} Stress from {from} to {to}; {to} gained {hope} Hope.',
        values: { amount, from: formula('actor.name'), to: formula('event.claim.source.name'), hope: formula('results.hope') } }];
  }

  /**
   * v1 `followUpAction` and `chatDamage` (task G2e): v1's host attaches a follow-up button (`actionFollowUp`, a chat-only action
   * roll of the source) or a spell damage button (`actionDamage`) to the report of an action or roll trigger it runs. v2: the
   * rule's `followUp` names a chat action rule (for `chatDamage` a generated one whose spell damage dialog is titled by the source
   * and costs nothing), and the host attaches it to the run's report.
   */
  private chatFollowUp(input: LegacyObject, path: string, kind: 'action' | 'trigger', rule: Rule): void {
    if (input.followUpAction !== undefined && input.chatDamage !== undefined)
      reject(`${path}/chatDamage`, 'v1-ambiguous', 'v1 attaches both buttons to one report, which v2 cannot; keep followUpAction or chatDamage');
    const field = input.followUpAction !== undefined ? 'followUpAction' : 'chatDamage';
    // v1's sheet sends only these actions to its host, which alone attaches the button; other actions run in the sheet without it.
    if (kind === 'action' && !this.hostRun)
      reject(`${path}/${field}`, 'v1-ambiguous', `v1 attaches ${field} only to the report of an action its host runs (hostOwned, target, check or chatBenefits); remove it`);
    if (rule.presentation?.noReport)
      reject(`${path}/${field}`, 'v1-ambiguous', `v1 attaches ${field} to the action's report, which a roll the host makes for it replaces; remove it`);
    if (field === 'followUpAction') {
      const id = identifier(input.followUpAction, `${path}/followUpAction`);
      const target = this.actionsInput.find(action => isObject(action) && action.id === id);
      // v1's host refuses the action unless the follow-up is a chat-only action roll of the same automation.
      if (!isObject(target) || target.chatOnly !== true || !isObject(target.actionRoll))
        reject(`${path}/followUpAction`, 'v1-reference', `The follow-up "${id}" must be a chatOnly action with actionRoll in the same automation`);
      rule.followUp = `action-${id}`;
      return;
    }
    const at = `${path}/chatDamage`;
    const damage = this.damage({ chatDamage: input.chatDamage }, path, 'chatDamage');
    const id = `${rule.id}-chat-damage`;
    if (this.ids.has(id)) reject(at, 'v1-ambiguous', `The generated chat damage rule "${id}" collides with another rule`);
    this.ids.add(id);
    // v1: bus.spellDamage(<the source's name>, chatDamage, false, () => {}) - magic unless typed, tagged spelldamage, not critical,
    // titled by the source, and nothing is paid after the send.
    this.extraRules.push({ id, label: 'Damage', trigger: { type: 'action', visibility: 'chat' },
      texts: { chatButton: 'Damage', roll: '{source}' }, presentation: { noReport: true },
      steps: [{ ...damage, damageType: damage.damageType ?? 'magic', spell: true }] });
    rule.followUp = id;
  }

  /**
   * Roll option fields that act after the roll (task G2e). `damage` is a documented no-op: neither v1's sheet nor its host reads
   * a roll option's damage. `expendOn` (v1's host, for an item's own option) empties the option's `requiresResource` pool when
   * the option's own die shows that face; `extraHopeDie` (v1's host, for a host-owned option) rolls an extra Hope die, keeps the
   * higher and clears the `dismiss` pool once the resource is empty. Both become an automatic after-roll rule of the source that
   * finds the option on the posted roll by its `option:` tag (`optionTag`).
   */
  private optionConsequences(input: LegacyObject, path: string, rule: Rule, legacyId: string): void {
    if (input.damage !== undefined) {
      const spec = object(input.damage, `${path}/damage`, ['dice', 'fixed', 'extraDice', 'type', 'count']);
      this.dice(spec.dice, `${path}/damage/dice`);
      if (spec.fixed !== undefined) flag(spec.fixed, `${path}/damage/fixed`);
      if (spec.type !== undefined) oneOf(spec.type, ['physical', 'magic'], `${path}/damage/type`);
      if (spec.count !== undefined) oneOf(spec.count, ['spellcast'], `${path}/damage/count`);
      if (spec.extraDice !== undefined) numeric(spec.extraDice, `${path}/damage/extraDice`);
    }
    const tag = `optionTag(${JSON.stringify(legacyId)})`;
    const after = (id: string, steps: Step[], repeatable: boolean, condition = `contains(event.roll.tags, ${tag})`): Rule => {
      const ruleId = `${rule.id}-${id}`;
      if (this.ids.has(ruleId)) reject(path, 'v1-ambiguous', `The generated rule "${ruleId}" collides with another rule`);
      this.ids.add(ruleId);
      return { id: ruleId, label: rule.label, trigger: { type: 'roll', phase: 'after', on: 'any', activation: 'automatic', audience: 'self', scope: 'any',
        ...repeatable && { repeatable: true } }, condition: formula(condition), steps };
    };
    if (input.expendOn !== undefined) {
      const face = numeric(input.expendOn, `${path}/expendOn`);
      if (!Number.isInteger(face) || face < 1 || face > 1000) reject(`${path}/expendOn`, 'v1-bounds', 'expendOn must be a whole face from 1 to 1000');
      // v1's host reads expendOn only from the top-level rollOptions of an inventory item (applyExpendingOptions) with a pool to empty.
      const read = (this.category === 'items' || this.category === 'consumables') && !this.effectContext
        && /\/rollOptions\/\d+$/.test(path) && input.requiresResource !== undefined;
      if (read) this.extraRules.push(after('expend', [
        { type: 'forEach', collection: formula('event.roll.dice'), item: 'die', maxIterations: 1000, steps: [],
          collect: formula(`locals.die.option == ${tag} && locals.die.face == ${face}`), as: 'expended' },
        { type: 'branch', condition: formula('anyOf(results.expended)'), then: [
          { type: 'change', resource: this.resource(input.requiresResource, `${path}/requiresResource`, true), operation: 'set', amount: 0 },
          { type: 'report', text: `{name} rolled ${face}: its energy is expended until it is recharged as a downtime move.`,
            values: { name: formula('source.name') } }] }], true));
    }
    if (input.extraHopeDie !== undefined) {
      const at = `${path}/extraHopeDie`;
      const spec = object(input.extraHopeDie, at, ['resource', 'dismiss']);
      if (input.hostOwned !== true)
        reject(at, 'v1-ambiguous', "v1's host rolls the extra Hope die only for a hostOwned option; add hostOwned or remove extraHopeDie");
      if (input.roll !== 'duality' && input.roll !== 'action' && input.roll !== 'reaction')
        reject(at, 'v1-ambiguous', "v1's host refuses an extra Hope die on a roll without Duality dice; select a Duality roll");
      const resource = this.customResource(spec.resource, `${at}/resource`);
      const steps: Step[] = [{ type: 'dualityDice', operation: 'extraDie', die: 'hope' }];
      if (spec.dismiss !== undefined) steps.push({ type: 'branch', condition: formula(`resources[${JSON.stringify(resource)}] <= 0`), then: [
        { type: 'change', resource: this.resource(spec.dismiss, `${at}/dismiss`, true), operation: 'set', amount: 0 },
        { type: 'report', text: 'No extra Hope dice remain; the Divine Manifestation disappears.' }] });
      // A repeat of the roll (tagged `reroll`) copies the option's tag but pays nothing: v1's host charges the option again for
      // its extra die (the resent hostOptions), which a v2 repeat does not, so the extra die is not rolled on a repeat.
      this.extraRules.push(after('extra-hope-die', steps, false, `contains(event.roll.tags, ${tag}) && !contains(event.roll.tags, "reroll")`));
    }
  }

  /** v1 `Automation.stances`: named stances with a tier, an effect and an optional damage-trait choice (task F2). */
  private stanceList(value: unknown, path: string): Stance[] {
    const stances = array(value, path).map((item, i): Stance => {
      const at = `${path}/${i}`;
      const input = object(item, at, ['name', 'tier', 'effect', 'chooseTrait']);
      // The stance name is the mode ID (task B seeds modes.stance with the active stance effect's name).
      const name = identifier(input.name, `${at}/name`);
      const tier = numeric(input.tier, `${at}/tier`);
      if (!Number.isInteger(tier) || tier < 1 || tier > 4) reject(`${at}/tier`, 'v1-bounds', 'A stance tier is a whole number from 1 to 4');
      const effect = object(input.effect, `${at}/effect`);
      if (effect.name !== name)
        reject(`${at}/effect/name`, 'v1-ambiguous', 'v1 finds a stance by its effect name; the effect must be named like the stance');
      if (effect.stance !== undefined)
        reject(`${at}/effect/stance`, 'v1-ambiguous', 'v1 marks every stance effect itself; remove stance');
      return { name, tier, effect, at, chooseTrait: input.chooseTrait !== undefined && flag(input.chooseTrait, `${at}/chooseTrait`) };
    });
    if (new Set(stances.map(stance => stance.name)).size !== stances.length)
      reject(path, 'v1-ambiguous', 'Stance names must be unique');
    if (!stances.length) reject(path, 'v1-shape', 'Expected at least one stance');
    return stances;
  }

  /**
   * `shiftStance` and `refocus` actions (task F2) run v1's own path (brawler.ts): only the action's gates, uses and costs
   * apply around it, so every other action field is rejected.
   */
  private modeAction(input: LegacyObject, path: string): 'shiftStance' | 'refocus' | undefined {
    const flags = (['shiftStance', 'refocus'] as const).filter(key => input[key] !== undefined && flag(input[key], `${path}/${key}`));
    if (flags.length > 1) reject(`${path}/refocus`, 'v1-ambiguous', 'v1 runs shiftStance and ignores refocus beside it; remove one');
    const special = flags[0];
    if (!special) return undefined;
    for (const field of ['steps', 'report', 'timing', 'chatOnly', 'keepItem', 'table', 'selectAmount', 'actionRoll', 'confirm',
      'sendRoll', 'resourceRoll', 'hopeDice', 'damage'])
      if (input[field] !== undefined)
        reject(pointer(path, field), 'v1-unsupported', `v1 runs ${special} on its own path, which does not support ${field} beside it; remove ${field}`);
    return special;
  }

  /**
   * v1 `shiftStance` (brawler.ts): pick a known stance of the character's tier or below (and, for a trait stance, the damage
   * trait), pay the action, end the active stance and apply the stance's effect until the end of the scene. The stance is
   * the `stance` mode of this source: setMode ends the previous stance's effect. v1 also drops a stance on Severe damage
   * and when the last Hit Point is marked; the mode effect carries those as end conditions. The report reads
   * "Shifted into <stance>[ (<trait>)]" under the source's name, as v1 titles it.
   */
  private shiftStance(rule: Rule, path: string): void {
    const stances = this.stances;
    if (!stances)
      return reject(`${path}/shiftStance`, 'v1-reference', 'v1 offers the stances any source of the character declares; declare them on this source (stances) so the action can shift into them');
    const available = (stance: Stance) => `contains(state.knownStances, ${JSON.stringify(stance.name)}) && actor.tier >= ${stance.tier}`;
    rule.steps.push(
      { type: 'require', when: formula(stances.map(stance => `(${available(stance)})`).join(' || ')),
        unavailable: 'Choose a known stance from your tier or below.' },
      { type: 'choose', prompt: 'Shift into a known stance', options: stances.map(stance => ({ id: stance.name, label: stance.name,
        condition: formula(available(stance)) })), min: 1, max: 1, as: 'stance' });
    for (const stance of stances) {
      const chosen = formula(`contains(results.stance, ${JSON.stringify(stance.name)})`);
      const shift = (trait?: string): Step[] => {
        const modifiers = [...Array.isArray(stance.effect.modifiers) ? stance.effect.modifiers : [],
          ...trait ? [{ roll: 'damage', traitValue: trait }] : []];
        const effect = this.effect({ ...stance.effect, until: 'scene', ...modifiers.length && { modifiers } }, `${stance.at}/effect`);
        effect.ends = [
          // v1 drops a stance on `!negated && final >= 3`. The damage.after scope has no negation flag; a negated hit deals
          // no damage (v1's damage result is 0 when negated), so `amount > 0` carries the negation for the G3 producer.
          { event: 'damage.after', when: formula('event.damage.amount > 0 && event.damage.severity >= 3') },
          // v1 drops the stance only when damage is applied (damage.ts), never on another HP mark (task G3a).
          { event: 'hp.marked', when: formula('event.marked.damage && actor.tracks.hp.marked >= actor.tracks.hp.max') },
        ];
        return [{ type: 'setMode', group: 'stance', mode: stance.name, effect },
          { type: 'report', text: `Shifted into ${stance.name}${trait ? ` (${trait})` : ''}` }];
      };
      rule.steps.push({ type: 'branch', condition: chosen, then: stance.chooseTrait ? [
        { type: 'choose', prompt: 'Damage bonus trait', options: TRAITS.map(trait => ({ id: trait, label: trait })), min: 1, max: 1, as: 'trait' },
        ...TRAITS.map((trait): Step => ({ type: 'branch', condition: formula(`contains(results.trait, ${JSON.stringify(trait)})`), then: shift(trait) })),
      ] : shift() });
    }
    rule.texts = { ...rule.texts, reportTitle: rule.texts?.reportTitle ?? '{source}' };
    rule.presentation = { ...rule.presentation, explicitReport: true };
  }

  /**
   * v1 `refocus` (brawler.ts): pay the action, roll a d6 per point of Instinct (none at 0 or lower) and set Focus to the
   * highest face (0 without dice). The report is v1's line under the title "Refocus".
   */
  private refocus(rule: Rule, path: string): void {
    const focus = this.resource('focus', `${path}/refocus`, true);
    rule.steps.push(
      { type: 'roll', dice: { count: formula('max(0, actor.stats.traits.Instinct)'), sides: 6 }, as: 'refocusRoll' },
      { type: 'forEach', collection: formula('results.refocusRoll.dice'), item: 'refocusDie', maxIterations: 1000, steps: [],
        collect: formula('locals.refocusDie.face'), as: 'refocusFaces' },
      { type: 'change', resource: focus, operation: 'set', amount: formula('maxOf(results.refocusFaces, 0)') },
      { type: 'branch', condition: formula('count(results.refocusFaces) > 0'),
        then: [{ type: 'report', text: 'Refocused: [{faces}]; {amount} Focus',
          values: { faces: formula('results.refocusFaces'), amount: formula('maxOf(results.refocusFaces, 0)') } }],
        else: [{ type: 'report', text: 'Focus cleared to 0 (Instinct is 0 or lower; no dice rolled)' }] });
    rule.texts = { ...rule.texts, reportTitle: rule.texts?.reportTitle ?? 'Refocus' };
    rule.presentation = { ...rule.presentation, explicitReport: true };
  }

  /**
   * v1 `advanceEffect` (task F3): after a damage roll that dealt HP, the host raises the counter of the named effect by one and,
   * when it would pass its maximum (the level-scaled `maxByLevel`), removes the effect. The trigger runs inside that effect, whose
   * number state `counter` it owns, and reports like v1.
   */
  private advanceEffect(input: LegacyObject, path: string): Step[] {
    const at = `${path}/advanceEffect`;
    const name = text(input.advanceEffect, at);
    const context = this.effectContext;
    if (!context?.counter || context.name !== name || context.counterMax === undefined)
      reject(at, 'v1-reference', `Effect "${name}" with a counter is not defined in this automation`);
    if (/[{}]/.test(name)) reject(at, 'v1-text', 'An effect name used in a report cannot contain braces');
    const max = formula(expression(context.counterMax));
    return [
      { type: 'let', as: 'advanced', value: formula('state.counter + 1') },
      { type: 'branch', condition: formula(`results.advanced > (${expression(context.counterMax)})`),
        then: [{ type: 'removeEffect', key: name },
          { type: 'report', text: `Ended ${name} (die exceeded d{max}).`, values: { max } }],
        else: [{ type: 'setState', state: 'counter', value: formula('results.advanced') },
          { type: 'report', text: `${name} die increased to {value} (d{max}).`, values: { value: formula('results.advanced'), max } }] },
    ];
  }

  private checkSpec(value: unknown, path: string) {
    const input = object(value, path, ['dice', 'unless', 'mark', 'success', 'gain']);
    const dice = this.dice(input.dice, `${path}/dice`);
    // v1 reads the first die of the roll only, so anything but one plain die would use a different number than it shows.
    if (dice.count !== 1 || dice.bonus !== undefined || typeof dice.sides !== 'number')
      reject(`${path}/dice`, 'v1-dice', 'v1 compares only the first die of a check; use exactly one die without a bonus');
    return { input, dice: dice as { count: 1; sides: number } };
  }

  /**
   * v1 `check` (task F3), run by the host: roll one die, then either (`success`) apply the action's steps, or a one-Focus-style
   * `gain`, when the die shows the number, or (`unless`) mark a track unless it shows `unless`. The host returns before it reads
   * anything else of the definition, so fields it would ignore are rejected rather than converted to something that runs.
   */
  private check(input: LegacyObject, path: string, kind: 'action' | 'trigger', actionSteps: Step[], legacyId: string): Step[] {
    const at = `${path}/check`;
    const { input: spec, dice } = this.checkSpec(input.check, at);
    for (const field of ['report', 'table', 'selectAmount', 'actionRoll', 'resourceRoll', 'hopeDice', 'addDice', 'swapDuality',
      'rerollDualityDie', 'dualityDieBonus', 'reroll', 'outcome', 'banishDifficulty', 'damage', 'advanceEffect'])
      if (input[field] !== undefined)
        reject(pointer(path, field), 'v1-ambiguous', `v1 resolves the check and returns before it reads ${field}; remove it`);
    if (actionSteps.some(step => step.type === 'applyEffect'))
      reject(`${path}/steps`, 'v1-host-stacking', "v1 applies the steps of a check on the host, whose effect stacking differs from the browser's runtime; a check whose steps apply an effect is not converted");
    const as = `check_${legacyId.replace(/-/g, '_')}`;
    const roll: Step = { type: 'roll', dice, as };
    const total = `results.${as}.total`;
    if (spec.success !== undefined || spec.gain !== undefined) {
      if (spec.unless !== undefined || spec.mark !== undefined)
        reject(`${at}/unless`, 'v1-ambiguous', 'v1 reads unless and mark only without success and gain; remove one of them');
      if (spec.success === undefined)
        reject(`${at}/gain`, 'v1-ambiguous', 'v1 compares the die with 0 when gain has no success, so the check never succeeds; add success');
      const success = numeric(spec.success, `${at}/success`);
      if (!Number.isInteger(success) || success < 1 || success > dice.sides)
        reject(`${at}/success`, 'v1-bounds', 'success must be a face of the die');
      let steps = actionSteps;
      if (spec.gain !== undefined) {
        if (actionSteps.length) reject(`${path}/steps`, 'v1-ambiguous', 'v1 applies gain instead of the steps beside it; remove the steps');
        steps = this.steps([{ op: 'gain', resource: text(spec.gain, `${at}/gain`), amount: 1 }], `${at}/gain`);
      }
      return [roll, { type: 'branch', condition: formula(`${total} == ${success}`), then: steps,
        else: [{ type: 'report', text: spec.gain !== undefined ? 'No resource gained.' : `No effect (needed ${success}).`, values: {} }] }];
    }
    if (kind === 'trigger')
      reject(`${at}/unless`, 'v1-ambiguous', 'v1 does not record the use of a roll trigger whose check marks a track, so it could be used again; use success');
    if (actionSteps.length)
      reject(`${path}/steps`, 'v1-ambiguous', 'v1 ignores the steps of a check without success; remove them');
    const mark = spec.mark === undefined ? 'stress' : oneOf(spec.mark, ['hp', 'stress', 'armor'], `${at}/mark`);
    const label = { hp: 'HP', stress: 'Stress', armor: 'Armor' }[mark];
    const marking: Step = { type: 'change', operation: 'mark', resource: { track: mark }, amount: 1 };
    if (spec.unless === undefined) return [roll, marking, { type: 'report', text: `Marked 1 ${label}.`, values: {} }];
    const unless = numeric(spec.unless, `${at}/unless`);
    return [roll, { type: 'branch', condition: formula(`${total} != ${unless}`),
      then: [marking, { type: 'report', text: `Marked 1 ${label}.`, values: {} }],
      else: [{ type: 'report', text: `No ${label} marked.`, values: {} }] }];
  }

  /**
   * Task I2: v1 `patronDice` and `spendFavor` (the Warlock; v1's host, `resolveWarlockAction`). The sheet asks for a whole number
   * of Favor (Vengeance: of Hit Points marked from the attack) and the host pays and resolves it after the declared cost and uses.
   * - `heal` pays that much Favor, rolls that many Patron Dice (a d6, a d8 from level 5) and clears one marked Hit Point per
   *   result of 4 or more.
   * - `ire` pays and rolls the same way and reports the highest face (the number of creatures within Close range to mark 1 HP).
   * - `vengeance` rolls one Patron Die per Hit Point marked and reports how many attacker Hit Points that marks; the Favor is the
   *   declared cost (exactly 1), never the amount.
   * - `spendFavor` only pays that much Favor and reports the Stress the target marks. On a roll trigger it is offered only while the
   *   roll's difficulty, when known, was met (v1's `availableRollTriggers`).
   * The dice are rolled by the run (as `refocus`), the result is committed with the batch.
   */
  private warlockFavor(input: LegacyObject, path: string, kind: 'action' | 'trigger'): { ask: Step[]; resolve: Step[]; pays: boolean; gate?: string } | undefined {
    const dice = input.patronDice === undefined ? undefined
      : oneOf(input.patronDice, ['heal', 'vengeance', 'ire'] as const, `${path}/patronDice`);
    const spends = input.spendFavor !== undefined && flag(input.spendFavor, `${path}/spendFavor`);
    if (!dice && !spends) return undefined;
    if (dice && spends)
      reject(`${path}/spendFavor`, 'v1-ambiguous', 'v1 resolves the Patron Dice and then reports a Favor spend; remove one of patronDice and spendFavor');
    if (dice && kind !== 'action')
      reject(`${path}/patronDice`, 'v1-unsupported', 'v1 resolves Patron Dice only for a sheet action');
    for (const field of ['selectAmount', 'actionRoll', 'resourceRoll', 'hopeDice', 'sendRoll', 'damage', 'target', 'check', 'chatBenefits',
      'hostOwned', 'table', 'layerRoll', 'portions', 'shiftStance', 'refocus', 'hostRollAction', 'halfProficiencyDamage', 'addDice',
      'choices', 'tokenGain', 'advanceEffect', 'spendHopeAmount', 'swapDuality', 'rerollDualityDie', 'dualityDieBonus', 'reroll',
      'advantage', 'disadvantage', 'giveFear', 'removeFear', 'chatDamage', 'followUpAction', 'costConditions', 'selectedAmount'])
      if (input[field] !== undefined)
        reject(pointer(path, field), 'v1-ambiguous', `v1 resolves ${dice ? 'Patron Dice' : 'a Favor spend'} on its own path beside ${field}; remove ${field}`);
    const label = text(input.label, `${path}/label`);
    const favor = formula('resources["favor"]');
    const amount = (prompt: string, max: NumberValue, unavailable: string): Step =>
      ({ type: 'requestAmount', prompt, min: 1, max, maxLimit: 1000, as: 'amount', unavailable, submit: label });
    // v1 draws a Patron Die as a d6, or a d8 from level 5 (`patronSides`).
    const sides = formula('actor.level >= 5 ? 8 : 6');
    if (!dice) {
      return { pays: true, ask: [amount('Favor to spend', this.available('favor', `${path}/spendFavor`), 'Not enough Favor')],
        resolve: [{ type: 'report', text: 'After a successful action roll with Hope, the target marks {amount} Stress.',
          values: { amount: formula('results.amount') } }],
        ...kind === 'trigger' && { gate: '(!event.roll.successKnown || event.roll.total >= event.roll.difficulty)' } };
    }
    const vengeance = dice === 'vengeance';
    if (vengeance && !(isObject(input.cost) && input.cost.favor === 1))
      reject(`${path}/cost`, 'v1-ambiguous', 'v1 reports the Favor of Deadly Vengeance as spent but pays only the declared cost; declare a Favor cost of 1');
    this.available('favor', `${path}/patronDice`);
    const ask: Step[] = vengeance
      ? [{ type: 'require', when: formula(`${expression(favor)} >= 1`), unavailable: 'Not enough Favor' },
        amount('HP marked from the attack', formula('actor.tracks.hp.max'), 'No Hit Points can be marked')]
      : [amount('Favor to spend / Patron Dice to roll', this.available('favor', `${path}/patronDice`), 'Not enough Favor')];
    const resolve: Step[] = [
      { type: 'let', as: 'patronSides', value: sides },
      { type: 'roll', dice: { count: formula('results.amount'), sides: formula('results.patronSides') }, label: 'Patron Dice', as: 'patronRoll' },
      { type: 'forEach', collection: formula('results.patronRoll.dice'), item: 'patronDie', maxIterations: 1000, steps: [],
        collect: formula('locals.patronDie.face'), as: 'patronFaces' },
      { type: 'report', text: 'Rolled {amount}d{sides}: [{faces}].',
        values: { amount: formula('results.amount'), sides: formula('results.patronSides'), faces: formula('results.patronFaces') } },
    ];
    if (dice === 'ire') resolve.push({ type: 'report',
      text: 'Highest result: {highest}. Target that many creatures within Close range; each target marks 1 HP.',
      values: { highest: formula('maxOf(results.patronFaces, 0)') } });
    else {
      resolve.push({ type: 'forEach', collection: formula('results.patronRoll.dice'), item: 'patronDie', maxIterations: 1000, steps: [],
        collect: formula('locals.patronDie.face >= 4 ? 1 : 0'), as: 'patronHits' },
      { type: 'let', as: 'hits', value: formula('sum(results.patronHits)') });
      if (dice === 'heal') resolve.push(
        { type: 'change', resource: { track: 'hp' }, operation: 'clear', amount: formula('results.hits'), as: 'cleared' },
        { type: 'report', text: '{hits} {results} of 4+: cleared {cleared} HP.',
          values: { hits: formula('results.hits'), ...countedNoun('result', 'results', 'results.hits', 'results').values, cleared: formula('results.cleared') } });
      else resolve.push({ type: 'report', text: 'For {amount} HP marked from the attack, the attacker marks {hits} HP (one per 4+).',
        values: { amount: formula('results.amount'), hits: formula('results.hits') } });
    }
    return { pays: !vengeance, ask, resolve };
  }

  /**
   * Task K3: v1 `splendorAction` (the Splendor domain; v1's host, `OnlineSessionServer.resolveSplendorAction`). `sunlight`: after
   * the Spellcast roll of its own card (not a reaction) the sheet asks for a whole number of Hope (1 to the Hope held), the host pays
   * it and rolls both damage results (`3d20+3` for the targets that succeed on the Reaction Roll, `4d20+5` and Stunned for those
   * that fail) and reports them.
   * Task K7 (host-linked actor data) converts the healing kinds, which write other characters' sheets:
   * - `healingHands` (after its card's Spellcast roll): one other character with a saved sheet (`allActors`), refused while it holds
   *   the "Healing Hands recovery" effect (v1's message); the rule pays v1's 1 Stress, marks the patient with that effect until its
   *   long rest and clears 2 of the step's resource on a critical or a total of 13 or more, else 1 (v1 ignores the step's amount).
   * - `secondWind` (an action, or after an attack): a choice of 1 HP or 3 Stress, cleared on the character, or after a roll with Hope
   *   (or a critical) on a chosen character with a saved sheet.
   * - `salvation` (after its card's Spellcast roll): other wounded characters with a saved sheet, each healed by an amount the player
   *   chooses (at most the HP it has marked above its permanently marked HP and the caster's unmarked Stress); the caster marks one
   *   Stress per HP cleared.
   * The other kinds keep their named blockers (code `v1-splendor`, owner K).
   */
  private splendorAction(input: LegacyObject, path: string, kind: 'action' | 'trigger'): { ask: Step[]; resolve: Step[]; pays: boolean; gate: string; resource: string; replacesSteps?: boolean; explicit?: boolean; invite?: Invite } | undefined {
    if (input.splendorAction === undefined) return undefined;
    const at = `${path}/splendorAction`;
    const action = oneOf(input.splendorAction,
      ['healingHands', 'secondWind', 'zone', 'sunlight', 'salvation', 'invigoration', 'resurrection'] as const, at);
    if (action in SPLENDOR_BLOCKERS) reject(at, 'v1-splendor', SPLENDOR_BLOCKERS[action]!);
    if (kind !== 'trigger' && action !== 'secondWind')
      reject(at, 'v1-ambiguous', 'v1 resolves this Splendor action only after a Spellcast roll (a roll trigger)');
    const extra = action === 'healingHands' ? ['failedOnly', 'excludeSourceActor', 'exclusiveRollGroup', 'target', 'cost', 'steps']
      : action === 'invigoration' ? ['containsDie', 'usesSource'] : [];
    const allowed = ['id', 'label', 'description', 'texts', 'on', 'when', 'difficulty', 'successIfKnown', 'hostOwned', 'rollSection', 'splendorAction', ...extra];
    const ignored = Object.keys(input).find(key => !allowed.includes(key));
    if (ignored !== undefined)
      reject(pointer(path, ignored), 'v1-ambiguous', `v1's host resolves this Splendor action by its kind and ignores ${ignored}; remove it`);
    if (input.hostOwned === undefined || !flag(input.hostOwned, `${path}/hostOwned`))
      reject(`${path}/hostOwned`, 'v1-ambiguous', 'v1 sends a Splendor action to its host only with hostOwned');
    // v1's host checks the Spellcast roll of the card itself (not a reaction) for every kind but Second Wind.
    const spellcast = 'contains(event.roll.tags, "spellcast") && !contains(event.roll.tags, "reaction")';
    if (action === 'sunlight') {
      const faces = (as: string, from: string): Step => ({ type: 'forEach', collection: formula(`results.${from}.dice`), item: 'sunDie',
        maxIterations: 20, steps: [], collect: formula('locals.sunDie.face'), as });
      return { pays: true, resource: 'hope', gate: spellcast,
        ask: [{ type: 'requestAmount', prompt: 'Hope to spend (one per target)', min: 1, max: this.available('hope', at), maxLimit: 1000,
          as: 'amount', unavailable: 'Not enough Hope', submit: 'Spend Hope and roll' }],
        resolve: [
          { type: 'report', text: 'That many targets make a Reaction Roll (14).' },
          { type: 'roll', dice: { count: 3, sides: 20, bonus: 3 }, as: 'sunSuccess' },
          { type: 'roll', dice: { count: 4, sides: 20, bonus: 5 }, as: 'sunFailure' },
          faces('sunSuccessFaces', 'sunSuccess'), faces('sunFailureFaces', 'sunFailure'),
          { type: 'report', text: 'Successful reaction: 3d20+3 [{faces}] + 3 = {total} magic damage.',
            values: { faces: formula('results.sunSuccessFaces'), total: formula('results.sunSuccess.total') } },
          { type: 'report', text: 'Failed reaction: 4d20+5 [{faces}] + 5 = {total} magic damage; temporarily Stunned.',
            values: { faces: formula('results.sunFailureFaces'), total: formula('results.sunFailure.total') } },
        ] };
    }
    // Task K8: after the card's Spellcast roll v1's host rolls a d6; on 5 or lower the card goes to the vault for good (the source's own
    // card, the Copycat card for a borrowed Resurrection: `moveCard` vaults the row the source lives on), which the move reports
    // ("moved Resurrection to the vault permanently" for v1's "Resurrection is permanently vaulted."). A permanently vaulted card
    // leaves the loadout, so the rule is no longer offered, and the host keeps it vaulted against a stale save by its
    // `permanentlyVaulted` mark (`SplendorActions.preserveSave`).
    if (action === 'resurrection')
      return { pays: false, resource: 'hope', gate: spellcast, replacesSteps: true, ask: [], resolve: [
        { type: 'roll', dice: { count: 1, sides: 6 }, as: 'resurrectionDie' },
        { type: 'report', text: 'Resurrection d6: {die}.', values: { die: formula('results.resurrectionDie.total') } },
        { type: 'branch', condition: formula('results.resurrectionDie.total <= 5'),
          then: [{ type: 'moveCard', operation: 'vault', permanent: true, locked: true }],
          else: [{ type: 'report', text: 'Resurrection remains available.' }] },
      ] };
    if (action === 'zone') return this.protectionZone(input, at, spellcast);
    // Task Z5: after a roll of the card's Hope dice (its own trigger selects the roll and its faces), v1's host restores one spent
    // limited use of the character or of any other character with a saved sheet, which the player picked from its listing.
    if (action === 'invigoration') return { pays: false, resource: 'hope', gate: '', replacesSteps: true, ask: [],
      resolve: [{ type: 'restoreUse', prompt: 'Restore one spent limited feature use' }] };
    const track = (resource: string): ResourceRef => ({ track: resource as 'hp' | 'stress' });
    if (action === 'healingHands') {
      if (input.target !== 'actor') reject(`${path}/target`, 'v1-ambiguous', 'v1 heals the chosen target of Healing Hands; give it target "actor"');
      if (input.excludeSourceActor !== undefined) flag(input.excludeSourceActor, `${path}/excludeSourceActor`);
      const cost = input.cost === undefined ? {} : object(input.cost, `${path}/cost`);
      if (Object.keys(cost).length !== 1 || cost.stress !== 1)
        reject(`${path}/cost`, 'v1-ambiguous', "v1's host charges Healing Hands 1 Stress whatever the cost declares; declare cost {stress: 1}");
      const steps = array(input.steps, `${path}/steps`);
      const step = steps.length === 1 ? object(steps[0], `${path}/steps/0`, ['op', 'resource', 'amount']) : undefined;
      if (!step || step.op !== 'clear' || (step.resource !== 'hp' && step.resource !== 'stress'))
        reject(`${path}/steps`, 'v1-ambiguous', "v1's host reads only the resource (HP or Stress) of Healing Hands' one clear step; declare exactly that step");
      const lock = 'Healing Hands recovery';
      return { pays: false, resource: 'stress', gate: spellcast, replacesSteps: true, ask: [], resolve: [
        { type: 'selectTargets', prompt: 'Target within Melee range', from: 'allActors', includeSelf: false, min: 1, max: 1, as: 'targets' },
        { type: 'forEach', collection: formula('results.targets'), item: 'target', maxIterations: 1, steps: [
          { type: 'require', when: formula(`!contains(locals.target.effectKeys, ${JSON.stringify(lock)})`),
            unavailable: 'Healing Hands cannot heal this target again until their long rest.' },
          { type: 'applyEffect', target: formula('locals.target'), effect: { key: lock, name: lock, kind: 'debuff', duration: 'longRest',
            stacking: 'replaceKey', text: "Cannot receive Healing Hands again until this character's long rest." } },
          { type: 'change', resource: track(step!.resource as string), operation: 'clear', target: formula('locals.target'),
            amount: formula('event.roll.critical || event.roll.total >= 13 ? 2 : 1') },
        ] },
      ] };
    }
    if (action === 'secondWind') {
      const heal = (target?: Expression): Step[] => [{ type: 'branch', condition: formula('contains(results.benefit, "hp")'),
        then: [{ type: 'change', resource: track('hp'), operation: 'clear', amount: 1, ...target && { target } }],
        else: [{ type: 'change', resource: track('stress'), operation: 'clear', amount: 3, ...target && { target } }] }];
      return { pays: false, resource: 'hope', gate: '', replacesSteps: true,
        ask: [{ type: 'choose', prompt: 'Benefit', min: 1, max: 1, as: 'benefit',
          options: [{ id: 'hp', label: 'Clear 1 HP' }, { id: 'stress', label: 'Clear 3 Stress' }] }],
        // v1's host lets a roll with Hope (or a critical) benefit another character; otherwise the caster recovers.
        resolve: kind === 'action' ? heal() : [{ type: 'branch', condition: formula('event.roll.critical || event.roll.hope > event.roll.fear'),
          then: [{ type: 'selectTargets', prompt: 'Yourself or an ally within Close range', from: 'allActors', includeSelf: true, min: 1, max: 1, as: 'targets' },
            { type: 'forEach', collection: formula('results.targets'), item: 'target', maxIterations: 1, steps: heal(formula('locals.target')) }],
          else: heal() }] };
    }
    // salvation
    return { pays: false, resource: 'stress', gate: spellcast, replacesSteps: true, ask: [], resolve: [
      { type: 'selectTargets', prompt: 'Wounded allies to heal', from: 'allActors', includeSelf: false, min: 1, max: 100, as: 'allies',
        filter: formula('candidate.tracks.hp.marked > candidate.tracks.permanentHp.marked') },
      { type: 'forEach', collection: formula('results.allies'), item: 'ally', maxIterations: 100, steps: [
        { type: 'require', when: formula('actor.tracks.stress.available >= 1'), unavailable: 'Not enough unmarked Stress for this healing.' },
        { type: 'requestAmount', prompt: 'HP to clear', min: 1, maxLimit: 1000, as: 'healing', unavailable: 'Not enough unmarked Stress for this healing.',
          max: formula('min(locals.ally.tracks.hp.marked - locals.ally.tracks.permanentHp.marked, actor.tracks.stress.available)') },
        { type: 'change', resource: track('hp'), operation: 'clear', amount: formula('results.healing'), target: formula('locals.ally'), as: 'healed' },
        { type: 'spend', resource: track('stress'), amount: formula('results.healed') },
      ] },
    ] };
  }

  /**
   * Task Z5: v1 `splendorAction: "zone"` (v1's host: `resolveSplendorAction`, `advanceProtectionZone`, `reconcileProtectionZones`).
   * After the card's Spellcast success v1 sets the shared Protection value (the sheet pool `protection`) to 1, replaces the caster's
   * "Zone of Protection source" marker (until the long rest) and offers the claim "Join Zone of Protection" (the caster may join
   * too), whose effect lasts while that marker of the cast is held; an applied zone option reduces the damage by the Protection
   * value and raises it by one, and the zone ends when it would exceed 6. With Z1's binding of the applying character's pool
   * (`bindPool {actor: "source"}`), whose holders can only lower the caster's pool, the pool holds the zone's remaining steps
   * instead: 6 at the cast, one spent by each use, so the Protection value is `7 - pool` and the zone (the marker's and the claimed
   * effect's `while`) ends with the last step, as v1 ended it above 6. The pool keeps v1's declaration (0 to 6, 0 after a long rest).
   */
  private protectionZone(input: LegacyObject, at: string, gate: string): { ask: Step[]; resolve: Step[]; pays: boolean; gate: string;
    resource: string; replacesSteps: true; explicit: true; invite: Invite } {
    const pool = 'protection';
    const max = this.resourceMaxes.get(pool);
    if (!this.resources.has(pool) || max !== 6)
      reject(at, 'v1-reference', `v1 keeps the Protection value in the pool "${pool}" (at most 6); declare it in this automation's resources with max 6`);
    const marker = 'Zone of Protection source';
    const value = formula(`7 - resources[${JSON.stringify(pool)}]`);
    // The stored pool holds the remaining steps, but v1's card and zone effect show the Protection value (1 at the cast, up to 6):
    // the resource and the claimed effect's binding display it (0 without a zone), the stored pool stays as it is.
    const display = formula(`(7 - resources[${JSON.stringify(pool)}]) * min(resources[${JSON.stringify(pool)}], 1)`);
    this.resourceSteps.get(pool)!.display = display;
    const claim: Rule = { id: `trigger-${identifier(input.id, `${at}/id`)}-claim-join`, label: 'Join Zone of Protection',
      trigger: { type: 'claim' }, steps: [{ type: 'applyEffect', effect: { key: 'Zone of Protection', name: 'Zone of Protection',
        kind: 'buff', duration: 'manual', stacking: 'replaceSource', requiresSourceEffect: marker,
        text: 'Reduce damage by the shared Protection value; each use increases it.',
        while: formula(`resources[${JSON.stringify(pool)}] > 0`),
        automation: { rules: [
          { id: 'pool-bindings', trigger: { type: 'passive' },
            steps: [{ type: 'bindPool', id: pool, pool, access: 'write', actor: 'source', label: 'Protection', display }] },
          { id: 'mitigation-protection', label: 'Zone of Protection',
            trigger: { type: 'event', event: 'damage.before', activation: 'optional', defaultOn: true },
            steps: [{ type: 'spend', resource: { resource: pool }, amount: 1 },
              { type: 'adjustDamage', operation: 'reduce', amount: value },
              // The consequence reads the pool after the use's step was spent.
              { type: 'report', text: 'Zone of Protection: reduced damage by {amount}; increased the shared Protection value.',
                values: { amount: formula(`6 - resources[${JSON.stringify(pool)}]`) } }] },
        ] } } }] };
    if (this.ids.has(claim.id)) reject(`${at}/id`, 'v1-ambiguous', `The claim rule "${claim.id}" collides with another rule`);
    this.ids.add(claim.id);
    this.extraRules.push(claim);
    return { pays: false, resource: 'hope', gate, replacesSteps: true, explicit: true, ask: [],
      invite: { rules: [claim.id], allowSourceOwner: true },
      resolve: [
        { type: 'change', resource: { resource: pool }, operation: 'set', amount: 6 },
        { type: 'applyEffect', effect: this.effect({ name: marker, kind: 'buff', until: 'longRest', tokenResource: pool }, at) },
        { type: 'report', text: 'Zone of Protection activated with Protection 1. Allies in the zone can join below.' },
      ] };
  }

  /**
   * Task I7: v1's Druid actions (druid.ts). Both run the action like any sheet action (`runActionDetailed`: cost, uses, steps);
   * view.ts reaches them only after its other action paths, so those fields are rejected beside them.
   * - `channel: <element>` (`channelElement`): the action's steps must apply the channel effect, an effect of group `channel`
   *   (v1 fails "Channeling configuration is missing its effect." after paying otherwise). That effect carries the tags `channel`
   *   and `channel:<element>`. v1 then applies the `channelBenefit` of every active feature of that element; v2 benefits are watch
   *   rules of their own sources on the tag (see `channelBenefit`), and the host links v1 benefits to a v2 channel effect
   *   (`DruidEffects.linkLegacyChannelBenefits`).
   * - `aura: true` (`activateAura`): blocked "Channel an element first" without a channel effect (`hasEffectTag("channel")`), then
   *   the action applies its aura request: an effect named after the action, in group `aura`, tagged `aura`, lasting while a
   *   channel effect is held. The aura feature of the channeled element (its `channelBenefit` with `element: "aura"` and
   *   `auraElement`) is a host watch rule entering on `hasEffectTag("aura") && hasEffectTag("channel:<element>")`; its aura effect
   *   is in group `aura` too, so it replaces the request in the same host transaction.
   */
  private druidAction(input: LegacyObject, path: string): { blocker?: Gate; finish: (steps: Step[]) => Step[] } | undefined {
    if (input.channel === undefined && input.aura === undefined) return undefined;
    const field = input.channel !== undefined ? 'channel' : 'aura';
    if (input.channel !== undefined && input.aura !== undefined)
      reject(`${path}/aura`, 'v1-ambiguous', 'v1 channels the element and ignores aura beside channel; remove one of them');
    for (const other of ['selectAmount', 'hostOwned', 'resourceRoll', 'hopeDice', 'patronDice', 'spendFavor', 'menacingReach', 'target',
      'check', 'chatBenefits', 'actionRoll', 'damage', 'table', 'layerRoll', 'portions', 'shiftStance', 'refocus', 'chatDamage',
      'followUpAction', 'selectedAmount', 'hostRollAction', 'deferSourceUse'])
      if (input[other] !== undefined)
        reject(pointer(path, other), 'v1-ambiguous', `v1 handles ${other} on its own path before it reaches ${field}; remove one of them`);
    if (input.aura !== undefined) {
      if (!flag(input.aura, `${path}/aura`)) reject(`${path}/aura`, 'v1-ambiguous', 'aura: false does nothing in v1; remove it');
      const label = text(input.label, `${path}/label`);
      const request: Effect = { key: label, name: label, kind: 'buff', duration: 'manual', stacking: 'replaceKey', group: 'aura',
        tags: ['aura'], while: formula('hasEffectTag("channel")') };
      return { blocker: { rank: 45, step: { type: 'require', when: formula('hasEffectTag("channel")'), unavailable: 'Channel an element first' } },
        finish: steps => [...steps, { type: 'applyEffect', effect: request }] };
    }
    const element = identifier(input.channel, `${path}/channel`);
    return { finish: steps => {
      let found = false;
      walkV2(steps, step => {
        if (step.type !== 'applyEffect' || step.effect.group !== 'channel') return;
        step.effect.tags = ['channel', `channel:${element}`];
        found = true;
      });
      if (!found) reject(`${path}/channel`, 'v1-ambiguous', 'v1 fails "Channeling configuration is missing its effect." after paying when the action applies no effect of group "channel"; add that effect step');
      return steps;
    } };
  }

  /**
   * Task I7: v1 `menacingReach` (Warlock, run by the host's `resolveWarlockAction` after the cost and uses): it refuses without an
   * active Primary weapon ("Equip a primary weapon first"), with one of no known range ("The primary weapon has no supported
   * range.", ranges Melee, Very Close, Close, Far, Very Far, case-insensitive) and while a "Menacing Reach" effect is held ("Menacing
   * Reach is already active"); then it stores the manual effect "Menacing Reach" whose text names the weapon and its range one step
   * further (Very Far at most) and reports "Spent 1 Favor." with that text. The checks are row blockers (v1's sheet shows the first
   * and the last before sending); the effect's text is filled from its bindings (`weaponName`, `weaponRange`).
   */
  private menacingReach(input: LegacyObject, path: string): { blockers: Gate[]; resolve: Step[] } | undefined {
    if (input.menacingReach === undefined) return undefined;
    if (!flag(input.menacingReach, `${path}/menacingReach`))
      reject(`${path}/menacingReach`, 'v1-ambiguous', 'menacingReach: false does nothing in v1; remove it');
    for (const other of ['selectAmount', 'hostOwned', 'resourceRoll', 'hopeDice', 'patronDice', 'spendFavor', 'target', 'check',
      'chatBenefits', 'actionRoll', 'damage', 'table', 'layerRoll', 'portions', 'shiftStance', 'refocus', 'chatDamage', 'followUpAction',
      'selectedAmount', 'hostRollAction', 'deferSourceUse', 'steps', 'report', 'endEffect', 'toggleEffect', 'costConditions'])
      if (input[other] !== undefined)
        reject(pointer(path, other), 'v1-ambiguous', `v1's host resolves Menacing Reach on its own path beside ${other}; remove ${other}`);
    if (!(isObject(input.cost) && input.cost.favor === 1 && Object.keys(input.cost).length === 1))
      reject(`${path}/cost`, 'v1-ambiguous', 'v1 reports "Spent 1 Favor." whatever the cost; declare a cost of exactly 1 Favor');
    const range = 'lower(coalesce(weaponRange("primary"), ""))';
    const next = `${range} == "melee" ? "Very Close" : (${range} == "very close" ? "Close" : (${range} == "close" ? "Far"`
      + ` : (${range} == "far" || ${range} == "very far" ? "Very Far" : "")))`;
    const line = '{weapon} reach: {range} (normally {normal}). Ends after a successful attack with this weapon.';
    const values = () => ({ weapon: formula('coalesce(weaponName("primary"), "")'), range: formula(next),
      normal: formula('coalesce(weaponRange("primary"), "")') });
    return {
      blockers: [
        { rank: 47, step: { type: 'require', when: formula('present(weaponName("primary"))'), unavailable: 'Equip a primary weapon first' } },
        { rank: 48, step: { type: 'require', when: formula(`(${next}) != ""`), unavailable: 'The primary weapon has no supported range.' } },
        { rank: 49, step: { type: 'require', when: formula(`!hasEffect(${JSON.stringify(MENACING_REACH)})`), unavailable: 'Menacing Reach is already active' } },
      ],
      resolve: [
        { type: 'applyEffect', effect: { key: MENACING_REACH, name: MENACING_REACH, kind: 'buff', duration: 'manual',
          stacking: this.stacking({}, path), text: line, bindings: values() } },
        { type: 'report', text: line, values: values() },
      ],
    };
  }

  /**
   * Task I7: v1 `Automation.channelBenefit {element, effect}` (druid.ts). v1 applies the effect, with `requiresEffect` overridden
   * by the live channel effect's name, when a channel action of `element` runs (`channelElement`), or, for `element: "aura"`, when
   * Elemental Aura runs while the channel is of the feature's element (`activateAura`, in group `aura`). It becomes a host watch
   * rule (G3h) entering on `hasEffectTag("channel:<element>")` (an aura: `hasEffectTag("aura") && ...`, the aura request the aura
   * action applies) that applies the effect (v1's `addEffect`: replaceKey) lasting `while` that tag is held. v1 names an aura
   * feature's element only in the feature name ("Elemental Aura: <element>"), so an aura benefit needs `auraElement`.
   */
  private channelBenefit(value: unknown, path: string): Rule {
    if (this.category !== undefined && !(['classes', 'ancestries', 'communities', 'transformations'] as (string | undefined)[]).includes(this.category))
      reject(path, 'v1-ambiguous', 'v1 reads channel benefits from character features only; remove channelBenefit');
    const input = object(value, path, ['element', 'effect', 'auraElement']);
    const aura = text(input.element, `${path}/element`) === 'aura';
    if (aura && input.auraElement === undefined)
      reject(`${path}/element`, 'v1-aura-element', 'v1 picks an aura benefit by the feature name "Elemental Aura: <element>"; name its element with auraElement');
    if (!aura && input.auraElement !== undefined)
      reject(`${path}/auraElement`, 'v1-ambiguous', 'v1 reads auraElement only for an aura benefit (element "aura"); remove it');
    const element = aura ? identifier(input.auraElement, `${path}/auraElement`) : identifier(input.element, `${path}/element`);
    // v1 always overrides the benefit's own requiresEffect with the live channel effect's name, and an aura's group with "aura".
    const { requiresEffect: _overridden, ...definition } = object(input.effect, `${path}/effect`);
    const hostRun = this.hostRun, sweep = this.sweep;
    this.hostRun = false; this.sweep = false;
    const effect = this.effect(aura ? { ...definition, group: 'aura' } : definition, `${path}/effect`);
    this.hostRun = hostRun; this.sweep = sweep;
    // A watch rule whose effect has bindings is browser-run, not host-applied: the benefit would miss host-made channels and an
    // aura request would stay visible. No catalog benefit has a die, so that shape is not converted.
    if (effect.bindings)
      reject(`${path}/effect/die`, 'v1-benefit-bindings', 'A channel benefit is a host watch rule, which applies effects without bindings; remove die');
    const channel = `hasEffectTag(${JSON.stringify(`channel:${element}`)})`;
    effect.while = formula(effect.while === undefined ? channel
      : `(${typeof effect.while === 'object' ? effect.while.expr : String(effect.while)}) && ${channel}`);
    // Task TX3c: v1's host gave the party its Earth aura bonus in code (DruidEffects.earthGrant, while a druid held both the Earth
    // aura and the Earth channel); the aura effect now declares that grant, with the texts the host wrote.
    if (aura && element === 'Earth') effect.partyGrant = structuredClone(PRE_TX3C_EARTH_GRANT);
    return { id: aura ? 'aura-benefit' : 'channel-benefit',
      trigger: { type: 'watch', condition: formula(aura ? `hasEffectTag("aura") && ${channel}` : channel), edge: 'enter' },
      steps: [{ type: 'applyEffect', effect }] };
  }

  /**
   * v1 `resourceRoll` / `hopeDice`: the sheet asks how much of the resource to spend, posts that many dice as a chat roll
   * (a damage roll when it has a type) and only then pays the amount in place of any cost of that resource. v1 logs no report
   * for it. Gold is no v2 resource, so a gold roll rejects as an undeclared (global) pool.
   */
  private resourceRoll(input: LegacyObject, path: string): { resource: 'hope' | 'stress' | 'gold'; amount: Step; roll: Step; cost: NumberValue } | undefined {
    const field = input.resourceRoll !== undefined ? 'resourceRoll' : input.hopeDice !== undefined ? 'hopeDice' : undefined;
    if (!field) return undefined;
    const at = `${path}/${field}`;
    // v1 checks that a domain card is in the loadout or the item is in the inventory before it sends the roll; any other source
    // (a class feature, a heritage, a weapon) always fails there with "This card is no longer in your active loadout."
    if (!this.category || !['domain-cards', 'items', 'consumables'].includes(this.category))
      reject(at, 'v1-ambiguous', `v1 can open the ${field} dialog only for a domain card or an inventory item and reports an inactive card for anything else`);
    const spec = object(input[field], at, field === 'resourceRoll' ? ['resource', 'sides', 'bonusPerDie', 'type'] : ['sides', 'type']);
    const resource = field === 'hopeDice' ? 'hope' : oneOf(spec.resource, ['hope', 'stress', 'gold'], `${at}/resource`);
    const sides = numeric(spec.sides, `${at}/sides`);
    if (!Number.isInteger(sides) || sides < 2 || sides > 1000) reject(`${at}/sides`, 'v1-dice', 'Dice require 2-1000 sides');
    let bonus = 0;
    if (spec.bonusPerDie !== undefined) {
      bonus = numeric(spec.bonusPerDie, `${at}/bonusPerDie`);
      if (!Number.isInteger(bonus) || bonus < 0 || bonus > 1000) reject(`${at}/bonusPerDie`, 'v1-bounds', 'The bonus per die must be a whole number from 0 to 1000');
    }
    const type = spec.type === undefined ? undefined : oneOf(spec.type, ['magic', 'physical'], `${at}/type`);
    if (field === 'hopeDice' && type === undefined) reject(`${at}/type`, 'v1-shape', 'Expected "magic" or "physical"');
    const label = text(input.label, `${path}/label`);
    // A gold roll (task N2) chooses handfuls of 10 coins (the character's whole coins / 10) and pays 10 coins per handful.
    const gold = resource === 'gold';
    const name = resource === 'hope' ? 'Hope' : gold ? 'handfuls of gold' : 'Stress';
    return {
      resource,
      amount: { type: 'requestAmount', prompt: `${gold ? 'Handfuls of gold' : name} to ${resource === 'stress' ? 'mark' : 'spend'}`, min: 1,
        max: gold ? formula('floor(actor.tracks.gold.current / 10)') : this.available(resource, `${at}/resource`), maxLimit: 1000,
        as: 'amount', unavailable: this.notEnough(resource),
        submit: `${resource === 'stress' ? 'Mark' : 'Spend'} ${name} and roll` },
      roll: { type: 'requestChatRoll', label, count: formula('results.amount'), sides, spent: name, ...gold && { spentOne: 'handful of gold' },
        ...type !== undefined && { damage: type }, ...bonus > 0 && { bonus: formula(`results.amount * ${bonus}`) } },
      cost: formula(gold ? 'results.amount * 10' : 'results.amount'),
    };
  }

  /**
   * v1 `sendRoll`: a plain roll `<count>[d<sides>[kh<keep>]]` whose count may be one of the @values v1 substituted before sending
   * (each clamped as v1 clamped it), added to the Evasion when `base` is set. The host rolls it, so no result is revealed.
   */
  /**
   * v1 `damage` on a sheet action: the sheet opens the damage dialog of a feature weapon built from it (view.ts openFeatureDamage) and
   * charges the action once the roll was sent. The dialog rolls and posts the damage, so the result is revealed only by the send.
   */
  private damage(action: LegacyObject, path: string, field: 'damage' | 'chatDamage' = 'damage'): Extract<Step, { type: 'requestDamage' }> {
    const at = `${path}/${field}`;
    if (action.actionRoll !== undefined)
      reject(`${path}/actionRoll`, 'v1-ambiguous', 'v1 opens the damage dialog instead of rolling actionRoll; remove actionRoll or damage');
    const input = object(action[field], at, ['dice', 'fixed', 'extraDice', 'type', 'count']);
    // v1 substitutes a source resource (@name before the die) with its current value, at least 0, when it opens the dialog.
    const reference = typeof input.dice === 'string' ? /^@([A-Za-z_][\w-]*?)d(\d+)([+-]\d+)?$/.exec(input.dice.trim()) : null;
    // The damage an attack roll of the source carries as its weapon (task G2c) is named by literal dice, which v1 rolls the same.
    if (reference && this.attackDamage === `action-${String(action.id)}`)
      reject(at, 'v1-chat-damage', "v1 passes this damage as the weapon of the source's attack roll; a weapon's dice count must be a number, not a resource");
    const dice: Dice = reference ? { ...this.dice(`1d${reference[2]}${reference[3] ?? ''}`, `${at}/dice`),
      count: nonnegative(this.amount(`@${reference[1]}`, `${at}/dice`)) } : this.dice(input.dice, `${at}/dice`);
    const step: Extract<Step, { type: 'requestDamage' }> = { type: 'requestDamage', dice };
    if (input.fixed !== undefined && flag(input.fixed, `${at}/fixed`)) step.fixed = true;
    if (input.type !== undefined) step.damageType = oneOf(input.type, ['physical', 'magic'], `${at}/type`);
    if (input.count !== undefined) {
      oneOf(input.count, ['spellcast'], `${at}/count`);
      step.spellcastCount = true;
    }
    if (input.extraDice !== undefined) {
      const extra = numeric(input.extraDice, `${at}/extraDice`);
      if (!Number.isInteger(extra) || extra < 0 || extra > 1000) reject(`${at}/extraDice`, 'v1-bounds', 'extraDice must be a whole number from 0 to 1000');
      if (extra > 0) step.extraDice = extra;
    }
    return step;
  }

  /**
   * v1 `Automation.spellcastSuccessSteps` (task G2c, Flight): when the card's own Spellcast action roll (not a reaction) succeeds
   * against the card's `spellcastDifficulty` or is critical, v1's host applies the steps silently (OnlineSessionServer
   * applyDomainSuccess, host effect stacking). That is an automatic after-roll rule of the card on its own roll, with no report.
   */
  private spellcastSuccess(input: LegacyObject, path: string): Rule {
    const at = `${path}/spellcastSuccessSteps`;
    if (this.category !== 'domain-cards' || !this.entryName)
      reject(at, 'v1-ambiguous', "v1 applies spellcastSuccessSteps only for a domain card's own Spellcast roll");
    // v1's host refuses the roll itself when the card has no whole difficulty.
    const difficulty = input.spellcastDifficulty === undefined ? NaN : numeric(input.spellcastDifficulty, `${path}/spellcastDifficulty`);
    if (!Number.isInteger(difficulty)) reject(at, 'v1-ambiguous', "v1's host refuses the card's Spellcast roll without a whole spellcastDifficulty; add one");
    const hostRun = this.hostRun, sweep = this.sweep;
    this.hostRun = true; this.sweep = false;
    const steps = this.steps(input.spellcastSuccessSteps, at);
    this.hostRun = hostRun; this.sweep = sweep;
    return { id: 'spellcast-success', label: this.entryName,
      trigger: { type: 'roll', phase: 'after', on: this.rollTarget(`card:${this.entryName}`, at), activation: 'automatic', audience: 'self', scope: 'any' },
      condition: formula(`event.roll.hasDuality && contains(event.roll.tags, "spellcast") && !contains(event.roll.tags, "reaction") && (event.roll.critical || event.roll.total >= ${difficulty})`),
      steps, presentation: { noReport: true } };
  }

  /**
   * v1 `automaticRestUse` (task RD3): a spell with a rest limit (`uses`) that spends one use by itself when its own Spellcast roll
   * succeeds against the card's `spellcastDifficulty` or is critical (`automaticRestUseOnAttempt`: on every roll). v1's
   * Spellcast button is blocked while no use is left and the host refuses the roll then; v2 spends the use in an automatic
   * after-roll rule of the card's own roll and blocks the prose Spellcast button through `presentation.spellcastCounter`.
   * Returns undefined for `automaticRestUse: false` (v1 reads only a true flag).
   */
  private automaticRestUse(input: LegacyObject, path: string): Rule | undefined {
    const at = `${path}/automaticRestUse`;
    const automatic = input.automaticRestUse === undefined ? false : flag(input.automaticRestUse, at);
    const attempt = input.automaticRestUseOnAttempt === undefined ? false : flag(input.automaticRestUseOnAttempt, `${path}/automaticRestUseOnAttempt`);
    if (!automatic) {
      if (attempt) reject(`${path}/automaticRestUseOnAttempt`, 'v1-ambiguous', 'v1 reads automaticRestUseOnAttempt only beside automaticRestUse; add or remove it');
      return undefined;
    }
    if (this.category !== 'domain-cards' || !this.sourceName)
      reject(at, 'v1-ambiguous', "v1 spends the use automatically only for a domain card's or grimoire spell's own Spellcast roll");
    // v1's host refuses the Spellcast roll without a whole spellcastDifficulty and a rest limit.
    const difficulty = input.spellcastDifficulty === undefined ? NaN : numeric(input.spellcastDifficulty, `${path}/spellcastDifficulty`);
    if (!Number.isInteger(difficulty)) reject(at, 'v1-ambiguous', "v1's host refuses the card's Spellcast roll without a whole spellcastDifficulty; add one");
    if (!this.sourceLimit) reject(at, 'v1-ambiguous', "v1's host refuses the card's Spellcast roll without a use limit (uses); add one");
    return { id: 'rest-use', label: this.sourceName,
      trigger: { type: 'roll', phase: 'after', on: this.rollTarget(`card:${this.sourceName}`, at), activation: 'automatic', audience: 'self', scope: 'any' },
      condition: formula('event.roll.hasDuality && contains(event.roll.tags, "spellcast") && !contains(event.roll.tags, "reaction")'
        + (attempt ? '' : ` && (event.roll.critical || event.roll.total >= ${difficulty})`)),
      steps: [{ type: 'use', counter: 'source' }], presentation: { noReport: true } };
  }

  /**
   * v1 `portions` (task G3d), a consumable's declared pool of portions: the action keeps the unit while portions remain after
   * it was paid, and using up a unit refills every portion pool of the item to its initial value (`useConsumableUnit`). Only a
   * consumable reads it, and only for a pool the item declares (v1 refills only declared pools).
   */
  private portionPool(value: unknown, path: string): string {
    if (this.category !== 'consumables') reject(path, 'v1-ambiguous', 'v1 reads portions only for a consumable; remove portions');
    const id = text(value, path);
    if (!this.resourceInitial.has(id))
      reject(path, 'v1-reference', `portions names "${id}", which this item does not declare as a resource; v1 refills only declared pools`);
    return id;
  }

  /**
   * The steps that use up one consumable unit after an action (task G3d): refill every portion pool of the item to its initial
   * value (before the unit leaves, as v1 refills before it drops the emptied stack), then consume the unit. An action with
   * `portions` does that only once its pool is empty after the action was paid.
   */
  private consumeUnit(portions: string | undefined): Step[] {
    const unit: Step[] = [...this.portionPools].map(([id, initial]): Step =>
      ({ type: 'change', resource: { resource: id }, operation: 'set', amount: structuredClone(initial) }));
    unit.push({ type: 'consumeItem', amount: 1 });
    return portions === undefined ? unit : [{ type: 'branch', condition: formula(`resources[${JSON.stringify(portions)}] <= 0`), then: unit }];
  }

  /**
   * v1 `selectedAmount` is set by the sheet (`withSelectedAmount`) and by the host (`ArcanaSageRules.selectAmount`) to the amount
   * the player chose, replacing any authored value, so it converts beside `selectAmount` as the run's `results.amount`. Without
   * a chosen amount the authored number would show as a fixed `{amount}`, which has no v2 form. Task G3d.
   */
  private selectedAmountField(input: LegacyObject, path: string): void {
    numeric(input.selectedAmount, `${path}/selectedAmount`);
    if (input.selectAmount === undefined)
      reject(`${path}/selectedAmount`, 'v1-ambiguous', 'v1 sets selectedAmount from the amount the player chooses (selectAmount); without it the authored number is a fixed {amount}, so remove it');
    if (JSON.stringify(input.texts ?? {}).includes('{amount'))
      reject(`${path}/texts`, 'v1-ambiguous', "v1 previews the authored selectedAmount in a text's {amount} before the amount is chosen; remove selectedAmount or {amount}");
  }

  /**
   * v1 `layerRoll` (task G3d, Confusing Aura): the host rolls a d6 per layer of the pool; any 5 or higher destroys one layer and
   * the attack fails, otherwise every layer ends and the damage is taken. It reports the result and the remaining layers.
   * v2 rolls the dice in the run (a plain roll, shown with the action's report in the commit that applies the pool) and clears one
   * layer or all of them. The effect that carries the layers ends through its `tokenResource` lifecycle when the pool is empty.
   * v1 reads only a host-owned action without an action roll (the sheet runs any other action without it), and the host's other
   * rolls and lines of the action would share its card in an order v2 cannot reproduce.
   */
  /**
   * v1 `specialAction` (task I5), a card action v1's host resolves by kind (`SpecialCardActions.apply`): it pays the source's uses
   * (never the action's own `uses` or its declared `cost`) and applies the kind. Returns the steps that replace the action's steps.
   *
   * - `massDisguise`: v1 marks one Stress (the declared cost is only the button's preview, so it must be absent or one Stress) and
   *   starts the countdown "Mass Disguise — <character>" at 8: a Stress spend, `startCountdown` and v1's guidance line.
   * - `nightTerror`: v1 asks how much GM Fear is stolen (0 to the GM's pool), discards it and rolls that many d6 as the damage to
   *   each Horrified target, posted by the host with the commit (`requestChatRoll.host`, one request as v1's; the host refuses
   *   more Fear than its live pool holds, so a refusal posts nothing) as a damage roll card that carries v1's lines (the remaining
   *   Fear is the host's, `{fear}`); with no Fear stolen it posts v1's two lines as
   *   the action's report. The roll card is the record (`presentation.explicitReport`, no report steps on that branch).
   * - `vitality` (task J4): see `vitality`.
   */
  private specialAction(input: LegacyObject, path: string): { kind: 'vitality' | 'massDisguise' | 'nightTerror'; steps: Step[] } {
    const at = `${path}/specialAction`;
    const kind = oneOf(input.specialAction, ['vitality', 'massDisguise', 'nightTerror'], at);
    const allowed = ['id', 'label', 'description', 'texts', 'cost', 'specialAction', 'requiresResource', 'resourceEmpty', 'requiresEffect',
      'excludesEffect', 'requiresFeature', 'excludesFeature', 'minimumHope', 'requiresZeroHope', 'loadoutDomain'];
    const ignored = Object.keys(input).find(key => !allowed.includes(key));
    if (ignored !== undefined)
      reject(pointer(path, ignored), 'v1-ambiguous', `v1's host resolves a special card action by its kind and ignores ${ignored}; remove it`);
    if (kind === 'vitality') return this.vitality(input, path);
    if (kind === 'massDisguise') {
      const cost = input.cost === undefined ? undefined : object(input.cost, `${path}/cost`);
      if (cost && (Object.keys(cost).length !== 1 || cost.stress !== 1))
        reject(`${path}/cost`, 'v1-ambiguous', "v1's host marks exactly one Stress for Mass Disguise whatever the cost says; declare a cost of one Stress or none");
      return { kind, steps: [
        { type: 'startCountdown', name: 'Mass Disguise — {actor}', values: { actor: formula('actor.name') }, start: 8 },
        { type: 'report', text: 'The GM ticks it down as a consequence; the disguises drop when it triggers.' },
      ] };
    }
    if (input.cost !== undefined)
      reject(`${path}/cost`, 'v1-ambiguous', "v1's host never pays a cost for Night Terror; remove it");
    const damage = 'Damage to each Horrified target:';
    return { kind, steps: [
      { type: 'requestAmount', prompt: 'Fear stolen (number of Horrified targets)', min: 0, max: formula('gm.fear'), maxLimit: 1000,
        as: 'stolen', submit: 'Steal Fear and roll' },
      { type: 'changeFear', operation: 'clear', amount: formula('results.stolen') },
      { type: 'branch', condition: formula('results.stolen > 0'),
        // v1's host checks the stolen Fear against the live pool, discards it and rolls in one request: the host posts the roll
        // with the commit (`host`), and the card reads the Fear the commit left (`{fear}`).
        then: [{ type: 'requestChatRoll', label: 'Night Terror damage', count: formula('results.stolen'), sides: 6, damage: 'physical',
          host: true, consequence: `Stole and discarded {stolen} GM Fear (remaining: {fear}). ${damage} {result}.`,
          values: { stolen: formula('results.stolen') } }],
        else: [{ type: 'report', text: 'Stole and discarded 0 GM Fear (remaining: {remaining}).', values: { remaining: formula('gm.fear') } },
          { type: 'report', text: `${damage} 0 (no Fear stolen).` }] },
    ] };
  }

  /**
   * v1 `copycat` (task J3), Copycat's action: the player picks a domain card of level 1 to 8 from another active character's
   * loadout, and the host (`OnlineSessionServer.copycatAction`) charges half its printed level in Hope, spends the card's
   * once-per-long-rest use (it refuses any other source limit), replaces the card it borrowed before with a copy of the catalog
   * card and reports it. `borrowCard` asks and emits the borrowing (the host builds the copy), the cost is the card's Hope, and
   * the report names the card and its lender. v1's host ignores every other field of the action, so they are rejected.
   */
  private copycatAction(input: LegacyObject, path: string): { ask: Step; steps: Step[] } {
    const at = `${path}/copycat`;
    if (!flag(input.copycat, at)) reject(at, 'v1-ambiguous', 'copycat must be true; remove it');
    const allowed = ['id', 'label', 'description', 'texts', 'copycat', 'requiresResource', 'resourceEmpty', 'requiresEffect',
      'excludesEffect', 'requiresFeature', 'excludesFeature', 'minimumHope', 'requiresZeroHope', 'loadoutDomain'];
    const ignored = Object.keys(input).find(key => !allowed.includes(key));
    if (ignored !== undefined)
      reject(pointer(path, ignored), 'v1-ambiguous', `v1's host resolves Copycat by its own rules and ignores ${ignored}; remove it`);
    const limit = this.counters.find((counter): counter is Extract<Step, { type: 'counter' }> => counter.type === 'counter' && counter.id === 'source');
    if (!limit || limit.max !== 1 || limit.per !== 'longRest')
      reject(at, 'v1-ambiguous', 'v1 refuses Copycat unless its source limit is once per long rest; declare that limit');
    return {
      ask: { type: 'borrowCard', prompt: 'Copycat - choose a domain card', maxLevel: 8, as: 'copied' },
      steps: [{ type: 'report', text: 'Copied {card} from {from}; ends on any rest or when that actor vaults the original card.',
        values: { card: formula('results.copied.name'), from: formula('results.copied.from') } }],
    };
  }

  /**
   * v1 `specialAction: "vitality"` (task J4), the Vitality card: once, the player chooses two distinct permanent benefits (one HP
   * slot, one Stress slot, +2 to both damage thresholds); the slots are granted for good, the benefits are recorded on the
   * permanent effect "Vitality" (removable only in sheet edit mode, which reverses the slots) and the card moves to the vault for
   * good (a fixed testing loadout keeps it, marked permanently used). The state `vitalityBenefits` (the reserved legacy slot of the
   * sheet field) is only read, so a legacy-used card cannot be used again; a use leaves the effect, which blocks it too. The effect of each combination is its own `applyEffect` (the
   * +2 thresholds are a passive `modify` of the effect), as an effect's modifiers are static. v1 pays the source's uses only and
   * never an action cost.
   */
  private vitality(input: LegacyObject, path: string): { kind: 'vitality'; steps: Step[] } {
    if (this.category !== 'domain-cards')
      reject(`${path}/specialAction`, 'v1-ambiguous', 'v1 vaults the card Vitality lives on; only a domain card has one');
    if (input.cost !== undefined) reject(`${path}/cost`, 'v1-ambiguous', "v1's host never pays a cost for Vitality; remove it");
    this.extraRules.push({ id: 'vitality-state', trigger: { type: 'passive' },
      steps: [{ type: 'state', id: 'vitalityBenefits', valueType: { array: 'string', maxItems: 3 }, initial: [] }] });
    const benefits = [{ id: 'hp', label: 'One Hit Point slot', text: '+1 HP slot' }, { id: 'stress', label: 'One Stress slot', text: '+1 Stress slot' },
      { id: 'thresholds', label: '+2 bonus to your damage thresholds', text: '+2 to both damage thresholds' }];
    const combos = [[0, 1], [0, 2], [1, 2]].map(([a, b]) => {
      const chosen = [benefits[a], benefits[b]];
      const other = benefits.find(benefit => !chosen.includes(benefit))!;
      const thresholds = chosen.some(benefit => benefit.id === 'thresholds');
      const effect: Effect = { key: 'Vitality', name: 'Vitality', kind: 'buff', duration: 'permanent', stacking: 'stack',
        text: `Permanent benefits: ${chosen.map(benefit => benefit.text).join(', ')}. Removable only in sheet edit mode; removal reverses these benefits.`,
        ...thresholds && { automation: { rules: [{ id: 'thresholds', trigger: { type: 'passive' }, steps: [{ type: 'modify', stat: 'thresholds', value: 2 }] }] } } };
      return { type: 'branch', condition: formula(`!contains(results.benefits, ${JSON.stringify(other.id)})`),
        then: [{ type: 'applyEffect', effect, as: 'vitality' },
          ...chosen.filter(benefit => benefit.id !== 'thresholds').map((benefit): Step => ({ type: 'grant', stat: benefit.id as 'hp' | 'stress',
            amount: 1, lifetime: 'permanent', record: formula('results.vitality') }))] } as Step;
    });
    return { kind: 'vitality', steps: [
      // A sheet saved by v1 (or migrated from it) holds the benefits in the state; a use of this action leaves the effect instead. The
      // action never writes the state: its legacy slot mirrors the sheet's `vitalityBenefits`, which v1's `migrateVitality` (host and
      // browser) turns into a second, marked Vitality effect when it finds none marked.
      { type: 'require', when: formula('count(state.vitalityBenefits) == 0 && !hasEffect("Vitality")'), unavailable: 'Vitality has already been used permanently.' },
      { type: 'choose', prompt: 'Choose exactly two distinct benefits.', options: benefits.map(({ id, label }) => ({ id, label })),
        min: 2, max: 2, as: 'benefits' },
      ...combos,
      { type: 'moveCard', operation: 'vault', permanent: true },
    ] };
  }

  /**
   * v1 `channelRawPower` (task J4, Sorcerer Channel Raw Power): the player picks a card of the active loadout and a benefit; the
   * card goes to the vault and the benefit is either Hope equal to its level (capped at the Hope slots) or the defined effect
   * with `@cardLevel` as twice the level and its text naming the card. The effect's own `text` is replaced by v1's line and every
   * option's `value` must be `@cardLevel` (v1 overwrites all of them).
   */
  private channelRawPower(value: unknown, path: string): Step[] {
    const input = object(value, path);
    if (!Array.isArray(input.rollOptions) || input.rollOptions.some(option => !isObject(option) || option.value !== '@cardLevel'))
      reject(`${path}/rollOptions`, 'v1-ambiguous', 'v1 gives every roll option of the effect twice the card level; declare each value as "@cardLevel"');
    this.cardLevelEffect = true;
    let effect: Effect;
    try { effect = this.effect(input, path); } finally { this.cardLevelEffect = false; }
    effect.text = '{card} (level {level}): +{bonus} damage on one spell.';
    effect.bindings = { card: formula('results.card.name'), level: formula('results.card.level'), bonus: formula('results.card.level * 2') };
    return [
      { type: 'moveCard', operation: 'vault', prompt: 'Choose a card from your loadout to move into the vault.', as: 'card' },
      { type: 'choose', prompt: 'Choose the benefit of the vaulted card.', min: 1, max: 1, as: 'benefit', options: [
        { id: 'hope', label: 'Gain Hope equal to the card level' }, { id: 'damage', label: 'Prepare a bonus of twice the card level to a damaging spell' }] },
      { type: 'branch', condition: formula('contains(results.benefit, "hope")'),
        then: [{ type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: formula('results.card.level') }],
        else: [{ type: 'applyEffect', effect }] },
    ];
  }

  /**
   * v1 `chooseEffects` (task J4, Transcendence): the player chooses exactly `count` different options and each chosen option's
   * effect is applied, in the options' order; an option with `chooseTrait` also asks for a trait and replaces `@choice` of its
   * modifiers' stats by it and appends it to the effect's name (one effect per trait; v1 shares one trait choice, so at most
   * one option may ask). The report lists v1's "Gained <effect>: <benefit>." lines.
   */
  private chooseEffects(value: unknown, path: string): Step[] {
    const input = object(value, path, ['count', 'options']);
    const options = array(input.options, `${path}/options`);
    const count = numeric(input.count, `${path}/count`);
    if (!Number.isInteger(count) || count < 1 || count > options.length || options.length > 32)
      reject(`${path}/count`, 'v1-bounds', 'count must be a whole number from 1 to the number of options (at most 32)');
    const brace = (line: string) => line.replace(/[{}]/g, char => char + char);
    const ids = new Set<string>();
    let traitOptions = 0;
    const branches = options.map((entry, i): Step => {
      const at = `${path}/options/${i}`;
      const option = object(entry, at, ['id', 'label', 'texts', 'effect', 'chooseTrait']);
      const id = identifier(option.id, `${at}/id`);
      if (ids.has(id)) reject(`${at}/id`, 'v1-ambiguous', `Duplicate option ID "${id}"`);
      ids.add(id);
      const label = text(option.label, `${at}/label`);
      const effect = object(option.effect, `${at}/effect`);
      const applied = (definition: unknown, line: string): Step[] => [{ type: 'applyEffect', effect: this.effect(definition, `${at}/effect`) },
        { type: 'report', text: brace(line) }];
      let then: Step[];
      if (option.chooseTrait !== undefined && flag(option.chooseTrait, `${at}/chooseTrait`)) {
        if (++traitOptions > 1)
          reject(`${at}/chooseTrait`, 'v1-ambiguous', 'v1 shares one trait choice between options; only one option may ask for a trait');
        const name = text(effect.name, `${at}/effect/name`);
        if (!Array.isArray(effect.modifiers) || !effect.modifiers.some(modifier => isObject(modifier) && typeof modifier.stat === 'string' && modifier.stat.includes('@choice')))
          reject(`${at}/effect/modifiers`, 'v1-ambiguous', 'A trait option replaces "@choice" in a modifier stat; none names it');
        then = [{ type: 'choose', prompt: 'Choose a trait to increase.', options: TRAITS.map(trait => ({ id: trait, label: trait })), min: 1, max: 1, as: 'trait' },
          ...TRAITS.map((trait): Step => ({ type: 'branch', condition: formula(`contains(results.trait, ${JSON.stringify(trait)})`),
            then: applied({ ...effect, name: `${name} (${trait})`, modifiers: (effect.modifiers as unknown[]).map(modifier =>
              isObject(modifier) && typeof modifier.stat === 'string' ? { ...modifier, stat: modifier.stat.replace('@choice', trait) } : modifier) },
            `Gained ${name} (${trait}): ${label} (${trait}).`) }))];
      } else then = applied(effect, `Gained ${text(effect.name, `${at}/effect/name`)}: ${label}.`);
      return { type: 'branch', condition: formula(`contains(results.benefits, ${JSON.stringify(id)})`), then };
    });
    return [{ type: 'choose', prompt: `Choose exactly ${count} different benefits.`, min: count, max: count, as: 'benefits',
      options: options.map(entry => ({ id: String((entry as LegacyObject).id), label: String((entry as LegacyObject).label) })) }, ...branches];
  }

  private layerRoll(input: LegacyObject, path: string, hostAction: boolean, rule: Rule): void {
    const at = `${path}/layerRoll`;
    const pool = this.customResource(input.layerRoll, at);
    if (!this.resources.has(pool))
      reject(at, 'v1-reference', `layerRoll names "${pool}", which this source does not declare as a resource`);
    if (!hostAction)
      reject(at, 'v1-ambiguous', 'v1 rolls layerRoll only for a host-owned action without an action roll; the sheet runs any other action without it');
    for (const field of ['damage', 'sendRoll', 'resourceRoll', 'hopeDice', 'selectAmount', 'table', 'check', 'steps', 'report', 'chatDamage', 'chatBenefits', 'target'])
      if (input[field] !== undefined)
        reject(pointer(path, field), 'v1-ambiguous', `v1's host shows ${field} beside the layer roll on the roll's card in an order v2 cannot reproduce; remove it`);
    if (isObject(input.cost) && input.cost[pool] !== undefined)
      reject(`${path}/cost/${pool}`, 'v1-ambiguous', 'v1 pays this cost and then rolls and rewrites the same pool; remove it');
    const label = text(input.label, `${path}/label`);
    const layers = `resources[${JSON.stringify(pool)}]`;
    const effect = input.requiresEffect === undefined ? 'the layers' : text(input.requiresEffect, `${path}/requiresEffect`);
    rule.steps.push(
      { type: 'require', when: formula(`${layers} >= 1`), unavailable: `The ${this.resourceLabels.get(pool)} pool is empty.` },
      { type: 'roll', dice: { count: formula(layers), sides: 6 }, label, as: 'layerRoll' },
      { type: 'forEach', collection: formula('results.layerRoll.dice'), item: 'layerDie', maxIterations: 1000, steps: [],
        collect: formula('locals.layerDie.face >= 5'), as: 'layerSaves' },
      { type: 'branch', condition: formula('anyOf(results.layerSaves)'),
        then: [{ type: 'change', operation: 'clear', resource: { resource: pool }, amount: 1 },
          { type: 'report', text: 'Attack fails; one layer is destroyed. {remaining} layers remain.', values: { remaining: formula(layers) } }],
        else: [{ type: 'change', operation: 'clear', resource: { resource: pool }, amount: 'all' },
          { type: 'report', text: `All dice were 4 or lower: take the damage and ${effect} ends.`, values: {} }] });
  }

  /**
   * Task Z5: whether a host-owned action's `resourceRoll` is v1's plain roll: untyped, and its faces are read by a roll trigger of
   * the same card (`on: "featureAction:card:<this card>:<action id>"` with `containsDie`). v1's host rolled such a roll as d6 dice
   * alone for one card by its name (Invigoration) and as magic damage for every other; the trigger that reads the faces is the data
   * that says which, so no other shape converts.
   */
  private plainHostResourceRoll(input: LegacyObject): boolean {
    if (!isObject(input.resourceRoll) || input.resourceRoll.type !== undefined || this.category !== 'domain-cards' || !this.sourceName
        || typeof input.id !== 'string') return false;
    const tag = `featureAction:card:${this.sourceName}:${input.id}`;
    return this.triggersInput.some(trigger => isObject(trigger) && trigger.on === tag && trigger.containsDie !== undefined);
  }

  /**
   * v1 `hostOwned` and `hostRollAction` on a sheet action (task G2c). A host-owned action's host does not substitute `@amount`
   * (the sheet does, for its own actions) and rolls only its own resource dice by card name, so neither converts. A
   * `hostRollAction` makes the host pay the action's cost and its source's uses when it posts the action roll, and nothing else:
   * the v2 requested roll's run pays the same after the send (task F1b), and fields the host would ignore are rejected.
   */
  private hostActionChecks(input: LegacyObject, path: string, hostAction: boolean): void {
    if (hostAction && JSON.stringify(input).includes('@amount'))
      reject(`${path}/hostOwned`, 'v1-ambiguous', "v1's host does not substitute @amount in a host-owned action; write the amount out or remove hostOwned");
    if (hostAction && input.resourceRoll !== undefined && !this.plainHostResourceRoll(input))
      reject(`${path}/resourceRoll`, 'v1-unsupported', "v1's host rolls a host-owned action's resource dice as damage, except for one card it rolls as a plain roll by name; only an untyped roll whose faces a roll trigger of the same card reads (containsDie) converts, as that plain roll");
    if (input.hostRollAction === undefined || !flag(input.hostRollAction, `${path}/hostRollAction`)) return;
    if (input.actionRoll === undefined)
      reject(`${path}/hostRollAction`, 'v1-ambiguous', 'v1 reads hostRollAction only beside actionRoll; remove it');
    for (const field of ['steps', 'report', 'uses', 'usesSource', 'table', 'selectAmount', 'confirm'])
      if (input[field] !== undefined)
        reject(pointer(path, field), 'v1-ambiguous', `v1's host pays only the cost and the source's uses of a hostRollAction when it posts the roll and ignores ${field}; remove it`);
  }

  /**
   * The rolls v1's host makes for a roll trigger or a host-owned action (task G2c), as v2 steps placed before the spends (the host
   * rolls before it pays): fixed or host-owned `damage` is rolled at once with v1's host dice and posted as the feature's damage
   * roll, a trigger's other `damage` opens the spell damage dialog from the chat card (critical when the roll is), `sendRoll` is a
   * plain roll, and a trigger's `resourceRoll` asks for the amount and rolls that many dice as damage. The roll's card is the
   * record: the rule reports nothing, and v1's host line under the source's name becomes the roll's `consequence`. Returns undefined
   * when there is no host roll; `amount` names a resource whose cost grows by `results.amount`.
   */
  private hostRolls(input: LegacyObject, path: string, kind: 'action' | 'option' | 'trigger', hostOwned: boolean, action: string,
    rule: Rule): { amount?: string; paid?: Step[] } | undefined {
    const fields = (['damage', 'sendRoll', 'resourceRoll', 'halfProficiencyDamage'] as const).filter(field => input[field] !== undefined
      && !(field === 'halfProficiencyDamage' && !flag(input[field], `${path}/${field}`)));
    if (!fields.length) return undefined;
    if (fields.length > 1)
      reject(`${path}/${fields[1]}`, 'v1-ambiguous', `v1's host makes one roll for ${fields[0]} and drops the ${fields[1]} beside it; remove one of them`);
    const label = text(input.label, `${path}/label`);
    const description = input.description === undefined ? '' : text(input.description, `${path}/description`, true);
    const consequence = (value: string, at: string) => {
      if (/[{}]/.test(value.replaceAll('{result}', '')))
        reject(at, 'v1-text', "This text is shown on the roll's card, where only {result} is replaced");
      return value.trim() ? { consequence: value.slice(0, 1000) } : {};
    };
    rule.presentation = { ...rule.presentation, noReport: true };
    // Report lines v1's host would put on the roll's card instead of the source's report; the steps' lines are dropped by the
    // host's damage roll, so only a plain roll restricts them.
    if (input.report !== undefined && fields[0] !== 'sendRoll') {
      const report = object(input.report, `${path}/report`, ['text', 'amount', 'dice', 'resource', 'per']);
      text(report.text, `${path}/report/text`, true);
    }
    if (fields[0] === 'halfProficiencyDamage') {
      // v1 Glancing Blow: the damage dialog of the failed attack's weapon at half Proficiency (rounded up), paid on the send.
      if (kind !== 'trigger') reject(`${path}/halfProficiencyDamage`, 'v1-ambiguous', 'v1 reads halfProficiencyDamage only from roll triggers');
      rule.steps.push({ type: 'requestDamage', weapon: 'event', halfProficiency: true });
      return {};
    }
    if (fields[0] === 'damage') {
      const at = `${path}/damage`;
      const spec = object(input.damage, at, ['dice', 'fixed', 'extraDice', 'type', 'count']);
      const fixed = spec.fixed !== undefined && flag(spec.fixed, `${at}/fixed`);
      const type = spec.type === undefined ? undefined : oneOf(spec.type, ['physical', 'magic'], `${at}/type`);
      const spellcast = spec.count !== undefined && oneOf(spec.count, ['spellcast'], `${at}/count`) === 'spellcast';
      const extra = spec.extraDice === undefined ? 0 : numeric(spec.extraDice, `${at}/extraDice`);
      if (!Number.isInteger(extra) || extra < 0 || extra > 1000) reject(`${at}/extraDice`, 'v1-bounds', 'extraDice must be a whole number from 0 to 1000');
      const dice = this.dice(spec.dice, `${at}/dice`);
      if (kind === 'trigger' && !fixed && !hostOwned) {
        // v1's chat card opens the spell damage dialog (magic unless typed, tagged spelldamage, critical like the roll) and pays the
        // trigger once the damage was sent.
        rule.steps.push({ type: 'requestDamage', dice, damageType: type ?? 'magic', spell: true, critical: formula('event.roll.critical'),
          ...spellcast && { spellcastCount: true }, ...extra > 0 && { extraDice: extra } });
        return {};
      }
      if (extra > 0) reject(`${at}/extraDice`, 'v1-ambiguous', "v1's host rolls this damage itself and ignores extraDice; remove it");
      const bonus = dice.bonus ?? 0;
      if (typeof bonus !== 'number' || bonus < 0)
        reject(`${at}/dice`, 'v1-dice', "v1's host damage roll converts only a nonnegative flat bonus after the dice");
      // v1's host keeps fixed dice; otherwise each dice term becomes Proficiency dice (Spellcast dice times the term's count).
      const count: NumberValue = fixed ? dice.count : spellcast
        ? formula(`max(0, actor.stats.spellcast)${dice.count === 1 ? '' : ` * ${expression(dice.count)}`}`)
        : formula('max(0, actor.stats.proficiency)');
      rule.steps.push({ type: 'requestChatRoll', label, count, sides: dice.sides as number, ...bonus > 0 && { bonus },
        damage: type ?? 'physical', ...consequence(`${type ?? 'physical'} damage. ${description}`, `${path}/description`), action });
      return {};
    }
    if (fields[0] === 'resourceRoll') {
      // v1's chat card asks for the amount (ActionDef selectAmount's dialog), and its host adds it to the cost and rolls that many
      // dice (plus the bonus per die) as fixed damage, magic unless typed.
      const at = `${path}/resourceRoll`;
      const spec = object(input.resourceRoll, at, ['resource', 'sides', 'bonusPerDie', 'type']);
      const resource = oneOf(spec.resource, ['hope', 'stress'], `${at}/resource`);
      const sides = numeric(spec.sides, `${at}/sides`);
      const bonus = spec.bonusPerDie === undefined ? 0 : numeric(spec.bonusPerDie, `${at}/bonusPerDie`);
      if (!Number.isInteger(bonus) || bonus < 0 || bonus > 1000) reject(`${at}/bonusPerDie`, 'v1-bounds', 'The bonus per die must be a whole number from 0 to 1000');
      const type = spec.type === undefined ? 'magic' : oneOf(spec.type, ['physical', 'magic'], `${at}/type`);
      for (const field of ['selectAmount', 'cost'] as const)
        if (field === 'selectAmount' ? input.selectAmount !== undefined : isObject(input.cost) && input.cost[resource] !== undefined)
          reject(pointer(path, field), 'v1-ambiguous', `v1's host adds the rolled amount to the ${resource} cost and reads one amount; remove ${field === 'cost' ? `the ${resource} cost` : field}`);
      const amount: Step = { type: 'requestAmount', prompt: resource === 'stress' ? 'Stress to mark' : 'Hope to spend', min: 1,
        max: this.available(resource, `${at}/resource`), maxLimit: 1000, as: 'amount', unavailable: this.notEnough(resource) };
      if (kind === 'action' && this.plainHostResourceRoll(input)) {
        // Task Z5: the plain roll of a host-owned action whose faces a roll trigger of the card reads (v1 rolled it so for that card,
        // Invigoration, by name): the dice alone, with v1's lines ("Selected N <resource>." and the report) as the card's consequence.
        if (bonus > 0) reject(`${at}/bonusPerDie`, 'v1-ambiguous', "v1's host rolls this plain roll's dice alone and ignores bonusPerDie; remove it");
        if (sides !== 6) reject(`${at}/sides`, 'v1-ambiguous', "v1's host rolls this plain roll as d6 whatever sides says; set sides to 6");
        const selected = this.selected(resource);
        let line = selected.text;
        if (input.report !== undefined) {
          const report = object(input.report, `${path}/report`, ['text']);
          const added = text(report.text, `${path}/report/text`, true);
          if (/[{}]/.test(added)) reject(`${path}/report/text`, 'v1-text', "v1's host shows this text on the roll's card unchanged except {amount} (0) and {result}; write it without braces");
          if (added.trim()) line += ` ${added}`;
        }
        rule.steps.push(amount, { type: 'requestChatRoll', label, count: formula('results.amount'), sides,
          consequence: line.slice(0, 1000), values: selected.values, action });
        return { amount: resource };
      }
      rule.steps.push(amount,
      { type: 'requestChatRoll', label, count: formula('results.amount'), sides, ...bonus > 0 && { bonus: formula(`results.amount * ${bonus}`) },
        damage: type, ...consequence(`${type} damage. ${description}`, `${path}/description`), action });
      return { amount: resource };
    }
    // sendRoll: v1's host substitutes only @total_proficiency and rolls the dice alone; Evasion (base) is named on the card.
    const at = `${path}/sendRoll`;
    const send = object(input.sendRoll, at, ['dice', 'base', 'label']);
    text(send.label, `${at}/label`);
    const dice = text(send.dice, `${at}/dice`);
    const match = /^(?:(\d+)|@total_proficiency)(?:d(\d+)(?:kh(\d+))?)?$/.exec(dice);
    if (!match) reject(`${at}/dice`, 'v1-dice', "v1's host rolls <count>[d<sides>[kh<keep>]] where the count is a whole number or @total_proficiency");
    const [, literal, sides, keep] = match;
    if (sides !== undefined && (Number(sides) < 2 || Number(sides) > 1000)) reject(`${at}/dice`, 'v1-dice', 'Dice require 2-1000 sides');
    if (keep !== undefined && (Number(keep) < 1 || Number(keep) > 1000)) reject(`${at}/dice`, 'v1-dice', 'Kept dice must be from 1 to 1000');
    if (literal !== undefined && Number(literal) > 1000) reject(`${at}/dice`, 'v1-dice', 'Dice require 0-1000 dice');
    const evasion = send.base !== undefined && oneOf(send.base, ['evasion'], `${at}/base`) === 'evasion';
    // The host's lines become the card's consequence, so fields that add more lines (in an order the card cannot keep) reject.
    for (const field of ['steps', 'selectAmount', 'spendHopeAmount', 'tokenGain', 'choices', 'addDice', 'swapDuality', 'rerollDualityDie',
      'dualityDieBonus', 'advanceEffect', 'banishDifficulty', 'check', 'table'])
      if (input[field] !== undefined)
        reject(pointer(path, field), 'v1-ambiguous', `v1's host shows its ${field} lines on the sendRoll's card with the report; remove one of them`);
    let lines = '';
    if (input.report !== undefined) {
      const report = object(input.report, `${path}/report`, ['text', 'amount', 'dice', 'resource', 'per']);
      if (report.amount !== undefined || report.dice !== undefined || report.resource !== undefined)
        reject(`${path}/report`, 'v1-ambiguous', "v1's host shows the report on the sendRoll's card with an amount v2 cannot put there; remove the amount");
      lines = text(report.text, `${path}/report/text`, true).replaceAll('{amount}', '0');
    }
    rule.steps.push({ type: 'requestChatRoll', label, count: literal !== undefined ? Number(literal) : formula('max(0, actor.stats.proficiency)'),
      ...sides !== undefined && { sides: Number(sides) }, ...keep !== undefined && { keep: Number(keep) },
      ...consequence(evasion ? '+{result} Evasion against this attack.' : lines, `${path}/report/text`), action });
    return {};
  }

  private sendRoll(value: unknown, path: string): Extract<Step, { type: 'requestChatRoll' }> {
    const input = object(value, path, ['dice', 'base', 'label']);
    const label = text(input.label, `${path}/label`);
    const dice = text(input.dice, `${path}/dice`);
    const match = /^(?:(\d+)|@([A-Za-z_]+?))(?:d(\d+)(?:kh(\d+))?)?$/.exec(dice);
    if (!match) reject(`${path}/dice`, 'v1-dice', 'Supported sendRoll dice are <count>[d<sides>[kh<keep>]] where the count is a whole number or one of @tier, @spellcast, @total_proficiency, @armor_available, @armor_score or a trait name');
    const [, literal, token, sides, keep] = match;
    let count: NumberValue;
    let spellcast = false;
    if (literal !== undefined) count = Number(literal);
    else {
      const trait = TRAITS.find(name => name.toLowerCase() === token.toLowerCase());
      const bare = ['tier', 'spellcast', 'total_proficiency', 'armor_available', 'armor_score'];
      if (trait && sides !== undefined) count = formula(`max(0, actor.stats.traits.${trait})`);
      else if (!bare.includes(token)) reject(`${path}/dice`, 'v1-dice', `v1 does not substitute "@${token}" in a sendRoll here; only ${bare.map(name => `@${name}`).join(', ')} and, before a die, a trait name`);
      else if (token.startsWith('armor_') && sides !== undefined) reject(`${path}/dice`, 'v1-dice', `v1 does not substitute "@${token}" directly before a die`);
      else {
        spellcast = token === 'spellcast';
        count = formula(token === 'tier' ? 'actor.tier' : token === 'spellcast' ? 'max(0, actor.base.spellcast)'
          : token === 'total_proficiency' ? 'max(1, actor.stats.proficiency)' : token === 'armor_available' ? 'max(0, actor.tracks.armor.available)'
          : 'max(0, actor.stats.armorScore)');
      }
    }
    if (sides !== undefined && (Number(sides) < 2 || Number(sides) > 1000)) reject(`${path}/dice`, 'v1-dice', 'Dice require 2-1000 sides');
    if (keep !== undefined && (Number(keep) < 1 || Number(keep) > 1000)) reject(`${path}/dice`, 'v1-dice', 'Kept dice must be from 1 to 1000');
    if (typeof count === 'number' && count > 1000) reject(`${path}/dice`, 'v1-dice', 'Dice require 0-1000 dice');
    const step: Extract<Step, { type: 'requestChatRoll' }> = { type: 'requestChatRoll', label, count,
      ...sides !== undefined && { sides: Number(sides) }, ...keep !== undefined && { keep: Number(keep) } };
    if (input.base !== undefined) {
      oneOf(input.base, ['evasion'], `${path}/base`);
      step.base = { label: 'Evasion', value: formula('actor.stats.evasion') };
    }
    if (spellcast) { step.minimumCount = 1; step.unavailable = 'Requires a positive Spellcast trait to roll dice'; }
    return step;
  }

  private sheetCondition(value: unknown, path: string): string[] {
    const input = object(value, path, ['markedHp', 'feature', 'unmarkedHp', 'stressFull']);
    const conditions: string[] = [];
    if (input.markedHp !== undefined)
      conditions.push(`actor.tracks.hp.marked >= ${numeric(input.markedHp, `${path}/markedHp`)}`);
    if (input.feature !== undefined)
      conditions.push(`hasFeature(${JSON.stringify(text(input.feature, `${path}/feature`))})`);
    if (input.unmarkedHp !== undefined) {
      const range = object(input.unmarkedHp, `${path}/unmarkedHp`, ['min', 'max']);
      if (range.min === undefined || range.max === undefined)
        reject(`${path}/unmarkedHp`, 'v1-shape', 'v1 unmarkedHp requires both min and max; a single bound never matches');
      const min = numeric(range.min, `${path}/unmarkedHp/min`);
      const max = numeric(range.max, `${path}/unmarkedHp/max`);
      if (min > max) reject(`${path}/unmarkedHp/max`, 'v1-bounds', 'Maximum cannot be below minimum');
      const unmarked = '(actor.tracks.hp.max - actor.tracks.hp.marked)';
      conditions.push(`${unmarked} >= ${min}`, `${unmarked} <= ${max}`);
    }
    if (input.stressFull !== undefined && flag(input.stressFull, `${path}/stressFull`))
      conditions.push('actor.tracks.stress.max > 0 && actor.tracks.stress.marked >= actor.tracks.stress.max');
    return conditions;
  }

  /** Producer-supplied weapon, damage-source and casting-card identity gates (`event.roll`); ranges match case-insensitively. */
  private weaponGates(input: LegacyObject, path: string, kind: 'option' | 'trigger', gates: string[]): void {
    const literal = (value: unknown, at: string) => JSON.stringify(text(value, at));
    const range = (value: unknown, at: string) => `lower(event.roll.weaponRange) == ${JSON.stringify(text(value, at).toLowerCase())}`;
    // v1 options read the selected weapon (companion included); triggers accept a companion weapon only for weaponRange.
    if (input.weaponRange !== undefined) gates.push(`event.roll.weapon && ${range(input.weaponRange, `${path}/weaponRange`)}`);
    if (input.weaponRanges !== undefined) {
      const ranges = array(input.weaponRanges, `${path}/weaponRanges`);
      if (!ranges.length) reject(`${path}/weaponRanges`, 'v1-shape', 'weaponRanges needs at least one range; an empty list never matches');
      const any = ranges.map((value, i) => range(value, `${path}/weaponRanges/${i}`)).join(' || ');
      gates.push(kind === 'option' ? `event.roll.weapon && !contains(event.roll.tags, "spelldamage") && (${any})`
        : `event.roll.ownWeapon && (${any})`);
    }
    if (kind === 'option' && input.weaponName !== undefined)
      gates.push(`event.roll.ownWeapon && event.roll.weaponName == ${literal(input.weaponName, `${path}/weaponName`)}`);
    if (kind === 'trigger' && input.weapon !== undefined)
      gates.push(`event.roll.weaponName == ${literal(input.weapon, `${path}/weapon`)}`);
    if (kind === 'trigger' && input.damageSource !== undefined)
      gates.push(`event.roll.kind == "damage" && event.roll.damageSource == ${literal(input.damageSource, `${path}/damageSource`)}`);
    if (kind === 'trigger' && input.spellDomain !== undefined)
      gates.push(`event.roll.spellDomain == ${literal(input.spellDomain, `${path}/spellDomain`)}`);
  }

  /** A post-roll `addDice`: literal dice or a literal integer added to the roll in chat. */
  private addDice(value: unknown, path: string): Step {
    const addDice = text(value, path);
    if (/d/i.test(addDice)) return { type: 'rollModifier', dice: this.dice(addDice, path) };
    if (/^[+-]?\d+$/.test(addDice)) return { type: 'rollModifier', value: Number(addDice) };
    reject(path, 'v1-unsupported', 'Post-roll bonuses require literal dice or a literal integer in this conversion subset');
  }

  /**
   * Per-roll claims of a roll trigger (G2b), as v1 records them in the roll's `featureUses`: once per roll unless `repeatable`,
   * `exclusiveRollGroup` as a claim group of the source, and the once-per-effect claim (`<actor>:effectBonus:<effect>`) of a
   * `dualityDieBonus` that also ends its effect as a claim group of the whole character, named after the effect.
   */
  private triggerClaims(input: LegacyObject, path: string, trigger: Trigger): void {
    if (trigger.type !== 'roll') return;
    if (input.repeatable !== undefined && flag(input.repeatable, `${path}/repeatable`)) trigger.repeatable = true;
    if (input.exclusiveRollGroup !== undefined) trigger.group = text(input.exclusiveRollGroup, `${path}/exclusiveRollGroup`);
    if (input.dualityDieBonus !== undefined && input.endEffect !== undefined) {
      if (trigger.group !== undefined)
        reject(`${path}/exclusiveRollGroup`, 'v1-ambiguous', 'v1 claims both the exclusive group and the ended effect on the roll; a v2 rule has one claim group, so remove one of them');
      trigger.group = text(input.endEffect, `${path}/endEffect`);
      trigger.groupScope = 'actor';
    }
  }

  /**
   * The interactions and paid effects of a roll trigger that v1's chat card asks for and its host applies (G2b): `choices` (one
   * benefit, whose `addDice` and `steps` replace the trigger's), `selectAmount` (added to the cost of its resource; `store`
   * refills a pool, `addToRoll` adds it to the roll), `tokenGain` and `spendHopeAmount`, each with v1's host report line, and
   * `endEffect`. `table`, `confirm` and `keepItem` are inert on a roll trigger in v1 (only sheet actions roll tables, confirm or
   * consume their item) and `actionRoll` only disables a Spellcast trigger without a Spellcast trait (`rollRowBlockers`).
   */
  private triggerInputs(input: LegacyObject, path: string, rule: Rule): {
    amount?: { resource: string; addToRoll: boolean };
    choices?: true;
    paid: Step[];
    effects: (actionSteps: Step[]) => Step[];
  } {
    if (input.table !== undefined) object(input.table, `${path}/table`, ['dice', 'outcomes']);
    if (input.keepItem !== undefined) flag(input.keepItem, `${path}/keepItem`);
    const paid: Step[] = [];
    const before: Step[] = [];
    let amount: { resource: string; addToRoll: boolean } | undefined;
    let healed: Step[] | undefined;
    if (input.selectAmount !== undefined) {
      const at = `${path}/selectAmount`;
      const selection = object(input.selectAmount, at, ['resource', 'label', 'min', 'store', 'base', 'addToRoll', 'heal']);
      const resource = text(selection.resource, `${at}/resource`);
      const min = selection.min === undefined ? 1 : numeric(selection.min, `${at}/min`);
      if (!Number.isInteger(min) || min < 0 || min > 1000) reject(`${at}/min`, 'v1-bounds', 'Amount minimum must be an integer from 0 to 1000');
      if (selection.heal !== undefined && flag(selection.heal, `${at}/heal`)) {
        // v1's host heals (clears) the chosen number of marked HP after the trigger's steps instead of charging it (task G2c, Siphon
        // Essence); its dialog has no maximum, v2's stops at 1000.
        if (resource !== 'hp') reject(`${at}/resource`, 'v1-ambiguous', "v1's host heals only marked Hit Points; use resource hp");
        for (const field of ['store', 'base', 'addToRoll'])
          if (selection[field] !== undefined) reject(`${at}/${field}`, 'v1-ambiguous', `v1 heals the amount and ignores ${field} beside heal; remove it`);
        rule.steps.push({ type: 'requestAmount', prompt: text(selection.label, `${at}/label`), min, max: 1000, as: 'amount' });
        paid.push({ type: 'report', ...this.selected('hp') });
        healed = [{ type: 'change', resource: { track: 'hp' }, operation: 'clear', amount: formula('results.amount') }];
      }
    }
    if (input.selectAmount !== undefined && !healed) {
      const at = `${path}/selectAmount`;
      const selection = object(input.selectAmount, at, ['resource', 'label', 'min', 'store', 'base', 'addToRoll', 'heal']);
      const resource = text(selection.resource, `${at}/resource`);
      const min = selection.min === undefined ? 1 : numeric(selection.min, `${at}/min`);
      const addToRoll = selection.addToRoll !== undefined && flag(selection.addToRoll, `${at}/addToRoll`);
      if (addToRoll && input.addDice !== undefined)
        reject(`${path}/addDice`, 'v1-ambiguous', 'v1 adds the selected amount to the roll instead of addDice; remove addDice');
      rule.steps.push({ type: 'requestAmount', prompt: text(selection.label, `${at}/label`), min,
        max: this.available(resource, `${at}/resource`), maxLimit: 1000, as: 'amount', unavailable: this.notEnough(resource) });
      paid.push({ type: 'report', ...this.selected(resource) });
      if (selection.store !== undefined) {
        const store = this.customResource(selection.store, `${at}/store`);
        const base = selection.base === undefined ? 0 : numeric(selection.base, `${at}/base`);
        if (!Number.isInteger(base) || base < 0 || base > 1000) reject(`${at}/base`, 'v1-bounds', 'The stored base must be a whole number from 0 to 1000');
        before.push({ type: 'change', resource: { resource: store }, operation: 'clear', amount: 'all' },
          { type: 'change', resource: { resource: store }, operation: 'gain', amount: base ? formula(`results.amount + ${base}`) : formula('results.amount') });
      } else if (selection.base !== undefined) reject(`${at}/base`, 'v1-ambiguous', 'v1 reads base only beside store; remove it');
      amount = { resource, addToRoll };
    }
    if (input.tokenGain !== undefined) {
      const at = `${path}/tokenGain`;
      const gain = object(input.tokenGain, at, ['resource', 'max']);
      const id = this.customResource(gain.resource, `${at}/resource`);
      const max = numeric(gain.max, `${at}/max`);
      if (!Number.isInteger(max) || max < 1 || max > 1000) reject(`${at}/max`, 'v1-bounds', 'The token maximum must be a whole number from 1 to 1000');
      const pool = `resources[${JSON.stringify(id)}]`;
      rule.steps.push({ type: 'requestAmount', prompt: 'HP marked by the target', min: 1, max, as: 'tokens' });
      // v1's host sets the pool to min(max, pool + amount) (lowering a pool above max) and reports the change against the
      // pool's total; the report names the pool by the label the v1 entry declares (v1's host wording: "Feed tokens").
      const label = (this.resourceLabels.get(id) ?? id).replace(/[{}]/g, '');
      const gainedNoun = countedNoun(singularLabel(label), label, `${pool} - results.tokensBefore`, 'noun');
      paid.push({ type: 'let', as: 'tokensBefore', value: formula(pool) },
        { type: 'change', resource: { resource: id }, operation: 'set', amount: formula(`min(${max}, ${pool} + results.tokens)`) },
        { type: 'report', text: `Gained {gained} ${gainedNoun.text} ({total}/${max}).`,
          values: { gained: formula(`${pool} - results.tokensBefore`), ...gainedNoun.values, total: formula(pool) } });
    }
    if (input.spendHopeAmount !== undefined && flag(input.spendHopeAmount, `${path}/spendHopeAmount`)) {
      rule.steps.push({ type: 'requestAmount', prompt: 'Hope to spend', min: 1, max: formula('actor.tracks.hope.current'), maxLimit: 1000,
        as: 'hopeAmount', unavailable: 'Not enough Hope', submit: 'Spend Hope' });
      paid.push({ type: 'spend', resource: { track: 'hope' }, amount: formula('results.hopeAmount') },
        { type: 'report', text: 'Spent {amount} Hope.', values: { amount: formula('results.hopeAmount') } });
    }
    let choices: { id: string; addDice?: Step; steps?: Step[] }[] | undefined;
    if (input.choices !== undefined) {
      const at = `${path}/choices`;
      const options: { id: string; label: string }[] = [];
      choices = array(input.choices, at).map((value, i) => {
        const choice = object(value, `${at}/${i}`, ['id', 'label', 'addDice', 'steps']);
        const id = identifier(choice.id, `${at}/${i}/id`);
        if (options.some(option => option.id === id)) reject(`${at}/${i}/id`, 'v1-ambiguous', `Duplicate choice ID "${id}"`);
        options.push({ id, label: text(choice.label, `${at}/${i}/label`) });
        return { id, ...choice.addDice !== undefined && { addDice: this.addDice(choice.addDice, `${at}/${i}/addDice`) },
          ...choice.steps !== undefined && { steps: this.steps(choice.steps, `${at}/${i}/steps`) } };
      });
      if (!options.length || options.length > 256) reject(at, 'v1-choice', 'Choices must offer 1-256 benefits');
      if (amount?.addToRoll) reject(`${path}/choices`, 'v1-ambiguous', 'v1 adds the selected amount to the roll and ignores the chosen addDice; remove one of them');
      // v1's chat card shows the benefits as radio buttons in a dialog titled with the trigger's label.
      rule.steps.push({ type: 'choose', prompt: text(input.label, `${path}/label`), options, min: 1, max: 1, as: 'choice' });
    }
    const trigger = input.addDice === undefined ? undefined : this.addDice(input.addDice, `${path}/addDice`);
    const ended = input.endEffect === undefined ? undefined : text(input.endEffect, `${path}/endEffect`);
    return {
      ...amount && { amount }, ...choices && { choices: true as const }, paid,
      effects: actionSteps => [
        // v1's host removes every effect of that name from the character, then applies the steps.
        ...ended === undefined ? [] : [{ type: 'removeEffect' as const, key: ended }],
        ...before,
        ...choices ? choices.map((choice): Step => ({ type: 'branch', condition: formula(`contains(results.choice, ${JSON.stringify(choice.id)})`),
          then: [...choice.addDice ?? trigger ? [choice.addDice ?? trigger!] : [], ...choice.steps ?? actionSteps] })) : actionSteps,
        ...healed ?? [],
      ],
    };
  }

  /**
   * v1 `giveFear` / `removeFear` of a roll trigger (task G3e): the host moves the GM's Fear by 1 together with the trigger's
   * other effects and refuses a removal while there is none ("There is no GM Fear to remove."). The Fear change is a
   * `changeFear` step, committed in the host batch with the rest of the run (the host checks its `before` value against the
   * campaign's Fear); the refusal is a `require` that fails the run before anything commits. v1's sheet actions read neither
   * field (their host path does, but no sheet action reaches it), so only triggers convert.
   */
  private triggerFear(input: LegacyObject, path: string, rule: Rule): void {
    const amount = (field: 'giveFear' | 'removeFear'): number => {
      if (input[field] === undefined) return 0;
      const value = numeric(input[field], `${path}/${field}`);
      if (value !== 0 && value !== 1) reject(`${path}/${field}`, 'v1-bounds', `${field} must be 0 or 1; the host refuses any other amount`);
      return value;
    };
    const give = amount('giveFear'), remove = amount('removeFear');
    if (give && remove)
      reject(`${path}/removeFear`, 'v1-ambiguous', 'v1 nets giveFear and removeFear; keep one of them');
    if (remove) rule.steps.push(
      { type: 'require', when: formula('gm.fear >= 1'), unavailable: 'There is no GM Fear to remove.' },
      { type: 'changeFear', operation: 'clear', amount: 1 });
    if (give) rule.steps.push({ type: 'changeFear', operation: 'gain', amount: 1 });
  }

  /**
   * v1 disables a roll trigger while its cost after `costConditions` cannot be paid (actionBlocker, with costBlocker's messages),
   * but its host pays the declared cost. Each conditioned resource becomes an availability check of the conditioned amount.
   */
  private triggerCostChecks(input: LegacyObject, path: string, costs: Map<string, NumberValue>): Step[] {
    const conditioned = new Map<string, string>();
    array(input.costConditions, `${path}/costConditions`).forEach((value, i) => {
      const at = `${path}/costConditions/${i}`;
      const condition = object(value, at, ['markedHp', 'feature', 'unmarkedHp', 'stressFull', 'cost']);
      const when = this.sheetCondition(Object.fromEntries(Object.entries(condition).filter(([key]) => key !== 'cost')), at)
        .map(part => `(${part})`).join(' && ') || 'true';
      for (const [key, value] of Object.entries(object(condition.cost, `${at}/cost`))) {
        const amount = this.amount(value, pointer(`${at}/cost`, key));
        if (typeof amount === 'number' && amount < 0) reject(`${at}/cost/${key}`, 'v1-cost', 'Costs cannot be negative');
        this.resource(key, pointer(`${at}/cost`, key));
        conditioned.set(key, `${when} ? (${expression(amount)}) : (${conditioned.get(key) ?? expression(costs.get(key) ?? 0)})`);
      }
    });
    return [...conditioned].map(([key, amount]): Step => {
      const ref = this.resource(key, pointer(`${path}/cost`, key));
      const [available, message] = 'track' in ref
        ? ref.track === 'hope' ? ['actor.tracks.hope.current', 'Not enough Hope']
          : [`actor.tracks.${ref.track}.max - actor.tracks.${ref.track}.marked`,
            notEnoughTrackText(ref.track)]
        : [`resources[${JSON.stringify(key)}]`, `Not enough ${this.resourceLabels.get(key) ?? key}`];
      return { type: 'require', when: formula(`(${amount}) <= ${available}`), unavailable: message };
    });
  }

  /**
   * Posted-roll changes of a roll trigger (G2a). v1's host swaps, rerolls or raises the Duality dice of the posted roll and
   * rejects a roll without them ("requires a Duality roll"), which v2 shows as a leading `require`; v1's chat card hides a
   * swap of matching dice. A `reroll` is not an edit: v1 pays on the host, then the roller's client posts the roll again
   * (`repeat`). `containsDie` and `weaponDamage` only select the rolls the trigger is offered on.
   */
  private postedRollChanges(input: LegacyObject, path: string, gates: string[]): { leading: Step[]; dice: Step[]; repeat?: Step } {
    const leading: Step[] = [];
    const dice: Step[] = [];
    let repeat: Step | undefined;
    const duality = (unavailable: string) => {
      if (!leading.length) leading.push({ type: 'require', when: formula('event.roll.hasDuality'), unavailable });
    };
    if (input.containsDie !== undefined) {
      const face = numeric(input.containsDie, `${path}/containsDie`);
      if (!Number.isInteger(face) || face < 1 || face > 1000) reject(`${path}/containsDie`, 'v1-bounds', 'containsDie must be a whole number from 1 to 1000');
      gates.push(`contains(event.roll.faces, ${face})`);
    }
    if (input.weaponDamage !== undefined && flag(input.weaponDamage, `${path}/weaponDamage`))
      gates.push('event.roll.kind == "damage" && event.roll.weapon && !contains(event.roll.tags, "spelldamage")');
    if (input.swapDuality !== undefined && flag(input.swapDuality, `${path}/swapDuality`)) {
      gates.push('event.roll.hasDuality && event.roll.hope != event.roll.fear');
      dice.push({ type: 'dualityDice', operation: 'swap' });
    }
    if (input.rerollDualityDie !== undefined) {
      duality('Choose a Hope or Fear die from a Duality roll.');
      dice.push({ type: 'dualityDice', operation: 'reroll', die: oneOf(input.rerollDualityDie, ['hope', 'fear'], `${path}/rerollDualityDie`) });
    }
    if (input.dualityDieBonus !== undefined) {
      const at = `${path}/dualityDieBonus`;
      const bonus = object(input.dualityDieBonus, at, ['die', 'value']);
      const value = numeric(bonus.value, `${at}/value`);
      if (!Number.isInteger(value) || value < 1 || value > 100) reject(`${at}/value`, 'v1-bounds', 'A Duality die bonus must be a whole number from 1 to 100');
      duality('This feature requires a Duality roll.');
      dice.push({ type: 'dualityDice', operation: 'bonus', die: oneOf(bonus.die, ['hope', 'fear'], `${at}/die`), value });
    }
    const advantage = input.advantage !== undefined && flag(input.advantage, `${path}/advantage`);
    const disadvantage = input.disadvantage !== undefined && flag(input.disadvantage, `${path}/disadvantage`);
    if (input.hostRollAction !== undefined && flag(input.hostRollAction, `${path}/hostRollAction`)) {
      // v1 `hostRollAction` on a reroll trigger (task G2c): the host rerolls the posted roll's Hope and Fear dice in place instead of
      // the chat card posting the roll again. v1's host did that for the card it named (Reassurance); the field now says it.
      if (input.reroll !== 'duality' || advantage || disadvantage)
        reject(`${path}/hostRollAction`, 'v1-ambiguous', 'v1 rerolls a posted roll on the host only for reroll "duality" without advantage or disadvantage');
      duality('This feature requires a Duality roll.');
      dice.push({ type: 'dualityDice', operation: 'reroll', die: 'duality' });
      return { leading, dice };
    }
    if (input.reroll !== undefined) {
      const die = oneOf(input.reroll, ['hope', 'fear', 'duality'], `${path}/reroll`);
      // v1's chat card rolls only the Hope die again for "hope"; any other value repeats the whole roll.
      if (die === 'fear') reject(`${path}/reroll`, 'v1-ambiguous', 'v1 repeats the whole roll for reroll "fear"; write "duality"');
      if (die === 'hope' && (advantage || disadvantage))
        reject(`${path}/${advantage ? 'advantage' : 'disadvantage'}`, 'v1-ambiguous', 'v1 rolls only a new Hope die and ignores this; remove it');
      if (advantage && disadvantage)
        reject(`${path}/disadvantage`, 'v1-ambiguous', 'v1 rerolls with advantage and ignores disadvantage beside it; remove one of them');
      duality('This feature requires a Duality roll.');
      repeat = { type: 'dualityDice', operation: 'repeat', die, ...advantage && { withAdvantage: true }, ...disadvantage && { withDisadvantage: true } };
    } else if (advantage || disadvantage)
      reject(`${path}/${advantage ? 'advantage' : 'disadvantage'}`, 'v1-ambiguous', 'v1 reads this only beside reroll "duality"; remove it');
    return { leading, dice, ...repeat && { repeat } };
  }

  /**
   * Task I4b: a pool ID that v1 writes as the "Dice resource" note of an option's contribution (`rollModifier.diceResource`). v1's
   * readers find the pool's dice by that note, so an option without dice marks nothing.
   */
  private diceResource(value: unknown, path: string, dice: boolean): string {
    const pool = identifier(value, path);
    if (!dice) reject(path, 'v1-ambiguous', 'v1 marks the dice of the option\'s contribution, and this option rolls none; remove diceResource');
    return pool;
  }

  /**
   * Task I4b: roll triggers that change picked dice of the posted roll, or a pool's dice showing 1.
   *
   * - v1 `damageDice` (`reroll` or `double`): the chat card opens a dialog of the roll's damage dice (positive, not Combo Strike
   *   dice; `damageDiceBelow` keeps only faces above 0 and below N and hides the trigger while none qualifies) before the host pays;
   *   the player picks any number to reroll or exactly one to double, and the host edits them. This becomes a leading `require`
   *   (v1's host refuses any roll but a damage roll), a `selectDice` step before the spends, and an `editDice` of the picked
   *   indexes after them. A selection with no die is not offered (`nodice`).
   * - v1 `rerollAnyDie` (beside `damageDice: reroll`): exactly one die of any roll, Hope, Fear, Combo and subtracted dice included,
   *   rerolled keeping the new face. A picked Hope or Fear die is rerolled by `dualityDice reroll`, any other die by an `anyPool`
   *   edit.
   * - v1 `rerollResourceDice`: on an attack or damage roll, v1's host rerolls every die of the pool's contributions showing 1
   *   (`WarriorAutomation.rerollOnes`); the chat card hides the trigger while none does. An `editDice` of the dice whose
   *   `resource` is the pool and whose face is 1, which is not offered while no die matches.
   */
  private triggerDice(input: LegacyObject, path: string, rule: Rule, gates: string[]): Step[] {
    const after: Step[] = [];
    const roll = formula('event.roll');
    if (input.rerollResourceDice !== undefined) {
      const pool = identifier(input.rerollResourceDice, `${path}/rerollResourceDice`);
      gates.push('contains(event.roll.tags, "attack") || contains(event.roll.tags, "damage")');
      after.push({ type: 'editDice', roll, operation: 'reroll', where: formula(`die.resource == ${JSON.stringify(pool)} && die.face == 1`) });
    }
    const anyDie = input.rerollAnyDie !== undefined && flag(input.rerollAnyDie, `${path}/rerollAnyDie`);
    if (input.damageDice === undefined) {
      for (const field of ['rerollAnyDie', 'damageDiceBelow'] as const)
        if (input[field] !== undefined) reject(`${path}/${field}`, 'v1-ambiguous', `v1 reads ${field} only beside damageDice; remove it`);
      return after;
    }
    if (input.rerollResourceDice !== undefined)
      reject(`${path}/damageDice`, 'v1-ambiguous', 'v1 edits the picked dice and then rerolls the pool\'s ones on the edited roll; use separate triggers');
    if (input.choices !== undefined)
      reject(`${path}/choices`, 'v1-ambiguous', 'v1\'s chat card shows the dice dialog and ignores choices beside damageDice; remove one of them');
    const operation = oneOf(input.damageDice, ['reroll', 'double'], `${path}/damageDice`);
    if (anyDie && operation !== 'reroll')
      reject(`${path}/rerollAnyDie`, 'v1-ambiguous', 'v1 rerolls the one die of rerollAnyDie only with damageDice "reroll"');
    let below: number | undefined;
    if (input.damageDiceBelow !== undefined) {
      below = numeric(input.damageDiceBelow, `${path}/damageDiceBelow`);
      if (!Number.isInteger(below) || below < 2 || below > 1000)
        reject(`${path}/damageDiceBelow`, 'v1-bounds', 'damageDiceBelow must be a whole number from 2 to 1000');
      if (anyDie) reject(`${path}/damageDiceBelow`, 'v1-ambiguous', 'v1 filters the luck charm\'s dice by damageDiceBelow inconsistently; remove one of them');
    }
    // v1's host refuses every roll but a damage roll ("Select dice from a damage roll."); the luck charm takes any roll.
    if (!anyDie) rule.steps.push({ type: 'require', when: formula('contains(event.roll.tags, "damage") && !event.roll.hasDuality'),
      unavailable: 'Select dice from a damage roll.' });
    // A die a feature maximized (task H1, pool `maximized`) has no rolled face: v1 never offers it, and no edit can change it.
    const where = formula(anyDie ? 'die.pool != "maximized"' : ['die.pool != "combo" && die.pool != "subtracted" && die.pool != "maximized"',
      ...below === undefined ? [] : [`die.face > 0 && die.face < ${below}`]].join(' && '));
    const single = anyDie || operation === 'double';
    rule.steps.push({ type: 'selectDice', roll,
      prompt: anyDie ? 'Select one die to reroll, keeping the new result.' : operation === 'reroll'
        ? `Select any number of ${below !== undefined ? `damage dice below ${below}` : 'damage dice'} to reroll. New results replace the selected dice, even if lower.`
        : 'Select one damage die to double its value.',
      where, min: 1, max: single ? 1 : 1000, as: 'dice' });
    const picked = formula('contains(results.dice, die.index)');
    if (!anyDie) {
      after.push({ type: 'editDice', roll, operation, where: picked });
      return after;
    }
    after.push({ type: 'forEach', collection: formula('event.roll.dice'), item: 'die', maxIterations: 1000, steps: [],
      collect: formula('contains(results.dice, locals.die.index) ? locals.die.pool : ""'), as: 'pickedPools' },
    { type: 'branch', condition: formula('contains(results.pickedPools, "hope")'),
      then: [{ type: 'dualityDice', operation: 'reroll', die: 'hope' }],
      else: [{ type: 'branch', condition: formula('contains(results.pickedPools, "fear")'),
        then: [{ type: 'dualityDice', operation: 'reroll', die: 'fear' }],
        else: [{ type: 'editDice', roll, operation: 'reroll', where: picked, anyPool: true }] }] });
    return after;
  }

  private triggerGates(input: LegacyObject, path: string, gates: string[]): void {
    const when = input.when === undefined ? 'always'
      : oneOf(input.when, ['always', 'fear', 'hope', 'hopeOrCritical', 'failure', 'success', 'hopeDie', 'dieMatches'], `${path}/when`);
    if (when !== 'always') gates.push('event.roll.kind != "damage"');
    if (when === 'fear' || when === 'hope') gates.push(`!event.roll.critical && event.roll.outcome == "${when}"`);
    if (when === 'hopeOrCritical') gates.push('(event.roll.critical || event.roll.outcome == "hope")');
    // "failure" is table-confirmed, including rolls with Hope, while the difficulty is unknown; a roll known to succeed (a critical
    // or a total at the known difficulty) never offers it. A failedOnly trigger's own gate below already says so.
    const failedOnly = input.failedOnly !== undefined && flag(input.failedOnly, `${path}/failedOnly`);
    if (when === 'failure' && !failedOnly) gates.push('!event.roll.critical && (!event.roll.successKnown || !event.roll.success)');
    if (when === 'success') {
      if (input.difficulty !== undefined)
        gates.push(`(event.roll.critical || event.roll.total >= ${numeric(input.difficulty, `${path}/difficulty`)})`);
      else gates.push('event.roll.successKnown && (event.roll.critical || event.roll.success)');
    } else if (input.difficulty !== undefined && input.failedOnly !== true)
      reject(`${path}/difficulty`, 'v1-ambiguous', 'difficulty is only read by when: success or failedOnly');
    if (when === 'hopeDie') gates.push(`event.roll.hope == ${numeric(input.die, `${path}/die`)}`);
    else if (input.die !== undefined) reject(`${path}/die`, 'v1-ambiguous', 'die requires when: hopeDie');
    if (when === 'dieMatches') {
      const id = this.customResource(input.matchResource, `${path}/matchResource`);
      const value = `resources[${JSON.stringify(id)}]`;
      gates.push(`${value} > 0 && (event.roll.hope == ${value} || event.roll.fear == ${value})`);
    } else if (input.matchResource !== undefined) reject(`${path}/matchResource`, 'v1-ambiguous', 'matchResource requires when: dieMatches');
    if (input.criticalOnly !== undefined && flag(input.criticalOnly, `${path}/criticalOnly`))
      gates.push('event.roll.hasDuality && event.roll.critical');
    if (input.successIfKnown !== undefined && flag(input.successIfKnown, `${path}/successIfKnown`))
      gates.push('!event.roll.successKnown || event.roll.critical || event.roll.success');
    // Task K7: v1's host reads a failed-only trigger's own difficulty when it has one (validateTrigger), else the roll's.
    if (failedOnly)
      gates.push(when !== 'success' && input.difficulty !== undefined
        ? `!event.roll.critical && event.roll.total < ${numeric(input.difficulty, `${path}/difficulty`)}`
        : '!event.roll.critical && (!event.roll.successKnown || !event.roll.success)');
    if (input.weaponAttack !== undefined && flag(input.weaponAttack, `${path}/weaponAttack`))
      gates.push('event.roll.weapon && contains(event.roll.tags, "attack")');
    if (input.excludeRolls !== undefined)
      array(input.excludeRolls, `${path}/excludeRolls`).forEach((target, i) =>
        gates.push(`!contains(event.roll.tags, ${JSON.stringify(text(target, `${path}/excludeRolls/${i}`))})`));
  }
}

/**
 * Task K2: v1 `witchGrant` kinds whose linked effect converts. v1's host (WitchEffects.synchronize, `linked`) gives every party
 * sheet, the caster's included, the kind's code-defined effect once per activation of the caster's grant effect, keeps the grant
 * effect for the kind's duration, ends a token-bound grant when the caster's fixed pool is empty, and drops every recipient's copy
 * when the grant effect ends. These are those code-defined effects, as v1 effect definitions, so they convert like any other.
 */
const LINKED_GRANTS: Readonly<Record<string, { duration: Effect['duration']; tokens?: string; effect: LegacyObject;
  /** Task Z1: who receives the effect (default `party`) and, for the holder of a transferable item, the item v1's host creates. */
  to?: 'party' | 'itemHolder'; item?: LinkedItem;
  /** Task Z1: the grant also lasts only while this holds (v1 removes a lifeblood grant when its caster has no marked HP). */
  while?: string;
  /** Task Z1: the caster's pools the linked effect spends (v1's `talisman-tokens` mirrors), by ID with their label. */
  sourcePools?: Readonly<Record<string, string>> }>> = {
  circle: { duration: 'rest', tokens: 'circle-of-power', effect: { name: 'Circle of Power benefits', kind: 'buff', until: 'rest',
    text: '+2 damage thresholds, +2 Evasion, and +2 attack rolls while within the Circle of Power. '
      + 'Remove these benefits manually when you leave the circle; a new activation grants them again.',
    modifiers: [{ stat: 'thresholds', value: 2 }, { stat: 'evasion', value: 2 }],
    rollOptions: [{ id: 'circle', label: 'Circle of Power', roll: 'attack', value: 2, defaultOn: true }] } },
  moonbeam: { duration: 'scene', effect: { name: 'Moonbeam benefits', kind: 'buff', until: 'scene',
    text: '+1 Spellcast while within the Close-range moonlight, and you can see through illusions. '
      + 'Remove these benefits manually when you leave the moonlight.',
    rollOptions: [{ id: 'moonbeam', label: 'Moonbeam', roll: 'spellcast', value: 1, defaultOn: true }] } },
  // Task Z1: the item-held grants (v1 `WitchEffects.item()`: talisman, lifeblood, runeWard) and Forest Sprites, whose effects spend
  // the caster's pool. Item names, images and notes are v1's (`WitchEffects.synchronize`).
  talisman: { duration: 'rest', tokens: 'enchanted-talisman', to: 'itemHolder', sourcePools: { 'enchanted-talisman': 'Talisman tokens' },
    item: { name: 'Enchanted Talisman', image: '/item-icons/lorc/gem-pendant.svg',
      note: 'Imbued with protective essence. The holder can spend tokens to reduce HP marked by one per token. Tokens are tracked on the creator. Expires when the creator rests or its tokens are depleted.' },
    effect: { name: 'Enchanted Talisman benefits', kind: 'buff', until: 'rest',
      text: 'Protective essence from the talisman\'s creator. Spend tokens from the creator\'s Enchanted Talisman pool to reduce HP marked by one per token. '
        + 'Expires when the creator rests or this pool is depleted.',
      mitigation: [{ id: 'protect', label: 'Enchanted Talisman', hp: -1, quantity: true, markedHpOnly: true,
        description: 'Spend this talisman\'s tokens to reduce HP marked by one per token.', cost: { 'enchanted-talisman': 1 }, when: { markingHp: true } }] } },
  lifeblood: { duration: 'manual', to: 'itemHolder', while: 'actor.tracks.hp.marked > 0',
    item: { name: 'Lifeblood Talisman', image: '/item-icons/lorc/gem-pendant.svg',
      note: 'Enchanted with the caster\'s life essence. When marking 2 or more HP, spend 1 Hope to mark 1 fewer. Disappears when the caster has no marked HP or casts this spell again.' },
    effect: { name: 'Lifeblood Talisman benefits', kind: 'buff', until: 'manual',
      text: 'When marking 2 or more HP, spend 1 Hope to mark 1 fewer. Ends when the caster has no marked HP or casts Lifeblood Talisman again.',
      mitigation: [{ id: 'protect', label: 'Lifeblood Talisman', hp: -1, markedHpOnly: true, when: { minMarkedHp: 2 }, cost: { hope: 1 } }] } },
  runeWard: { duration: 'manual', tokens: 'rune-ward', to: 'itemHolder', sourcePools: { 'rune-ward': 'Rune Ward tokens' },
    item: { name: 'Rune Ward', image: '/item-icons/lorc/rune-stone.svg',
      note: 'Spend 1 Hope to reduce incoming damage by 1d8. On an 8 the ward is destroyed after reducing damage. The caster can infuse it again after resting.' },
    effect: { name: 'Rune Ward benefits', kind: 'buff', until: 'manual',
      mitigation: [{ id: 'ward', label: 'Rune Ward', description: 'Spend 1 Hope to reduce damage by 1d8. On an 8 destroy the ward after the reduction.',
        destroyResourceOnMax: 'rune-ward', reportRoll: true, cost: { hope: 1 }, roll: { sides: 8 } }] } },
  sprites: { duration: 'manual', tokens: 'sprites', sourcePools: { sprites: 'Forest Sprites tokens' },
    effect: { name: 'Forest Sprites benefits', kind: 'buff', until: 'manual',
      text: 'Use within Melee range of a sprite. Each benefit consumes one sprite shared by the party.',
      rollOptions: [{ id: 'sprite-attack', label: 'Forest Sprite nearby', roll: 'attack', value: 3, cost: { sprites: 1 } }],
      mitigation: [{ id: 'sprite-armor', label: 'Forest Sprite: additional Armor Slot', armorSlots: 1, when: { armor: true }, cost: { sprites: 1 } }] } },
};

/** The v1 `witchGrant` kinds (engine.ts `EffectDef.witchGrant`). */
const WITCH_GRANTS = ['circle', 'moonbeam', 'talisman', 'lifeblood', 'runeWard', 'sprites'] as const;

/** Task K2: v1 `witchGrant` on an effect becomes the effect's linked grant (`Effect.linked`), see {@link LINKED_GRANTS}. */
function linkedGrant(input: LegacyObject, path: string): { duration: Effect['duration']; link: NonNullable<Effect['linked']>;
  tokens?: string; while?: string } {
  const at = `${path}/witchGrant`;
  const kind = oneOf(input.witchGrant, WITCH_GRANTS, at);
  const grant = LINKED_GRANTS[kind];
  // v1 ends a token-bound grant when the kind's own pool is empty, whichever pool the definition names (task Z1: also when it
  // names none; the grant then binds the kind's pool itself).
  if (grant.tokens !== undefined && input.tokenResource !== undefined && input.tokenResource !== grant.tokens)
    reject(at, 'v1-ambiguous', `v1 ends a "${kind}" grant when the pool "${grant.tokens}" is empty; set tokenResource to "${grant.tokens}"`);
  if (grant.tokens === undefined && input.tokenResource !== undefined)
    reject(`${path}/tokenResource`, 'v1-ambiguous', `v1 keeps a "${kind}" grant whatever its tokens; remove tokenResource`);
  const effect = convertV1Effect(structuredClone(grant.effect), false, at, grant.sourcePools);
  return { duration: grant.duration, ...grant.tokens !== undefined && { tokens: grant.tokens }, ...grant.while && { while: grant.while },
    link: { to: grant.to ?? 'party', ...grant.item && { item: { ...grant.item } }, effect } };
}

/**
 * Converts one v1 effect definition the way an action converts its `effect` step; `hostRun` selects the host stacking rules.
 * Task Z1: `sourcePools` are pools of the character that applied the effect, which it spends (see `bindPool {actor: "source"}`).
 */
export function convertV1Effect(value: unknown, hostRun: boolean, path = '/effect', sourcePools?: Readonly<Record<string, string>>): Effect {
  const converter = new SourceConverter();
  (converter as unknown as { hostRun: boolean }).hostRun = hostRun;
  if (sourcePools) (converter as unknown as { linkedSourcePools: Readonly<Record<string, string>> }).linkedSourcePools = sourcePools;
  const effect = (converter as unknown as { effect(value: unknown, path: string): Effect }).effect(value, path);
  // Task TX3a: with every required text of its rules.
  fillEffectTexts(effect);
  return effect;
}

/** A stored v2 DM-managed effect instance (task K6): the effect without `duration`, plus the host-stamped `id`, `until` and `dmManaged`. */
export type DmEffectInstance = Omit<Effect, 'duration'> & { id: string; until: Effect['duration']; dmManaged: true };

/** The number state of a DM effect's remaining uses (task K6). */
export const DM_USES_STATE = 'dmUses';
/** The after-roll rule that spends a DM effect's use on a matching roll (task K6). */
export const DM_USE_ON_ROLL_RULE = 'dm-use-on-roll';

/**
 * Task K6 (`dm-custom-effect`): converts a stored v1 DM-managed effect instance, as `DmCustomEffects.v1Shape` builds it, to the
 * v2 instance `DmCustomEffects.create` builds. The effect's own fields convert as any effect's. The DM fields map to existing
 * primitives:
 * - `dmManaged` stays the host-stamped protection marker on the instance: the runtime reads it as a protected effect (never
 *   replaced or removed by a rule, ignored by `hasEffect(key, false)`), the host batch refuses to remove or replace it, and the
 *   host refuses a sheet save that changes it (DmEffectProtection), as in v1.
 * - `dmUsesRemaining`/`dmUsesMax` become the effect's number state `dmUses` (initial the remaining uses, maximum the total)
 *   and `while: state.dmUses > 0`; the host's effect lifecycle removes the effect when its last use is spent, as v1's
 *   `DmCustomEffects.consume` did.
 * - Without `dmConsumeOnRoll`, each roll option (one per roll: they share the effect's selection group) and action of the effect
 *   requires a use and spends it (`setState`), as v1's host consumed one on each selected roll or action.
 * - `dmConsumeOnRoll: <tag>` becomes an automatic after-roll rule of the effect that spends a use on the holder's own roll with
 *   that tag, with v1's matching (a Duality roll for action tags, a non-Duality damage roll for damage tags), silently.
 */
export function convertV1DmEffect(value: unknown, path = '/effect'): DmEffectInstance {
  try {
    const input = object(value, path);
    const { id, dmManaged, dmUsesRemaining, dmUsesMax, dmConsumeOnRoll, ...definition } = input;
    if (dmManaged !== true) reject(`${path}/dmManaged`, 'v1-shape', 'Expected a DM-managed effect instance (dmManaged: true)');
    // Task L3: a mitigation preset converts as any effect's mitigation (its own damage.before rules, L2c); the host's
    // DmCustomEffects.toV2 emits the same rules. A preset spends no DM use (v1's damage resolution never spent one). Only the
    // shape DmCustomEffects.v1Shape writes converts (its storedV1Blocker): passive, an optional damage type and one damage rule.
    if (definition.mitigation !== undefined) array(definition.mitigation, `${path}/mitigation`).forEach((preset, i) => {
      const at = `${path}/mitigation/${i}`;
      const option = object(preset, at, ['id', 'label', 'passive', 'when', 'halve', 'double', 'negate', 'reduce', 'severity']);
      const modes = ['halve', 'double', 'negate', 'reduce', 'severity'].filter(mode => option[mode] !== undefined);
      const when = option.when === undefined ? undefined : object(option.when, `${at}/when`, ['type']);
      const amount = (mode: string) => Number.isInteger(option[mode]) && (option[mode] as number) >= 1 && (option[mode] as number) <= 100;
      if (option.passive !== true || modes.length !== 1 || (when !== undefined && !['physical', 'magic'].includes(when.type as string))
          || (['halve', 'double', 'negate'].includes(modes[0]) ? option[modes[0]] !== true : !amount(modes[0])))
        reject(at, 'v1-ambiguous', 'A DM mitigation preset is passive, with an optional damage type and exactly one damage rule (DmCustomEffects.createV1)');
    });
    const instanceId = identifier(id, `${path}/id`);
    const { duration, ...effect } = convertV1Effect(definition, false, path);
    effect.stacking = 'stack';
    const whole = (field: string, entry: unknown, min: number): number => {
      const amount = numeric(entry, `${path}/${field}`);
      if (!Number.isInteger(amount) || amount < min || amount > 100)
        reject(`${path}/${field}`, 'v1-bounds', `${field} must be a whole number from ${min} to 100`);
      return amount;
    };
    if (dmUsesRemaining === undefined) {
      const stray = dmUsesMax !== undefined ? 'dmUsesMax' : dmConsumeOnRoll !== undefined ? 'dmConsumeOnRoll' : undefined;
      if (stray) reject(`${path}/${stray}`, 'v1-ambiguous', `v1 reads ${stray} only beside dmUsesRemaining; remove it`);
      return { ...effect, id: instanceId, until: duration, dmManaged: true };
    }
    const remaining = whole('dmUsesRemaining', dmUsesRemaining, 1);
    const max = dmUsesMax === undefined ? remaining : whole('dmUsesMax', dmUsesMax, remaining);
    const automation = effect.automation ?? { rules: [] };
    const spend: Step = { type: 'setState', state: DM_USES_STATE, value: formula(`state.${DM_USES_STATE} - 1`) };
    if (dmConsumeOnRoll === undefined) {
      const options = automation.rules.filter(rule => rule.trigger.type === 'roll' && rule.trigger.activation === 'optional');
      const groups = new Set(options.map(rule => rule.presentation?.selectionGroup));
      if (options.length > 1 && (groups.size > 1 || groups.has(undefined)))
        reject(`${path}/rollOptions`, 'v1-ambiguous', 'v1 spends one use per roll however many options of the effect it selects; give the options one exclusive group');
      for (const rule of automation.rules) {
        if (!(rule.trigger.type === 'action' || options.includes(rule))) continue;
        rule.steps.unshift({ type: 'require', when: formula(`state.${DM_USES_STATE} > 0`), unavailable: 'This effect has no uses remaining.' });
        rule.steps.push(structuredClone(spend));
      }
    } else {
      const tag = oneOf(dmConsumeOnRoll, DM_ROLLS, `${path}/dmConsumeOnRoll`);
      const tagged = (name: string) => `contains(event.roll.tags, ${JSON.stringify(name)})`;
      const matches = (DAMAGE_TAGS as readonly string[]).includes(tag)
        ? `!event.roll.hasDuality && ${tagged('damage')}${tag === 'damage' ? '' : ` && ${tagged(tag)}`}`
        : `event.roll.hasDuality && ${tagged(tag)}`;
      automation.rules.push({ id: DM_USE_ON_ROLL_RULE, description: `Expires after ${tag.replace('trait:', '')} rolls`,
        trigger: { type: 'roll', phase: 'after', on: 'any', activation: 'automatic' },
        condition: formula(`state.${DM_USES_STATE} > 0 && ${matches}`), presentation: { noReport: true }, steps: [spend] });
    }
    automation.rules.unshift({ id: 'dm-uses', trigger: { type: 'passive' },
      steps: [{ type: 'state', id: DM_USES_STATE, valueType: 'number', initial: remaining, max }] });
    effect.automation = automation;
    // Task TX3a: the use-on-roll rule's required texts, as for every rule of the effect (DmCustomEffects.toV2 writes the same).
    fillEffectTexts(effect);
    const uses = `state.${DM_USES_STATE} > 0`;
    const current = effect.while;
    effect.while = current === undefined ? formula(uses)
      : formula(`(${typeof current === 'object' ? current.expr : String(current)}) && ${uses}`);
    return { ...effect, id: instanceId, until: duration, dmManaged: true };
  } catch (error) {
    if (!(error instanceof CatalogValidationError)) throw error;
    throw new CatalogValidationError(error.diagnostics, value);
  }
}

/** A permanent slot grant's reversal record on a permanent effect instance (task I5, `grant.record`). */
export interface PermanentGrant { stat: 'hp' | 'stress'; slots: number; total: number }

/** A stored v2 permanent effect instance (task I5): the effect without `duration`, plus `id`, `until` and its grant records. */
export type PermanentEffectInstance = Omit<Effect, 'duration'> & { id: string; until: 'permanent'; source?: string;
  permanentGrants: PermanentGrant[];
  /**
   * The v1 Vitality marker, kept on a converted Vitality effect: the sheet's `vitalityBenefits` stays, and every `migrateVitality`
   * (browser load and render, host save) recognizes the effect by it and does not create a second one.
   */
  vitality?: true };

/**
 * Task I5: converts the stored v1 Vitality effect (`vitality: true`, written by v1's host card action or `migrateVitality`) to the
 * v2 permanent effect instance a recorded permanent grant leaves. The effect's own fields convert as any effect's (its +2
 * threshold modifier becomes a passive `modify`); `manualChanges` (the HP/Stress slots v1 already added to the tracks) and
 * `vitalityTotalChanges` (how much the tracks' totals rose) become its `permanentGrants`, and `until: "permanent"` makes it
 * removable only in sheet edit mode, which reverses them exactly as v1's `removeVitality` does (permanent-effect.ts).
 */
export function convertV1VitalityEffect(value: unknown, path = '/effect'): PermanentEffectInstance {
  try {
    const input = object(value, path, ['id', 'name', 'kind', 'until', 'source', 'text', 'modifiers', 'vitality', 'manualChanges',
      'vitalityTotalChanges']);
    if (input.vitality !== true) reject(`${path}/vitality`, 'v1-shape', 'Expected the Vitality effect instance (vitality: true)');
    if (input.until !== undefined && input.until !== 'manual')
      reject(`${path}/until`, 'v1-ambiguous', 'v1 keeps the Vitality effect until it is removed in edit mode; its until must be manual');
    const instanceId = identifier(input.id, `${path}/id`);
    const changes = input.manualChanges === undefined ? {} : object(input.manualChanges, `${path}/manualChanges`, ['hp', 'stress']);
    const totals = input.vitalityTotalChanges === undefined ? {}
      : object(input.vitalityTotalChanges, `${path}/vitalityTotalChanges`, ['hp', 'stress']);
    const whole = (field: string, entry: unknown, min: number): number => {
      const amount = numeric(entry, `${path}/${field}`);
      if (!Number.isInteger(amount) || amount < min || amount > 100)
        reject(`${path}/${field}`, 'v1-bounds', `${field} must be a whole number from ${min} to 100`);
      return amount;
    };
    const permanentGrants: PermanentGrant[] = [];
    for (const stat of ['hp', 'stress'] as const) {
      if (changes[stat] === undefined) {
        if (totals[stat] !== undefined)
          reject(`${path}/vitalityTotalChanges/${stat}`, 'v1-ambiguous', `v1 lowers the ${stat} total only with the slots it granted; remove it`);
        continue;
      }
      const slots = whole(`manualChanges/${stat}`, changes[stat], 1);
      const total = totals[stat] === undefined ? 0 : whole(`vitalityTotalChanges/${stat}`, totals[stat], 0);
      if (total > slots) reject(`${path}/vitalityTotalChanges/${stat}`, 'v1-bounds', `The ${stat} total rose by more than the slots granted`);
      permanentGrants.push({ stat, slots, total });
    }
    const definition = { name: input.name, kind: input.kind, ...input.text !== undefined && { text: input.text },
      ...input.modifiers !== undefined && { modifiers: input.modifiers } };
    const { duration: _manual, ...effect } = convertV1Effect(definition, false, path);
    // The marker stays so that v1's `migrateVitality` (which re-creates a Vitality effect for a sheet with `vitalityBenefits` and
    // none marked) and the host's Vitality save checks keep recognizing it.
    return { ...effect, stacking: 'stack', id: instanceId, until: 'permanent',
      ...typeof input.source === 'string' && { source: input.source }, permanentGrants, vitality: true };
  } catch (error) {
    if (!(error instanceof CatalogValidationError)) throw error;
    throw new CatalogValidationError(error.diagnostics, value);
  }
}

/** Task K1: what the host builds a help effect from (`HelpAllyRules.v2Effect`). */
export interface HelpAllyGrant {
  /** The effect instance ID (the host's `help-<uuid>`), which is also its key. */
  id: string;
  helper: { id: string; name: string };
  die: HelpDie;
  spellcastOnly?: boolean;
  /** The helper's Experiences the ally may add for 1 Hope (v1 `helpAllyExperience`), in sheet order. */
  experiences?: readonly { name: string; mod: number }[];
}

/** A stored v2 help effect (task K1): the effect without `duration`, plus the instance data the host stores. */
export type HelpEffectInstance = Omit<Effect, 'duration'> & { id: string; until: 'manual'; source: string; sourceActorId: string;
  params: Record<string, never> };

/** The ally's help option of a help effect (task K1), whose `presentation.optionId` is v1's option ID. */
export const HELP_OPTION = 'help';
/**
 * The source of a v1 help effect, as v1's host stored it (v1 data, read by `convertV1HelpEffect`; task TX2c: the v2 effect's source is
 * the shared help.source text).
 */
export const HELP_SOURCE = 'Help an Ally';

const signedNumber = (value: number) => (value < 0 ? `${value}` : `+${value}`);

/**
 * Task K1 (`host-roll-modifier`): the one-use help effect the host gives an ally (`HelpAllyRules.v2Effect` builds the same JSON):
 * one optional before-roll rule, on by default, on the ally's next action roll (a Spellcast action roll when `spellcastOnly`; never
 * a reaction or damage roll, as v1's `excludeRolls`). It adds the helper's die (`dualityDice helperDie`: the roll counts as
 * advantage and only the highest advantage die counts) and removes the effect once the roll was sent (it commits with the roll's
 * other options), as v1's host consumed it. A helper with `helpExperiences` adds an inline choice of their Experiences: the chosen
 * one costs the ally 1 Hope and adds its modifier, as v1's exclusive "Tactician" options did (one at most, only with the help).
 */
export function helpAllyEffect(grant: HelpAllyGrant): HelpEffectInstance {
  const target = grant.spellcastOnly ? 'spellcast' : 'action';
  const experiences = grant.experiences ?? [];
  const steps: Step[] = [];
  // Task TX2c: the help effect's texts are shared texts (help.*), as HelpAllyRules.v2Effect writes them on the host. v1's own
  // wording (`v1HelpEffect`, the shape `convertV1HelpEffect` reads) stays v1's stored data.
  const prompt = sharedText('help.experience.prompt');
  if (experiences.length) {
    steps.push({ type: 'choose', prompt, min: 1, max: 1, as: 'experience',
      options: [{ id: 'none', label: sharedText('help.experience.none') }, ...experiences.map((experience, i) =>
        ({ id: `experience-${i}`, label: sharedText('help.experience.option', { name: experience.name, amount: signedNumber(experience.mod) }) }))],
      inline: { default: 'none', ariaLabel: prompt } });
  }
  steps.push({ type: 'dualityDice', operation: 'helperDie', size: grant.die });
  if (experiences.length) {
    steps.push({ type: 'spend', resource: { track: 'hope' }, amount: formula('contains(results.experience, "none") ? 0 : 1') });
    experiences.forEach((experience, i) => steps.push({ type: 'branch', condition: formula(`contains(results.experience, "experience-${i}")`),
      then: [{ type: 'rollModifier', value: experience.mod }] }));
  }
  steps.push({ type: 'removeEffect', key: grant.id });
  const source = sharedText('help.source');
  const name = sharedText('help.effect.name', { actor: grant.helper.name });
  return {
    id: grant.id, key: grant.id, name, kind: 'buff', stacking: 'stack', until: 'manual',
    source, sourceActorId: grant.helper.id, params: {},
    // v1's wording, a Spellcast-only help included.
    text: sharedText('help.effect.text', { die: grant.die }),
    automation: { rules: [{ id: HELP_OPTION, label: source,
      description: sharedText('help.effect.description', { die: grant.die }),
      trigger: { type: 'roll', phase: 'before', on: target, activation: 'optional', defaultOn: true },
      condition: formula('!contains(event.roll.tags, "reaction") && !contains(event.roll.tags, "damage")'),
      presentation: { mergeRollModifier: true, optionId: HELP_OPTION }, steps,
      // Task TX3a: the row shows the effect's name and "Help an Ally"; a chosen Experience's modifier is labelled by both.
      texts: { name: literalText(name), option: literalText(source),
        ...experiences.length && { applied: literalText(sharedText('help.appliedLabel', { name, source })) } } }] },
  };
}

/**
 * Task K1: converts a stored v1 help effect, exactly as v1's host built it (`HelpAllyRules.effect`), to the v2 help effect the host now
 * builds (`helpAllyEffect`): `helpAlly {die, spellcastOnly}` and the `help` option's `helpAllyDie` give the die and the roll, the
 * `experience-<i>` options the helper's Experiences. Its instance data stays (`id`, `sourceActorId`). Any other shape rejects, and the
 * instance stays v1 (v1's roll path keeps serving it).
 */
export function convertV1HelpEffect(value: unknown, path = '/effect'): HelpEffectInstance {
  try {
    const input = object(value, path, ['id', 'name', 'kind', 'until', 'source', 'sourceActorId', 'text', 'helpAlly', 'rollOptions']);
    const id = text(input.id, `${path}/id`);
    if (id.length > 128) reject(`${path}/id`, 'v1-bounds', 'A help effect ID has at most 128 characters');
    const help = object(input.helpAlly, `${path}/helpAlly`, ['die', 'spellcastOnly']);
    const die = helpDie(help.die, `${path}/helpAlly/die`);
    const spellcastOnly = help.spellcastOnly !== undefined && flag(help.spellcastOnly, `${path}/helpAlly/spellcastOnly`);
    const name = text(input.name, `${path}/name`);
    if (!name.startsWith('Help from ')) reject(`${path}/name`, 'v1-shape', 'Expected the host-built help effect ("Help from <helper>")');
    const helper = { id: text(input.sourceActorId, `${path}/sourceActorId`), name: name.slice('Help from '.length) };
    const options = array(input.rollOptions, `${path}/rollOptions`);
    const experiences = options.slice(1).map((option, i) => {
      const at = `${path}/rollOptions/${i + 1}`;
      const entry = object(option, at, ['id', 'label', 'roll', 'value', 'hostOwned', 'exclusive', 'cost', 'excludeRolls']);
      const label = text(entry.label, `${at}/label`);
      if (entry.id !== `experience-${i}` || !label.startsWith('Tactician: '))
        reject(at, 'v1-shape', 'Expected a helper Experience option as the host builds it');
      const mod = numeric(entry.value, `${at}/value`);
      if (!Number.isInteger(mod)) reject(`${at}/value`, 'v1-bounds', 'An Experience modifier is a whole number');
      return { name: label.slice('Tactician: '.length), mod };
    });
    const expected = helpAllyEffect({ id, helper, die, spellcastOnly, experiences });
    // Only the host's own shape converts: rebuilding it with v1's builder must give the stored instance back.
    const rebuilt = v1HelpEffect({ id, helper, die, spellcastOnly, experiences });
    if (JSON.stringify(sorted(rebuilt)) !== JSON.stringify(sorted(input)))
      reject(path, 'v1-shape', 'The help effect differs from the one v1\x27s host builds; it stays v1');
    return expected;
  } catch (error) {
    if (!(error instanceof CatalogValidationError)) throw error;
    throw new CatalogValidationError(error.diagnostics, value);
  }
}

const sorted = (value: unknown): unknown => Array.isArray(value) ? value.map(sorted)
  : isObject(value) ? Object.fromEntries(Object.keys(value).sort().map(key => [key, sorted(value[key])])) : value;

/** v1's help effect (`HelpAllyRules.effect`), for the shape check of `convertV1HelpEffect` and the parity tests. */
export function v1HelpEffect(grant: HelpAllyGrant): LegacyObject {
  const target = grant.spellcastOnly ? 'spellcast' : 'action';
  return {
    id: grant.id, name: `Help from ${grant.helper.name}`, kind: 'buff', until: 'manual', source: HELP_SOURCE, sourceActorId: grant.helper.id,
    text: `d${grant.die} advantage on your next action roll, determined by the helper's features. Only the highest advantage die counts.`,
    helpAlly: { die: grant.die, ...grant.spellcastOnly && { spellcastOnly: true } },
    rollOptions: [
      { id: 'help', label: HELP_SOURCE, roll: target, advantage: 'advantage', helpAllyDie: grant.die, defaultOn: true, hostOwned: true,
        description: `Fixed d${grant.die} helper die; only the highest advantage result is added. Consumed by this action.`, excludeRolls: ['reaction', 'damage'] },
      ...(grant.experiences ?? []).map((experience, i) => ({ id: `experience-${i}`, label: `Tactician: ${experience.name}`, roll: target,
        value: experience.mod, hostOwned: true, exclusive: 'tactician-experience', cost: { hope: 1 }, excludeRolls: ['reaction', 'damage'] })),
    ],
  };
}

/** Task Z3: a v1 dice pool (`Automation.dicePool`): the pool's ID and label, the kept dice count, the die size and the extra dice. */
interface DicePoolSpec { id: string; label: string; count: NumberValue; sides: number; extra: [string, number][] }

function dicePoolSpec(value: unknown, path: string, amount: (value: unknown, path: string) => NumberValue): DicePoolSpec {
  const input = object(value, path, ['id', 'label', 'count', 'sides', 'extraByFeature']);
  const sides = numeric(input.sides, `${path}/sides`);
  if (!Number.isInteger(sides) || sides < 2 || sides > 1000) reject(`${path}/sides`, 'v1-bounds', 'A pool die has 2 to 1000 sides');
  const label = text(input.label, `${path}/label`);
  if (label.length > 200) reject(`${path}/label`, 'v1-bounds', 'A dice pool label has at most 200 characters');
  const extra = input.extraByFeature === undefined ? [] : Object.entries(object(input.extraByFeature, `${path}/extraByFeature`)).map(([feature, dice]): [string, number] => {
    const count = numeric(dice, pointer(`${path}/extraByFeature`, feature));
    if (!Number.isInteger(count) || count < 1 || count > 100)
      reject(pointer(`${path}/extraByFeature`, feature), 'v1-bounds', 'Extra pool dice are a whole number from 1 to 100');
    return [text(feature, pointer(`${path}/extraByFeature`, feature)), count];
  });
  return { id: identifier(input.id, `${path}/id`), label, count: amount(input.count, `${path}/count`), sides, extra };
}

const expressionText = (value: NumberValue): string => typeof value === 'number' ? String(value) : `(${value.expr})`;
const literalText = (value: string) => value.replace(/[{}]/g, brace => brace + brace);

/**
 * Task Z3: v1 `rollDicePool` (engine.ts): rolls the pool's count (a whole number, at least 0) plus the extra dice of the features the
 * character has (only when the count is positive), keeps the highest `count` faces, ends the pool's earlier dice and gives one die
 * effect per kept face, highest first, as v1 adds them, then reports v1's two lines.
 */
function rollDicePoolSteps(pool: DicePoolSpec): Step[] {
  const extra = pool.extra.map(([feature, count]) => `(hasFeature(${JSON.stringify(feature)}) ? ${count} : 0)`).join(' + ') || '0';
  const label = literalText(pool.label);
  return [
    { type: 'let', as: 'poolCount', value: formula(`max(0, floor(${expressionText(pool.count)}))`) },
    { type: 'let', as: 'poolExtra', value: formula(extra) },
    { type: 'roll', dice: { count: formula('results.poolCount > 0 ? results.poolCount + results.poolExtra : 0'), sides: pool.sides }, as: 'poolRoll' },
    { type: 'let', as: 'poolKept', value: formula('highest(results.poolRoll.faces, results.poolCount)') },
    // v1 clears every die of the pool before it adds the new ones.
    { type: 'removeEffect', key: pool.label },
    { type: 'forEach', collection: formula('results.poolKept'), item: 'poolDie', index: 'poolIndex', maxIterations: 100,
      steps: [{ type: 'applyEffect', effect: { ...poolDieEffect(pool.label),
        bindings: { n: formula('locals.poolIndex + 1'), value: formula('locals.poolDie') } } }] },
    { type: 'branch', condition: formula('results.poolCount > 0'),
      then: [
        { type: 'branch', condition: formula('results.poolExtra != 0'),
          then: [{ type: 'report', text: `Rolled {rolled}d${pool.sides}, keep highest {count}: {faces}.`,
            values: { rolled: formula('results.poolCount + results.poolExtra'), count: formula('results.poolCount'), faces: formula('results.poolRoll.faces') } }],
          else: [{ type: 'report', text: `Rolled {rolled}d${pool.sides}: {faces}.`,
            values: { rolled: formula('results.poolCount'), faces: formula('results.poolRoll.faces') } }] },
        { type: 'report', text: `Available ${label}: {kept}.`, values: { kept: formula('results.poolKept') } }],
      else: [
        { type: 'report', text: `Rolled 0d${pool.sides}: no dice (Spellcast trait is 0 or lower).` },
        { type: 'report', text: `Available ${label}: none.` }] },
  ];
}

/**
 * Task Z3: the effect v1's `rollDicePool` gives each kept die (engine.ts), without its bindings: the die's position `n` (1 is the
 * highest) and its face `value`, which fill its name ("<pool> <n> (<value>)") and its rules' labels. Its rules are v1's: a roll
 * trigger any character's roll offers (add the face to the roll and end the die), a mitigation option (reduce the damage by the
 * face and end the die), and the pool display's per-die controls (spend the die for Hope, remove it). The key is the pool's label;
 * a die ends only itself (`removeEffect self`), so dice of the same face stay apart. v1's own labels name Prayer dice for any pool.
 */
export function poolDieEffect(label: string): Effect {
  const pool = literalText(label);
  const self: Step = { type: 'removeEffect', self: true };
  const effect: Effect = {
    key: label, name: `${pool} {n} ({value})`, kind: 'buff', duration: 'session', stacking: 'stack',
    automation: { rules: [
      { id: 'trigger-spend', trigger: { type: 'roll', phase: 'after', on: 'any', activation: 'optional', audience: 'any' },
        label: 'Prayer die: +{value}', description: 'Spend this die to aid yourself or an ally within Far range.',
        steps: [self, { type: 'rollModifier', value: formula('params.value') }] },
      { id: 'mitigation-spend', trigger: { type: 'event', event: 'damage.before', activation: 'optional' },
        label: 'Prayer die: reduce by {value}',
        steps: [{ type: 'adjustDamage', operation: 'reduce', amount: formula('params.value') }, self] },
      { id: 'action-hope', trigger: { type: 'action' }, label: `Spend ${pool} die to gain {value} Hope`,
        description: 'Spend this die to gain {value} Hope', texts: { button: '+', reportTitle: pool },
        presentation: { explicitReport: true },
        steps: [
          { type: 'require', when: formula('actor.tracks.hope.current < actor.tracks.hope.max'), unavailable: 'Hope is full' },
          self,
          { type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: formula('params.value'), as: 'gained' },
          { type: 'report', text: 'Spent die {value}: gained {gained} Hope.', values: { value: formula('params.value'), gained: formula('results.gained') } }] },
      { id: 'action-remove', trigger: { type: 'action' }, label: `Remove ${pool} die showing {value}`,
        description: 'Remove die showing {value} (manual use)', texts: { button: '×' }, presentation: { noReport: true },
        steps: [self] },
    ] },
  };
  // Task TX3a: the other required texts, repeating the die's bound name and labels as placeholders (filled when applied).
  fillAutomationTexts(effect.automation!, { source: effect.name, bound: true });
  return effect;
}

/**
 * Task Z3: a held v1 die of a dice pool (`dicePool`, `counter` and the name v1's `rollDicePool` gave it) as the v2 die effect
 * instance the converted pool applies, keeping its ID: its position and face are its saved bindings.
 */
function convertV1PoolDie(input: LegacyObject, path: string): EffectInstance {
  object(input, path, ['id', 'name', 'dicePool', 'kind', 'until', 'counter', 'rollTriggers', 'mitigation', 'source', 'sourceKey', 'sourceActorId']);
  const id = text(input.id, `${path}/id`);
  if (id.length > 300) reject(`${path}/id`, 'v1-bounds', 'An effect ID has at most 300 characters');
  const counter = object(input.counter, `${path}/counter`, ['value', 'max']);
  const value = numeric(counter.value, `${path}/counter/value`);
  if (!Number.isInteger(value) || value < 1 || value > 1000) reject(`${path}/counter/value`, 'v1-bounds', 'A pool die shows a whole number from 1 to 1000');
  const name = text(input.name, `${path}/name`);
  const match = /^(.+) (\d+) \((\d+)\)$/.exec(name);
  if (!match || Number(match[3]) !== value)
    reject(`${path}/name`, 'v1-shape', 'A pool die is named "<pool> <n> (<face>)" by the pool roll; this one was renamed');
  if (input.until !== 'session') reject(`${path}/until`, 'v1-shape', 'A pool die lasts until the end of the session');
  const { bindings: _bindings, duration: _duration, ...definition } = poolDieEffect(match[1]);
  const params = { n: Number(match[2]), value };
  fillBoundTexts(definition, params);
  return { ...definition, id, until: 'session', params,
    ...typeof input.source === 'string' && { source: input.source },
    ...typeof input.sourceActorId === 'string' && { sourceActorId: input.sourceActorId } };
}

/** The `source` of the sheet edit mode's Manual override effect (engine.ts `MANUAL_OVERRIDE_SOURCE`). */
export const MANUAL_OVERRIDE_SOURCE = 'manual:armor-slots';
/** The stats a Manual override records in `manualChanges` (engine.ts `ManualStat`). */
const MANUAL_STATS = new Set(['hp', 'stress', 'proficiency', 'evasion', ...TRAITS.map(trait => `trait.${trait}`)]);

/**
 * A stored v2 effect instance (tasks G3a and Q3): the effect without `duration`, plus the instance data the host batch stores
 * (`AutomationBatch.apply`): `id`, `until` (the duration), and the provenance `source` (the applying source's name),
 * `sourceActorId` (the applying character) and `sourceKey` (the applying source's instance key). A Manual override keeps its
 * recorded sheet-edit deltas (`manualChanges`); a map token condition keeps the token its host-written condition belongs to.
 */
export type EffectInstance = Omit<Effect, 'duration' | 'onlineCondition'> & { id: string; until: Effect['duration'] | 'permanent';
  source?: string; sourceActorId?: string; sourceKey?: string; manualChanges?: Record<string, number>;
  onlineCondition?: NonNullable<Effect['onlineCondition']> & { tokenId?: string }; appliedByFullStress?: true;
  /** Task TX4: the effect makes its holder Vulnerable (OnlineTokenConditions.VULNERABLE_FIELD), host instance data. */
  vulnerable?: true;
  dmManaged?: true; permanentGrants?: PermanentGrant[]; vitality?: true;
  /** Task L3: the saved bindings (`params`), seeded with a v1 stored-value effect's stored amount. */
  params?: Record<string, number> };

export interface EffectInstanceOptions {
  /**
   * Maps a v1 provenance key (`feat:<name>`, `card:<name>`, `card:<name>/<spell>`, `weapon:<name>`, `effect:<id>`...: the v1 source
   * key of the applying source, on the sheet of `sourceActorId`, or of the holder when it is absent) to that source's v2 instance key
   * (`sourceInstances` in automation-state.ts). Without a mapping the instance cannot convert: v2 reads `sourceKey` as an instance key.
   */
  sourceKey?: (v1Key: string, sourceActorId: string | undefined) => string | undefined;
}

/**
 * Task Q3: converts one stored v1 effect instance (an entry of a sheet's `effects` without a `key`) to the v2 instance a host
 * batch stores for the same effect. A DM-managed instance converts as K6's `convertV1DmEffect`, the Vitality effect as I5's
 * `convertV1VitalityEffect`; any other instance's definition fields convert as any effect's (`convertV1Effect`, so every later
 * converter extension applies), and its instance data maps as follows:
 * - `id`, `until` and `source` stay (v1 `source` is already the applying source's name, as v2's).
 * - `sourceActorId` stays: the character whose source applied the effect, as in v2.
 * - `sourceKey` (v1: the applying source's v1 key) becomes that source's instance key through `options.sourceKey`; an unresolvable
 *   key keeps the instance v1.
 * - `manualChanges` is accepted only on the Manual override (`source: "manual:armor-slots"`) and kept verbatim: the deltas sheet
 *   edit mode already applied to the base fields, recorded for display and reversal and never folded as modifiers. Its Armor
 *   adjustment (an `armorScore` modifier) becomes a passive `modify` like any effect modifier.
 * - A map token condition's `onlineCondition.tokenId` and `appliedByFullStress` (written by the host, OnlineTokenConditions) stay, as
 *   does task TX4's `vulnerable` marker.
 * - Task L3: a stored-value effect (v1 `storeRoll`/`storeHalvedDamage` wrote the stored amount as the value of its roll option `stored`)
 *   keeps that option's value and gets it as the saved binding `params.stored`, which a converted source's
 *   `effectParam(<name>, "stored", 0)` reads, so a later stored amount adds to it as in v1.
 * Anything else the converter cannot represent rejects the instance, which then stays v1 unchanged.
 */
export function convertV1EffectInstance(value: unknown, options: EffectInstanceOptions = {}, path = '/effect'): EffectInstance {
  try {
    const input = object(value, path);
    if (input.key !== undefined) reject(`${path}/key`, 'v1-shape', 'Already a v2 effect instance (it has a key)');
    if (input.dmManaged !== undefined) return convertV1DmEffect(value, path);
    if (input.vitality !== undefined) return convertV1VitalityEffect(value, path);
    // Task K1: a help effect v1's host gave the ally.
    if (input.helpAlly !== undefined) return convertV1HelpEffect(value, path);
    // Task Z3: a die of a v1 dice pool.
    if (input.dicePool !== undefined) return convertV1PoolDie(input, path);
    const { id, source, sourceActorId, sourceKey, manualChanges, onlineCondition, appliedByFullStress, unloadedWeapon, vulnerable, ...definition } = input;
    const instanceId = text(id, `${path}/id`);
    if (instanceId.length > 300) reject(`${path}/id`, 'v1-bounds', 'An effect ID has at most 300 characters');
    if (source !== undefined) text(source, `${path}/source`, true);
    if (sourceActorId !== undefined) text(sourceActorId, `${path}/sourceActorId`);
    let key: string | undefined;
    if (sourceKey !== undefined) {
      const v1Key = text(sourceKey, `${path}/sourceKey`);
      key = options.sourceKey?.(v1Key, sourceActorId as string | undefined);
      if (key === undefined) reject(`${path}/sourceKey`, 'v1-reference', `The applying source "${v1Key}"${sourceActorId === undefined ? ''
        : ` of character ${String(sourceActorId)}`} does not identify exactly one source with a v2 instance key (it is gone, appears more than once, or has no instance ID); the effect stays v1`);
    }
    let changes: Record<string, number> | undefined;
    if (manualChanges !== undefined) {
      if (source !== MANUAL_OVERRIDE_SOURCE)
        reject(`${path}/manualChanges`, 'v1-unsupported', `Only the Manual override (source "${MANUAL_OVERRIDE_SOURCE}") records manualChanges`);
      changes = {};
      for (const [stat, delta] of Object.entries(object(manualChanges, `${path}/manualChanges`))) {
        if (!MANUAL_STATS.has(stat)) reject(pointer(`${path}/manualChanges`, stat), 'v1-unsupported', `Unknown manual stat "${stat}"`);
        const amount = numeric(delta, pointer(`${path}/manualChanges`, stat));
        if (!Number.isInteger(amount)) reject(pointer(`${path}/manualChanges`, stat), 'v1-bounds', 'A recorded change is a whole number');
        changes[stat] = amount;
      }
    }
    // Task M2: the host's Unloaded effect of a reloading weapon names the weapon both attack blockers refuse (instance data).
    if (unloadedWeapon !== undefined) text(unloadedWeapon, `${path}/unloadedWeapon`);
    let tokenId: string | undefined;
    if (onlineCondition !== undefined) {
      const { tokenId: token, ...condition } = object(onlineCondition, `${path}/onlineCondition`);
      if (token !== undefined) tokenId = text(token, `${path}/onlineCondition/tokenId`);
      definition.onlineCondition = condition;
    }
    if (appliedByFullStress !== undefined && appliedByFullStress !== true)
      reject(`${path}/appliedByFullStress`, 'v1-shape', 'Expected true');
    if (vulnerable !== undefined && vulnerable !== true) reject(`${path}/vulnerable`, 'v1-shape', 'Expected true');
    const { duration, onlineCondition: condition, ...effect } = convertV1Effect(definition, false, path);
    const stored = Array.isArray(definition.rollOptions)
      ? definition.rollOptions.find(option => isObject(option) && option.id === 'stored') as LegacyObject | undefined : undefined;
    const storedValue = stored !== undefined && typeof stored.value === 'number' && Number.isFinite(stored.value) ? stored.value : undefined;
    return { ...effect, id: instanceId, until: duration,
      ...storedValue !== undefined && { params: { stored: storedValue } },
      ...condition !== undefined && { onlineCondition: { ...condition, ...tokenId !== undefined && { tokenId } } },
      ...source !== undefined && { source: source as string },
      ...sourceActorId !== undefined && { sourceActorId: sourceActorId as string },
      ...key !== undefined && { sourceKey: key },
      ...changes !== undefined && { manualChanges: changes },
      ...unloadedWeapon !== undefined && { unloadedWeapon: unloadedWeapon as string },
      ...appliedByFullStress === true && { appliedByFullStress: true },
      ...vulnerable === true && { vulnerable: true } };
  } catch (error) {
    if (!(error instanceof CatalogValidationError)) throw error;
    throw new CatalogValidationError(error.diagnostics, value);
  }
}

/** Converts one legacy source while preserving the catalog-wide identity check for v1 pools. */
/**
 * Task Z1: a converted automation without its action triggers' default `timing: "action"` and `visibility: "sheet"`, which every
 * reader (browser runtime, sheet surfaces, validators, host batch) reads for an absent field. Catalog conversion
 * (`loadCatalogSources`: the maintained catalogs' rewrite, the on-load conversion, stored copies, the one-time migration) writes
 * this form: the catalog rows a character holds carry these blocks, and leaving the defaults out keeps a sheet that holds every
 * class and domain card (a DM testing build) within the host's sheet size limit (`OnlineSessionServer.MAX_SHEET_BYTES`). Pure.
 */
export function compactAutomation<T>(automation: T): T {
  const walk = (value: unknown): unknown => {
    if (Array.isArray(value)) return value.map(walk);
    if (!isObject(value)) return value;
    const out: Record<string, unknown> = {};
    for (const [key, item] of Object.entries(value)) {
      if (key === 'trigger' && isObject(item) && item.type === 'action') {
        const { timing, visibility, ...rest } = item;
        out[key] = { ...rest, ...timing !== undefined && timing !== 'action' && { timing },
          ...visibility !== undefined && visibility !== 'sheet' && { visibility } };
      } else out[key] = walk(item);
    }
    return out;
  };
  return walk(automation) as T;
}

/**
 * Converts one v1 automation source. Task TX3a: the result carries every required text (`requiredRuleTexts`), each written with
 * what the app showed for it before texts were required (`fillAutomationTexts`), named by `names` (default: the source's name).
 */
export function convertV1Automation(value: unknown, category: Category | undefined, path: string,
  resourceOwners = new Map<string, string>(), entryName?: string, sourceName?: string, names?: TextNames): Automation {
  const input = object(value, path);
  if (Array.isArray(input.resources)) input.resources.forEach((resource: unknown, i: number) => {
    if (!isObject(resource) || typeof resource.id !== 'string') return;
    const id = resource.id.toLowerCase();
    const owner = resourceOwners.get(id);
    if (owner && owner !== path)
      reject(`${path}/resources/${i}/id`, 'v1-ambiguous', `Global v1 resource "${resource.id}" is also declared at ${owner}; choose an explicit shared-source binding`);
    resourceOwners.set(id, path);
  });
  const automation = new SourceConverter(category, undefined, entryName, sourceName).convert(input, path);
  fillAutomationTexts(automation, names ?? { source: sourceName ?? entryName ?? '' });
  return automation;
}

/** Converts only the documented, losslessly representable subset. Never wraps legacy payloads in a handler. */
export function convertV1Catalog(value: unknown, options: ValidationOptions = {}): Catalog {
  try {
    requireEnvelope(value, 1);
    const category = oneOf(value.category, CATEGORIES, '/category');
    if (value.templates !== undefined) reject('/templates', 'v1-ambiguous', 'v1 templates metadata conflicts with the v2 template namespace');
    const result = structuredClone(value);
    const resourceOwners = new Map<string, string>();
    let top: LegacyObject = {};
    const visit = (value: unknown, path: string, entry = false): LegacyObject => {
      const source = object(value, path);
      if (entry) top = source;
      text(source.name, `${path}/name`);
      if (entry) identifier(source.id, `${path}/id`);
      if (source.automation !== undefined
          && !(isObject(source.automation) && Object.hasOwn(source.automation, 'rules'))) {
        const automation = object(source.automation, `${path}/automation`);
        if (Array.isArray(automation.resources)) automation.resources.forEach((resource: unknown, i) => {
          if (!isObject(resource) || typeof resource.id !== 'string') return;
          const id = resource.id.toLowerCase();
          const owner = resourceOwners.get(id);
          if (owner && owner !== path)
            reject(`${path}/automation/resources/${i}/id`, 'v1-ambiguous', `Global v1 resource "${resource.id}" is also declared at ${owner}; choose an explicit shared-source binding`);
          resourceOwners.set(id, path);
        });
        // Task Z1: a catalog's converted source leaves out the action triggers' defaults (`compactAutomation`).
        const converted = new SourceConverter(category, undefined, entry ? source.name as string : undefined, source.name as string)
          .convert(automation, `${path}/automation`);
        // Task TX3a: with every required text (`fillAutomationTexts`).
        fillAutomationTexts(converted, catalogTextNames(category, top, source));
        source.automation = compactAutomation(converted);
      }
      for (const key of ['features', 'spells'] as const) if (source[key] !== undefined)
        source[key] = array(source[key], `${path}/${key}`).map((child, i) => visit(child, `${path}/${key}/${i}`));
      return source;
    };
    result.entries = array(result.entries, '/entries').map((entry, i) => visit(entry, `/entries/${i}`, true));
    result.version = 2;
    return validateCatalog(result, options);
  } catch (error) {
    if (!(error instanceof CatalogValidationError)) throw error;
    throw new CatalogValidationError(error.diagnostics, value);
  }
}
