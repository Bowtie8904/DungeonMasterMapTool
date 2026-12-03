// Automation engine for the dmmap-daggerheart data format (see docs/DAGGERHEART_DATA.md).
// Pure functions over the CharacterSheet so they can be unit-tested without a DOM.

import { CharacterSheet, Feature, Weapon, TraitName, TRAIT_ORDER, signed, tierOf } from './data';
import type { RollContribution, RollSource } from '../protocol';
import type { MitigationOption } from './damage';
import { hpHealingFloor, syncDeathState } from './death';
import { syncGeneratedWeapon } from './generated-weapon';
import { companionFeatures, returnCompanion, syncCompanion } from './companion';
import type { CompanionRules } from './companion';
import { activeCards, activeCardSources, actorAutomationAvailable, clearBorrowedCard } from './copycat';
import { applyPeriodResourceResets, materializeSharedPools, passiveFoldSession, passiveRollModifierValues, type PassiveFoldSession } from '../automation-v2/dispatch';
import { armorCleared, expireForRest, queueLifecycleReports, settleEffects } from '../automation-v2/lifecycle';
import { resetAutomationCounters, resetPeriods } from './automation-state';
import type { Automation as V2Automation, Step as V2Step } from '../automation-v2/schema';
import { sheetRollEvent, type SheetRollInput } from './sheet-roll-event';
import { migrateVitality } from './vitality';
import { rollSourceFor } from './roll-source';
import { damageRollLabel, formatText } from './texts';
import type { ActionTexts, TextVars } from './texts';

export type Resource = string;
/** `permanent` (task I5): a v2 effect only sheet edit mode removes, reversing its `permanentGrants` (permanent-effect.ts). */
export type Until = 'manual' | 'rest' | 'shortRest' | 'longRest' | 'scene' | 'session' | 'permanent';

/** Value of a modifier: a number or an expression such as "@spellcast", "@tier" or "-@level". */
export type ModValue = number | string;

export interface Modifier {
  /** Clamps the resolved value (Berserker's Brew: at least 1 / at most -1). */
  min?: number;
  max?: number;
  divisor?: number;
  round?: 'up' | 'down';
  hopeMin?: number;
  requiresArmor?: boolean;
  markedHpDivisor?: number;
  markedHpMultiplier?: number;
  markedStressMultiplier?: number;
  loadoutDomain?: { domain: string; min: number };
  traitValue?: TraitName;
  /** Passive stat: evasion, armorScore, majorThreshold, severeThreshold, thresholds, proficiency, loadoutMax, traits, trait.<Name> */
  stat?: string;
  /** Roll target: attack, damage, spellcast, trait:<Name> */
  roll?: string;
  value?: ModValue;
  /** Dice added to the roll (damage rolls), e.g. "d6" */
  dice?: string;
  /** Level-scaled replacement for dice, e.g. {"2": "2d6", "5": "3d8"} */
  diceByLevel?: Record<string, string>;
  /** Removed once it has been applied to a matching roll */
  consume?: boolean;
  requiresEffect?: string;
  /** Only while every Armor Slot is marked (Last Stand). */
  armorFull?: boolean;
  /** On a weapon: applies to rolls with the equipped weapon in this slot instead of the source weapon (Trusty). */
  weapon?: 'primary' | 'secondary';
}

export interface EffectDef {
  helpAlly?: { die: import('./data').AdvantageDie; spellcastOnly?: boolean };
  disadvantageDie?: import('./data').AdvantageDie;
  /** Created and removed by the DM or the host's expiration/consumption rules. */
  dmManaged?: boolean;
  dmUsesRemaining?: number;
  dmUsesMax?: number;
  dmConsumeOnRoll?: string;
  /** Host-created Reloading debuff: blocks attacks with this weapon until reloaded. */
  unloadedWeapon?: string;
  endOnAction?: boolean;
  surgeResource?: string;
  maintainOnAction?: string;
  endOnAttack?: boolean;
  deathrun?: boolean;
  deathrunRoll?: Pick<import('../protocol').RollMessage, 'expression' | 'total' | 'breakdown' | 'weapon'> & { rolls: number[] };
  deathrunRemaining?: number[];
  consumeLongRestMove?: boolean;
  vitality?: boolean;
  vitalityTotalChanges?: Partial<Record<'hp' | 'stress', number>>;
  onlineCondition?: { tokenId?: string; id: string; iconId?: string };
  /** Already applied to base fields; recorded for display and reversal, never added as stat modifiers. */
  manualChanges?: Partial<Record<ManualStat, number>>;
  rest?: Automation['rest'];
  exclusiveSource?: boolean;
  endOnMarkedHpCount?: number;
  witchGrant?: 'circle' | 'moonbeam' | 'talisman' | 'lifeblood' | 'runeWard' | 'sprites';
  witchLinked?: 'circle' | 'moonbeam' | 'talisman' | 'lifeblood' | 'runeWard' | 'sprites';
  activationId?: string;
  requiresSourceEffect?: string;
  resources?: ResourceDef[];
  tokenResource?: string;
  /** Host-owned tokens on sourceActorId's source card, not this recipient's resources. */
  linkedTokenResource?: string;
  endOnMarkedHp?: boolean;
  endOnDealtDamage?: boolean;
  partyDowntimeGrant?: boolean;
  dicePool?: string;
  requiresCompanion?: boolean;
  counter?: { value: number; max: number; maxByLevel?: Record<string, number> };
  earthAuraGrant?: boolean;
  group?: string;
  requiresEffect?: string;
  endOnDamage?: number;
  endAfterIncomingDamage?: boolean;
  beastform?: boolean;
  features?: Feature[];
  weapon?: Weapon;
  stance?: boolean;
  /** While active, successful attacks may deal physical or magic damage (the Otherworldly stance). */
  damageTypeChoice?: boolean;
  mitigation?: MitigationOption[];
  damage?: DamagePool;
  name: string;
  kind: 'buff' | 'debuff';
  until?: Until;
  text?: string;
  modifiers?: Modifier[];
  blocksMovement?: boolean;
  unconsciousHp?: number;
  spectralHp?: number;
  phaseMovement?: boolean;
  lifeWard?: boolean;
  endOnSourceSevere?: boolean;
  sourceActorId?: string;
  sourceKey?: string;
  unique?: boolean;
  lockedHp?: number;
  die?: Pick<RollOption, 'dice' | 'diceByLevel' | 'diceByFeature'>;
  rollOptions?: RollOption[];
  rollTriggers?: RollTrigger[];
  actions?: ActionDef[];
}

export interface ChatBenefit {
  texts?: ActionTexts;
  cost?: ActionDef['cost'];
  sourceOnly?: boolean;
  report?: ActionDef['report'];
  transferStress?: boolean;
  id: string;
  label: string;
  steps: Step[];
  featureAction?: { name: string; id: string };
  exclusiveClaim?: boolean;
}

export interface Step {
  itemId?: string;
  minimumAmount?: number;
  fallbackEffect?: EffectDef;
  op: 'clear' | 'gain' | 'mark' | 'effect' | 'inventory';
  resource?: Resource;
  amount?: number | string;
  effect?: EffectDef;
}

export interface ActionDef {
  helpAlly?: { die: import('./data').AdvantageDie; spellcastOnly?: boolean; description?: string };
  /** Optional display wording; absent fields keep the generated text. Costs are always appended by the app. */
  texts?: ActionTexts;
  /** Offered only while this resource is above 0; it is not spent by this requirement. */
  requiresResource?: string;
  /** Offered only while this resource is 0. */
  resourceEmpty?: string;
  /** Opens a dialog that adds up to `count` Entities to the unlocked circles (`entity` automations), within each circle's maximum and the group's `groupMax`. */
  summon?: { count: ModValue };
  /** Rolls `dice` once; the first outcome whose inclusive range contains the total is reported and its steps run. */
  table?: { dice: string; outcomes: Array<{ min: number; max?: number; text: string; steps?: Step[] }> };
  /** Requires at least this much Hope (Backsies Stone: spend all, minimum 1). */
  minimumHope?: number;
  /** Refreshes rest-limited feature uses as if the given rest had been taken (Cockerel Claw Tea). */
  refreshUses?: RestKind;
  /** Consumable portion pool: the action keeps the unit until this resource is empty, then consumes it and refills the pool. */
  portions?: string;
  /** Consumable action that never uses up a unit by itself (multi-portion items, throwing on later portions). */
  keepItem?: boolean;
  /** Doomsday Potion: rolls each Hope slot, scarring each roll below 12, and grants `effect` on the first 12. */
  doomsday?: { effect: EffectDef };
  splendorAction?: 'healingHands' | 'secondWind' | 'zone' | 'sunlight' | 'salvation' | 'invigoration' | 'resurrection';
  otherPlayerOnly?: boolean;
  benefitsPerAmount?: boolean;
  excludeSourceActor?: boolean;
  selectAmount?: { resource: string; label: string; min?: number; store?: string; base?: number; addToRoll?: boolean; heal?: boolean };
  castTokens?: { resource: string; sides: number };
  selectedAmount?: number;
  spentTokenDamage?: { sides: number };
  layerRoll?: string;
  hostOwned?: boolean;
  removeFear?: number;
  bloodAutomation?: boolean;
  deferSourceUse?: boolean;
  hostRollAction?: boolean;
  specialAction?: 'vitality' | 'massDisguise' | 'nightTerror';
  toggleEffect?: EffectDef;
  copycat?: boolean;
  giveFear?: number;
  chatDamage?: ActionDef['damage'];
  excludesEffect?: string;
  vaultSource?: boolean;
  /** Spend a chosen amount and roll that many dice; `gold` counts handfuls of 10 coins (Gambler's Fallacy). */
  resourceRoll?: { resource: 'hope' | 'stress' | 'gold'; sides: number; bonusPerDie?: number; type?: 'magic' | 'physical' };
  codexSwap?: boolean;
  requiresZeroHope?: boolean;
  loadoutDomain?: { domain: string; min: number };
  hopeDice?: { sides: number; type: 'magic' | 'physical' };
  witchAction?: 'talisman' | 'lifeblood' | 'lunarRoll' | 'lunarAdvance';
  patronDice?: 'heal' | 'vengeance' | 'ire';
  spendFavor?: boolean;
  menacingReach?: boolean;
  usesSource?: boolean;
  magicOnly?: boolean;
  channelRawPower?: EffectDef;
  chooseEffects?: { count: number; options: Array<{ id: string; label: string; texts?: ActionTexts; effect: EffectDef; chooseTrait?: boolean }> };
  rollDicePool?: boolean;
  weaponRanges?: string[];
  requiresCompanion?: boolean;
  confirm?: string;
  companion?: 'comfortHope' | 'comfortStress';
  beastform?: boolean;
  /** Item transformation into one fixed Beastform category from the Druid class catalog (Yeti Coat). Works for any class. */
  assumeBeastform?: { form: string; until?: Until };
  evolution?: boolean;
  channel?: string;
  aura?: boolean;
  report?: { amount?: ModValue; dice?: string; resource?: string; per?: number; text: string };
  weaponRange?: string;
  shiftStance?: boolean;
  refocus?: boolean;
  requiresFeature?: string;
  excludesFeature?: string;
  deathMove?: string;
  id: string;
  label: string;
  timing?: 'action' | 'downtime' | 'rest';
  chatOnly?: boolean;
  followUpAction?: string;
  downtime?: {
    rest?: RestKind;
    additional?: boolean;
    consumeItem?: boolean;
    /** Recipe: the Online Play host adds this consumable (catalog id) to the inventory when the move is resolved. */
    craft?: string;
    table?: { expression: string; outcomes: string[]; repeat?: string; forage?: boolean };
  };
  cost?: Partial<Record<Resource, ModValue>>;
  costConditions?: Array<SheetCondition & { cost: NonNullable<ActionDef['cost']> }>;
  mutagens?: {
    traitBonus: number;
    traitBonusByFeature?: Record<string, number>;
    maxBenefitsByFeature?: Record<string, number>;
    extraBenefitCost?: NonNullable<ActionDef['cost']>;
    benefits: Array<{ id: string; requiresFeature?: string; effect: EffectDef }>;
  };
  steps?: Step[];
  /** Own use limit of this action, counted separately from the card's other actions. */
  uses?: { max: number; per: 'shortRest' | 'longRest' | 'rest' | 'scene' | 'session' };
  /** Sends a plain roll to the chat, for example the d4 of I See It Coming added to the Evasion against one attack. */
  sendRoll?: { dice: string; base?: 'evasion'; label: string };
  actionRoll?: { trait?: TraitName | 'highest' | 'spellcast' | 'beastform'; attack?: boolean; reaction?: boolean; difficulty?: number };
  ancestryChoice?: 'ancestry' | 'feature';
  endEffect?: string;
  requiresEffect?: string;
  damage?: { dice: string; fixed?: boolean; extraDice?: number; type?: 'physical' | 'magic'; count?: 'spellcast' };
  target?: 'actor' | 'anyActor' | 'party' | 'allActors';
  chatBenefits?: ChatBenefit[];
  allowSourceOwner?: boolean;
  transferHope?: boolean;
  /** Distribute exactly this much Hope among other connected PCs (host-validated `allocations`). */
  distributeHope?: number;
  check?: { dice: string; unless?: number; mark?: 'stress'; success?: number; gain?: string };
}

export interface ResourceDef {
  sessionReset?: ModValue;
  resetValue?: ModValue;
  minimumReset?: number;
  cardOnly?: boolean;
  /** Header resources sharing this label render together in one widget. */
  group?: string;
  /** Combined maximum of every resource in the same `group`. */
  groupMax?: ModValue;
  whileEffect?: string;
  sessionHope?: boolean;
  id: string;
  label: string;
  initial: ModValue;
  max?: ModValue;
  session?: boolean;
  longRestLoss?: number;
  resetOn?: 'shortRest' | 'longRest' | 'rest';
}

export interface RollOption extends ActionDef {
  helpAllyDie?: import('./data').AdvantageDie;
  /** Die sizes the player picks from in the roll dialog (first is the default); replaces `dice` with one die of that size. */
  dieSizes?: number[];
  /** Host: when this option's die shows this face, the `requiresResource` pool is emptied and reported (Superior Alconite Crystal). */
  expendOn?: number;
  deathrun?: boolean;
  traitChoices?: TraitName[];
  requiresRollOutcome?: 'hopeOrCritical';
  chooseTrait?: boolean;
  maximizeDie?: boolean;
  linkedDamageTrait?: TraitName;
  linkedDamageMultiplier?: number;
  allResourceDice?: { resource: string; sides: number };
  advantageDie?: import('./data').AdvantageDie;
  magicDamage?: boolean;
  rerollBelow?: number;
  resourceMultiplier?: { resource: string; value: number };
  traitValue?: TraitName;
  derivedProficiency?: boolean;
  experience?: { resource: 'stress'; multiplier: number };
  preserveEffect?: string;
  condition?: SheetCondition;
  secondaryWeaponDie?: boolean;
  diceResource?: string;
  matchingDice?: boolean;
  effectValue?: boolean;
  rerollBelowProficiency?: boolean;
  exclusive?: string;
  combo?: boolean;
  proficiency?: number;
  roll: string;
  value?: ModValue;
  dice?: string;
  diceByLevel?: Record<string, string>;
  diceByFeature?: Record<string, string>;
  diceConditions?: Array<SheetCondition & { dice?: string; dieSize?: number }>;
  excludeRolls?: string[];
  multiplier?: 2;
  description?: string;
  uses?: Automation['uses'];
  consumeItem?: boolean;
  /** Effect started by the first roll that selects this option; while it is active the option is pre-selected and free. */
  effect?: EffectDef;
  weapon?: 'source' | 'primary' | 'secondary' | 'any';
  defaultOn?: boolean;
  advantage?: 'advantage' | 'disadvantage';
  ignoreDisadvantage?: boolean;
  requiresEffect?: string;
  hopeDie?: 20;
  /** Host: rolls this extra Hope die with the duality roll and keeps the higher; `dismiss` is set to 0 once `resource` is empty (Hallowed Hope). */
  extraHopeDie?: { resource: string; dismiss?: string };
  fearDie?: 20;
  input?: { label: string; default: number; min: number; max: number; source?: 'attackFear' };
  quantity?: { resource: string; label: string; max?: number };
  /** Preselected and cannot be unticked while it applies and can be paid. */
  required?: boolean;
  /** Attack option: that attack's damage uses this die size for the weapon's dice (Devastating). */
  damageDie?: number;
  /** Only offered for rolls with the equipped weapon of this name (stored Channeling damage). */
  weaponName?: string;
}

/** A button a feature offers on a finished roll in the chat. */
export interface RollTrigger extends ActionDef {
  damageSource?: string;
  rerollAnyDie?: boolean;
  spellDomain?: string;
  weaponDamage?: boolean;
  containsDie?: number;
  deathrunResult?: boolean;
  damageDiceBelow?: number;
  halfProficiencyDamage?: boolean;
  rerollDualityDie?: 'hope' | 'fear';
  criticalOnly?: boolean;
  exclusiveRollGroup?: string;
  successIfKnown?: boolean;
  banishDifficulty?: boolean;
  spendHopeAmount?: boolean;
  automatic?: boolean;
  failedOnly?: boolean;
  rerollResourceDice?: string;
  primaryWeapon?: boolean;
  repeatable?: boolean;
  magicAction?: boolean;
  damageDice?: 'reroll' | 'double';
  /** Rerolls (`reroll: 'duality'`) with an added disadvantage die (Rebounding). */
  disadvantage?: boolean;
  choices?: Array<{ id: string; label: string; texts?: ActionTexts; addDice?: string; steps?: Step[] }>;
  dualityDieBonus?: { die: 'hope' | 'fear'; value: number };
  advanceEffect?: string;
  swapDuality?: boolean;
  addDice?: string;
  on: string;
  excludeRolls?: string[];
  when?: 'always' | 'fear' | 'hope' | 'hopeOrCritical' | 'failure' | 'success' | 'hopeDie' | 'dieMatches';
  difficulty?: number;
  die?: number;
  matchResource?: string;
  reroll?: 'hope' | 'fear' | 'duality';
  advantage?: boolean;
  /** Offered only while an effect with this name is active. */
  requiresEffect?: string;
  /** Removes the effect with this name when the button is used. */
  endEffect?: string;
  description?: string;
  audience?: 'self' | 'ally' | 'any';
  outcome?: 'hope' | 'fear';
  weapon?: string;
  weaponAttack?: boolean;
  /** Weapon-owned trigger offered on attacks with any weapon, not just its own (Vorpal Shard, Void Needle). */
  anyWeapon?: boolean;
  tokenGain?: { resource: string; max: number };
  /** Chat button group; defaults via {@link rollTriggerSection}. */
  rollSection?: RollActionSection;
}

/** `result`: outcome of the roll (primary), `feature`: effects of the feature that made the roll, `other`: other features reacting to it. */
export type RollActionSection = 'result' | 'feature' | 'other';

export interface Automation {
  /** Attached token light while this weapon is equipped; settings override the legacy preset. */
  tokenLight?: 'torch';
  tokenLightSettings?: {
    rangeTiles?: number;
    color?: string;
    brightness?: number;
    flicker?: number;
    flickerSpeed?: number;
    castsShadows?: boolean;
    revealMode?: 'WHILE_LIT' | 'PERSISTENT' | 'NONE';
  };
  helpAllyEvasion?: number;
  helpAllyExperience?: boolean;
  helpAllyDie?: { die: import('./data').AdvantageDie; markedHp?: number };
  /** Optional wording for the feature's Hope button and the fallback report title of its actions. */
  texts?: ActionTexts;
  /** Attachable item: while attached, the chosen weapon/armor gains this feature, automation and/or attack trait. */
  attach?: AttachmentDef;
  hideSpellcast?: boolean;
  spellcastSuccessSteps?: Step[];
  unarmoredBase?: { score: number; trait: TraitName; thresholdsByTier: Record<string, [number, number]> };
  conditionalDamageRewards?: Array<{ minHp: number; noArmorMarked?: boolean; gainHope?: number; clearArmor?: number; loadoutDomain?: { domain: string; min: number } }>;
  banishDifficulty?: boolean;
  spellcastDifficulty?: number;
  automaticRestUse?: boolean;
  automaticRestUseOnAttempt?: boolean;
  conditionalRollTriggers?: RollTrigger[];
  conditionalModifiers?: Modifier[];
  conditionalRollOptions?: RollOption[];
  conditionalActions?: ActionDef[];
  conditionalMitigation?: MitigationOption[];
  experienceRefund?: { dice: string; min: number };
  lunarPhases?: Array<{ faces: number[]; effect: EffectDef }>;
  ignoreWeaponBurden?: boolean;
  partyDowntime?: boolean;
  classResourceOnly?: boolean;
  /** Names the Entity held by the circle resource `resource`; its card unlocks the circle for a `summon` action. `steps` run when one is summoned. */
  entity?: { resource: string; name: string; steps?: Step[] };
  elementChoice?: string[];
  dicePool?: { id: string; label: string; count: ModValue; sides: number; extraByFeature?: Record<string, number> };
  hopeReward?: { removeFear?: number; favor?: number; resource?: string; amount?: number; roll: string };
  companion?: CompanionRules;
  companionTraining?: number;
  effectCounters?: Array<{ label: string; effect: string; cardOnly?: boolean }>;
  beastforms?: BeastformDef[];
  /** Beastform categories this item lets a druid assume without the Beastform Stress cost (Puddleduck's Fins). */
  beastformFree?: string[];
  /** `auraElement` (task I7): the element of an aura benefit (`element: "aura"`), read by the v2 converter; v1 ignores it. */
  channelBenefit?: { element: string; effect: EffectDef; auraElement?: string };
  unarmedWeapon?: Omit<CharacterSheet['activeWeapons'][number], 'trait'>;
  stances?: Array<{ name: string; tier: number; effect: EffectDef; chooseTrait?: boolean }>;
  criticalMelee?: { hope: number; stress: number; proficiency: number };
  grantsFeatures?: string[];
  groupGrantedFeatures?: boolean;
  usesOverrides?: Record<string, number>;
  actionBenefits?: Record<string, ChatBenefit[]>;
  deathMove?: { kind: 'hopeBonus' | 'hopeSpend' | 'mask' | 'undying' | 'spectral' | 'egg' | 'battleHardened' | 'lifeWard' | 'unbreakable'; moves?: ('risk' | 'avoid')[]; bonus?: number };
  restReroll?: boolean;
  rest?: {
    extraMoves?: number;
    longMovesInShort?: boolean;
    passives?: RestBenefit[];
    modifiers?: RestMoveModifier[];
  };
  rollTriggers?: RollTrigger[];
  modifiers?: Modifier[];
  uses?: { max: number; per: 'shortRest' | 'longRest' | 'rest' | 'scene' | 'session' };
  actions?: ActionDef[];
  resources?: ResourceDef[];
  creation?: { hp?: number; stress?: number; evasion?: number; domainCards?: number; domains?: string[]; experienceBonus?: number };
  rollOptions?: RollOption[];
  damage?: DamagePool;
  /** Options offered in the incoming-damage dialog (see damage.ts). */
  mitigation?: MitigationOption[];
  /** Alternate weapon statistics offered as a separate attack row (Versatile, Stockpiled). */
  alternateProfiles?: WeaponProfile[];
  /** Successful attacks may deal physical or magic damage. */
  damageTypeChoice?: boolean;
  /** Attacks with this weapon require the trait to stay within these bounds (Pompous). */
  requirement?: { trait: TraitName; min?: number; max?: number };
  /** Host rolls this die after every attack with the weapon; on `fail` the weapon becomes Unloaded (Reloading). */
  reloading?: { dice: string; fail: number };
  /** Armor: Hope gained when an Armor clear requests more slots than are marked (Overflowing). */
  overflowHope?: number;
  /** Armor: effect added when the armor is equipped and removed when it is unequipped (Oathbound). */
  equipEffect?: EffectDef;
  /** Armor, host-enforced: effect added once whenever the Armor track becomes full (Last Bastion). */
  armorFullEffect?: EffectDef;
  /** Armor, host-enforced: effect kept only while at least half of the Armor Slots are marked (Beacon of Despair). */
  armorHalfEffect?: EffectDef;
  /** Armor, host-enforced: effect kept only while every Armor Slot is marked (Reinforced). */
  armorFullHeldEffect?: EffectDef;
  /** Armor, host-enforced: Armor Slots cleared when Hope drops from above 0 to 0 (Last Light Engine). */
  zeroHopeClearArmor?: number;
}

export interface AttachmentDef {
  to: 'weapon' | 'armor';
  requires?: { noFeature?: boolean; range?: string; nameIncludes?: string[]; damageType?: 'phys' | 'magic' };
  feature?: { name: string; text: string };
  automation?: Automation;
  trait?: TraitName;
}

export interface WeaponProfile {
  label: string;
  trait: TraitName;
  range: string;
  damage: string;
  damageType?: 'phys' | 'magic';
}

export interface BeastformDef {
  name: string;
  tier: number;
  examples?: string;
  trait?: TraitName;
  bonus?: number;
  evasion?: number;
  damage?: string;
  range?: string;
  advantages?: string[];
  features?: Array<{ name: string; text: string; automation?: Automation }>;
  evolved?: { maxTier: number; damage: number; trait: number; evasion: number; increaseDie?: boolean };
  hybrid?: { count: number; maxTier: number; advantages: number; features: number; stress: number };
}

/** A transformation form: a v2 effect with `transformation` (task J1). */
export function isTransformationEffect(e: object): boolean {
  const transformation = (e as { transformation?: unknown }).transformation;
  return typeof transformation === 'object' && transformation !== null;
}

/** The label of the character's transformation form, if any. */
export function transformationLabel(c: CharacterSheet): string | undefined {
  const form = c.effects.find(isTransformationEffect);
  return form && ((form as { transformation?: { label?: string } }).transformation?.label ?? 'Beastform');
}

export function activeFeatures(c: CharacterSheet): Feature[] {
  return [...c.features, ...companionFeatures(c), ...c.effects.filter(e => actorAutomationAvailable(e.sourceActorId)).flatMap(e => effectFeatures(e))];
}

/**
 * The features an effect grants, each with a source: a v2 effect's features (`Effect.features`, task J1) name none, so they carry
 * the effect's name, as v1's form features carry their form's name.
 */
export function effectFeatures(e: Pick<ActiveEffect, 'name' | 'features'>): Feature[] {
  return (e.features ?? []).map(f => typeof f.source === 'string' ? f : { ...f, source: e.name });
}

export function activeWeapons(c: CharacterSheet): Weapon[] {
  const replacement = c.effects.find(e => e.weapon)?.weapon;
  return replacement ? [replacement] : c.activeWeapons;
}

/**
 * A transformation form ends at the last Hit Point (as the host's `DruidEffects.normalize`); every other dependency of a v2 effect
 * (its `while`, its resources' `while`) settles in the v2 effect lifecycle. v1 instance fields (`tokenResource`, `requiresEffect`,
 * `requiresCompanion`) are read by no live path since task M2c: saved v1 instances were converted by the data migration.
 */
export function syncEffectDependencies(c: CharacterSheet): void {
  if (c.hp.slots > 0 && c.hp.on >= c.hp.slots) c.effects = c.effects.filter(e => !isTransformationEffect(e));
  // Task G3a: v2 effects' `while` conditions and resources' `while` conditions settle here too (the v2 effect lifecycle).
  const settled = settleEffects(c);
  for (const problem of settled.problems) console.warn(`${problem.name}: ${problem.message}`);
  // Task G3h: consequence lines (Wild Surge's "exceeded 6") are posted by the sheet view (takeLifecycleReports).
  queueLifecycleReports(c, settled.reports);
}

export interface RestBenefit extends ActionDef {
  chooseAlly?: boolean;
  castBeforeRest?: string;
  defaultOn: boolean;
  rest?: RestKind;
  extraMoves?: number;
  reroll?: boolean;
  consumeItem?: boolean;
  move?: string;
  bonus?: number;
  condition?: 'noRecovery' | 'armorMarked' | 'noArmorMarked';
  /** Applies only when the character has at least this much Hope as the rest starts (Hopekeeper Locket). */
  minHope?: number;
}

export interface RestMoveModifier {
  repairAllies?: number;
  move: string;
  rest?: RestKind;
  target?: 'ally';
  bonus?: number;
  steps?: Step[];
  note?: string;
}

export interface ActiveEffect extends EffectDef {
  id: string;
  source?: string;
  /** Application-time bindings of a v2 effect (evaluated for the applying actor), read as `params`. */
  params?: Record<string, number | boolean | string>;
  hpMaintenance?: number;
  onlineCondition?: { tokenId?: string; id: string; iconId?: string };
  /**
   * Task I5: the reversal records of the permanent HP/Stress slot grants (`grant.record`) the host committed onto this permanent
   * effect: `slots` added and how much the track's `total` rose. Removing the effect in sheet edit mode reverses them.
   */
  permanentGrants?: { stat: 'hp' | 'stress'; slots: number; total: number }[];
}

const TRAIT_SET = new Set<string>(TRAIT_ORDER);

export interface SheetCondition {
  markedHp?: number;
  feature?: string;
  unmarkedHp?: { min: number; max: number };
  stressFull?: boolean;
}

export function hasFeature(c: CharacterSheet, name: string): boolean {
  return [...activeFeatures(c), ...c.heritage].some(f => f.name === name);
}

export function loadoutDomainMatches(c: CharacterSheet, condition?: { domain: string; min: number }): boolean {
  return !condition || c.loadout.filter(card => card.domain.toLowerCase() === condition.domain.toLowerCase()).length >= condition.min;
}

/** Overflowing (task Z4): a v2 armor's `armor.cleared` rules, run on every Armor clear; their report lines, if any. */
export function armorOverflowHope(c: CharacterSheet, requested: number, cleared: number): string | null {
  // Task Z4: a v2 armor's armor.cleared rules (the converted overflowHope), applied on the same Armor clears.
  if (!isV2Automation(c.activeArmor?.automation)) return null;
  const lines = armorCleared(c, requested, cleared);
  return lines.length ? lines.join('\n') : null;
}

/** Automation of everything currently contributing passive modifiers. */
export function automationSources(c: CharacterSheet): Automation[] {
  const out: Automation[] = [];
  const add = (a?: Automation) => { if (a) out.push(a); };
  add(c.activeArmor?.automation);
  activeWeapons(c).forEach((w) => add(w.automation));
  activeFeatures(c).forEach((f) => add(f.automation));
  c.heritage.forEach((f) => add(f.automation));
  activeCards(c).forEach((d) => add(d.automation));
  c.inventory.filter((i) => i.qty > 0).forEach((i) => add(i.automation));
  return out;
}

/** Stores the initial values of the v2 shared pools the sheet's sources define and clamps them (task N1; `materializeSharedPools`). */
export function syncResources(c: CharacterSheet): void {
  c.resources ??= {};
  materializeSharedPools(c);
}

let gmFear = 0;
/** The GM's current Fear count (0-12), supplied by the host; `@fear` values read it. */
export function setGmFear(n: number | undefined): void {
  gmFear = Math.max(0, Math.floor(n ?? 0));
}

/** The Fear count last supplied by `setGmFear`. */
export function gmFearValue(): number {
  return gmFear;
}

export function evalValue(value: ModValue | undefined, c: CharacterSheet): number {
  if (typeof value === 'number') return value;
  if (!value) return 0;
  const m = /^([+-]?)@([\w-]+)$/.exec(value.trim());
  if (!m) return Number(value) || 0;
  const sign = m[1] === '-' ? -1 : 1;
  const key = m[2].toLowerCase();
  let n = 0;
  if (key === 'tier') n = tierOf(c.level);
  else if (key === 'fear') n = gmFear;
  else if (key === 'hope') n = c.hope.on;
  else if (key.startsWith('cards_')) n = [...c.loadout, ...c.vault].filter((d) => d.domain.toLowerCase() === key.slice(6)).length;
  else if (key === 'level') n = c.level;
  else if (key === 'proficiency') n = c.proficiency.on;
  else if (key === 'armor_available') n = Math.max(0, c.armorTrack.slots - c.armorTrack.on);
  else if (key === 'armor_score') n = derivedStat(c, 'armorSlots');
  else if (key === 'spellcast') n = c.traits.find((t) => t.spellcast)?.mod ?? 0;
  else if (key === 'total_spellcast') {
    const spellcast = c.traits.find(t => t.spellcast);
    n = spellcast ? traitTotal(c, spellcast.name) : 0;
  } else if (key === 'total_proficiency') n = derivedStat(c, 'proficiency');
  else if (key.startsWith('total_')) {
    const trait = c.traits.find(t => t.name.toLowerCase() === key.slice(6));
    n = trait ? traitTotal(c, trait.name) : 0;
  }
  else {
    const t = c.traits.find((x) => x.name.toLowerCase() === key);
    n = t ? t.mod : c.resources?.[m[2]] ?? Object.entries(c.resources ?? {}).find(([id]) => id.toLowerCase() === key)?.[1] ?? 0;
  }
  return sign * n;
}

function statTotal(c: CharacterSheet, ...stats: string[]): number {
  return sourceStats(c, stats).reduce((n, s) => n + s.value, 0);
}

/**
 * v2 operation stats folded into each v1 stat. Passive source-lifetime grants of HP/Stress slots fold into
 * `hpSlots`/`stressSlots`, and Armor slot grants into the Armor Score (the Armor track's capacity).
 */
const V2_STATS: Readonly<Record<string, readonly string[]>> = { hpSlots: ['hp'], stressSlots: ['stress'], armorScore: ['armorScore', 'armor'] };

/** Whether a source's automation is a v2 block (an own `rules` property, as in automation-v2/catalog.ts). */
function isV2Automation(automation: unknown): automation is V2Automation {
  return typeof automation === 'object' && automation !== null && Object.hasOwn(automation, 'rules');
}

/** Memoized derived-value work for one sheet while it cannot change (see `withDerivedValues`). */
interface DerivedScope { fold?: PassiveFoldSession }
const derivedScopes = new WeakMap<CharacterSheet, DerivedScope>();

/**
 * Runs a read-only derived-value computation with one memo scope for the sheet. Nested calls (a modifier reading
 * another derived stat, a breakdown reading several) share it; it ends with the outermost call, so the next call
 * after any sheet change starts fresh. `fn` must not change the sheet.
 */
export function withDerivedValues<T>(c: CharacterSheet, fn: (scope: DerivedScope) => T): T {
  const active = derivedScopes.get(c);
  if (active) return fn(active);
  const scope: DerivedScope = {};
  derivedScopes.set(c, scope);
  try { return fn(scope); } finally { derivedScopes.delete(c); }
}

/**
 * Each active source's contribution to the given stats: a v2 source's passive `modify`/`grant` operations (task M2: v1 modifiers
 * are no longer folded). A v2 source that cannot be evaluated contributes nothing and carries the problem.
 */
function sourceStats(c: CharacterSheet, stats: readonly string[]): StatSource[] {
  const sources = namedSources(c);
  const v2 = sources.flatMap(s => isV2Automation(s.auto) ? [s.auto] : []);
  const folded = v2.length ? withDerivedValues(c, scope => (scope.fold ??= passiveFoldSession(c))
    .values(v2, stats.flatMap(stat => V2_STATS[stat] ?? [stat]))) : undefined;
  return sources.map(s => {
    const v2Value = isV2Automation(s.auto) ? folded?.get(s.auto) : undefined;
    return { label: s.name, value: v2Value?.value ?? 0, ...(v2Value?.problem ? { problem: v2Value.problem } : {}) };
  });
}

export interface DerivedStats {
  evasion: number;
  armorSlots: number;
  major: number;
  severe: number;
  proficiency: number;
  loadoutMax: number;
}

/** One derived value; computing it reads only the modifiers of that value, so stats may depend on each other. */
export function derivedStat(c: CharacterSheet, stat: keyof DerivedStats): number {
  return withDerivedValues(c, () => derivedStatValue(c, stat));
}

function derivedStatValue(c: CharacterSheet, stat: keyof DerivedStats): number {
  const armor = c.activeArmor;
  switch (stat) {
    case 'evasion': return c.evasion + statTotal(c, 'evasion');
    case 'armorSlots': return Math.max(0, (armor?.score ?? unarmoredBase(c)?.score ?? 0) + statTotal(c, 'armorScore'));
    case 'major': {
      const unarmored = unarmoredBase(c);
      const base = armor ? (armor.major ?? armor.score + 4) : unarmored?.thresholds[0] ?? 0;
      return Math.max(0, base + c.level + statTotal(c, 'thresholds') + statTotal(c, 'majorThreshold'));
    }
    case 'severe': {
      const unarmored = unarmoredBase(c);
      const base = armor ? (armor.severe ?? armor.score * 2 + 7) : unarmored?.thresholds[1] ?? 0;
      return Math.max(0, base + (armor || unarmored ? c.level : c.level * 2) + statTotal(c, 'thresholds') + statTotal(c, 'severeThreshold'));
    }
    case 'proficiency': return Math.max(1, c.proficiency.on + statTotal(c, 'proficiency'));
    case 'loadoutMax': return Math.max(0, 5 + statTotal(c, 'loadoutMax'));
  }
}

/** Evasion, armor slots and damage thresholds from the equipped armor, level and all active modifiers. */
export function derivedStats(c: CharacterSheet): DerivedStats {
  return withDerivedValues(c, () => ({
    evasion: derivedStat(c, 'evasion'),
    armorSlots: derivedStat(c, 'armorSlots'),
    major: derivedStat(c, 'major'),
    severe: derivedStat(c, 'severe'),
    proficiency: derivedStat(c, 'proficiency'),
    loadoutMax: derivedStat(c, 'loadoutMax'),
  }));
}

/**
 * The Proficiency without the sheet's floor of 1 (never below 0): base plus modifiers. A v2 damage option with `outgoingDamage
 * minimumProficiency: 0` (task H1) scales by it.
 */
export function unflooredProficiency(c: CharacterSheet): number {
  return Math.max(0, c.proficiency.on + withDerivedValues(c, () => statTotal(c, 'proficiency')));
}

/**
 * A v2 source's declarations of one step type: the top-level steps of its unconditional passive rules (where the validator
 * allows weapon and loadout declarations such as `weaponProfile`, `weaponRestriction` and `unarmoredBase`).
 */
function passiveDeclarations<T extends V2Step['type']>(automation: unknown, type: T): Array<Extract<V2Step, { type: T }>> {
  if (!isV2Automation(automation)) return [];
  return automation.rules.flatMap(rule => rule.trigger.type === 'passive' && rule.condition === undefined
    ? rule.steps.filter((step): step is Extract<V2Step, { type: T }> => step.type === type) : []);
}

/** A loadout card's unarmored base (task L2c): its v2 `unarmoredBase` declaration (the validator allows one per source). */
function cardUnarmoredBase(automation: unknown): { score: number; trait: TraitName; thresholdsByTier: Record<string, [number, number]> } | undefined {
  const step = passiveDeclarations(automation, 'unarmoredBase')[0];
  return step && { score: step.score, trait: step.trait as TraitName, thresholdsByTier: step.thresholdsByTier as Record<string, [number, number]> };
}

function unarmoredBase(c: CharacterSheet): { name: string; score: number; thresholds: [number, number] } | undefined {
  if (c.activeArmor) return undefined;
  const source = activeCards(c).find(card => cardUnarmoredBase(card.automation));
  const base = cardUnarmoredBase(source?.automation);
  const thresholds = base?.thresholdsByTier[String(tierOf(c.level))];
  return source && base && thresholds
    ? { name: source.name, score: base.score + traitTotal(c, base.trait), thresholds }
    : undefined;
}

export interface StatSource {
  label: string;
  value: number;
  /** Set on breakdown rows of a v2 source whose passive modifiers could not be evaluated (value 0). */
  problem?: string;
}

/** Named sources of passive modifiers (equipped gear, features, loadout cards and active effects). */
function namedSources(c: CharacterSheet): Array<{ key: string; name: string; auto?: unknown; effect?: ActiveEffect; weapon?: CharacterSheet['activeWeapons'][number] }> {
  const effectAutomation = (e: ActiveEffect) => {
    const automation = (e as { automation?: unknown }).automation;
    return isV2Automation(automation) ? { auto: automation } : {};
  };
  return [
    ...(c.activeArmor ? [{ key: `armor:${c.activeArmor.name}`, name: c.activeArmor.name, auto: c.activeArmor.automation }] : []),
    ...activeWeapons(c).map((w) => ({ key: `weapon:${w.name}`, name: w.feature ? `${w.name} - ${w.feature.name}` : w.name, auto: w.automation, weapon: w })),
    ...activeFeatures(c).map((f) => ({ key: `feat:${f.name}`, name: f.name, auto: f.automation })),
    ...c.heritage.map((f) => ({ key: `feat:${f.name}`, name: f.name, auto: f.automation })),
    ...activeCards(c).map((d) => ({ key: c.loadout.some(card => card.borrowedCard?.card === d) ? `card:Copycat/${d.name}` : `card:${d.name}`, name: d.name, auto: d.automation })),
    ...c.inventory.filter((i) => i.qty > 0).map((i) => ({ key: `item:${i.name}`, name: i.name, auto: i.automation })),
    ...c.effects.map((e) => ({ key: `effect:${e.id}`, name: e.name, effect: e, ...effectAutomation(e) })),
  ];
}

/** Every non-zero contribution to the given stats, by source name. */
export function statSources(c: CharacterSheet, ...stats: string[]): StatSource[] {
  return withDerivedValues(c, () => sourceStats(c, stats)).filter(s => s.value).map(({ label, value }) => ({ label, value }));
}

/** Breakdown rows of v2 sources whose passive modifiers for these stats could not be evaluated. */
export function statProblems(c: CharacterSheet, ...stats: string[]): StatSource[] {
  return withDerivedValues(c, () => sourceStats(c, stats)).filter(s => s.problem).map(({ label, problem }) => ({ label, value: 0, problem }));
}

/** Where evasion, armor slots and the damage thresholds come from, base values first. */
export function statBreakdown(c: CharacterSheet): Record<'evasion' | 'armor' | 'major' | 'severe', StatSource[]> {
  return withDerivedValues(c, () => statBreakdownRows(c));
}

function statBreakdownRows(c: CharacterSheet): Record<'evasion' | 'armor' | 'major' | 'severe', StatSource[]> {
  const armor = c.activeArmor;
  const unarmored = unarmoredBase(c);
  const both = [...statSources(c, 'thresholds'), ...statProblems(c, 'thresholds')];
  const base = (label: string, value: number): StatSource[] => (value ? [{ label, value }] : []);
  const manualEvasion = c.effects.find(isManualOverride)?.manualChanges?.evasion ?? 0;
  return {
    evasion: [{ label: c.className ? `${c.className} base (with level-ups)` : 'Base', value: c.evasion - manualEvasion },
      ...base('Manual override', manualEvasion), ...statSources(c, 'evasion'), ...statProblems(c, 'evasion')],
    armor: [...(armor ? [{ label: armor.name, value: armor.score }] : unarmored ? [{ label: unarmored.name, value: unarmored.score }] : []), ...statSources(c, 'armorScore'), ...statProblems(c, 'armorScore')],
    major: [...base(armor?.name ?? unarmored?.name ?? 'No armor', armor ? (armor.major ?? armor.score + 4) : unarmored?.thresholds[0] ?? 0), { label: `Level ${c.level}`, value: c.level }, ...both, ...statSources(c, 'majorThreshold'), ...statProblems(c, 'majorThreshold')],
    severe: [...base(armor?.name ?? unarmored?.name ?? 'No armor', armor ? (armor.severe ?? armor.score * 2 + 7) : unarmored?.thresholds[1] ?? 0), { label: armor || unarmored ? `Level ${c.level}` : `Level ${c.level} x2`, value: armor || unarmored ? c.level : c.level * 2 }, ...both, ...statSources(c, 'severeThreshold'), ...statProblems(c, 'severeThreshold')],
  };
}

export function traitTotal(c: CharacterSheet, name: TraitName): number {
  const base = c.traits.find((t) => t.name === name)?.mod ?? 0;
  return base + withDerivedValues(c, () => statTotal(c, `trait.${name}`, 'traits'));
}

/** Keeps the pip tracks consistent with derived values (armor slots follow the equipped armor). */
export function syncDerived(c: CharacterSheet): DerivedStats {
  migrateVitality(c);
  syncCompanion(c);
  syncEffectDependencies(c);
  syncDeathState(c);
  syncGeneratedWeapon(c);
  syncResources(c);
  reconcileCapacity(c);
  const d = derivedStats(c);
  c.armorTrack.slots = Math.min(c.armorTrack.total, d.armorSlots);
  c.armorTrack.on = Math.min(c.armorTrack.on, c.armorTrack.slots);
  return d;
}

/** Applies hpSlots/stressSlots modifiers as a tracked delta so expiry restores the exact base capacity. */
function reconcileCapacity(c: CharacterSheet): void {
  for (const kind of ['hp', 'stress'] as const) {
    const applied = c.capacityApplied?.[kind] ?? 0;
    const delta = statTotal(c, `${kind}Slots`) - applied;
    if (!delta) continue;
    const track = c[kind];
    const floor = kind === 'hp' ? Math.max(1, hpHealingFloor(c)) : 1;
    const target = Math.max(Math.min(floor, track.slots), Math.min(track.total, track.slots + delta));
    c.capacityApplied = { hp: c.capacityApplied?.hp ?? 0, stress: c.capacityApplied?.stress ?? 0 };
    c.capacityApplied[kind] = applied + (target - track.slots);
    track.slots = target;
    track.on = Math.min(track.on, track.slots);
    if (!c.capacityApplied.hp && !c.capacityApplied.stress) delete c.capacityApplied;
  }
}

export type ManualStat = 'hp' | 'stress' | 'proficiency' | 'evasion' | `trait.${TraitName}`;
export const MANUAL_OVERRIDE_SOURCE = 'manual:armor-slots';

export function isManualOverride(effect: ActiveEffect): boolean {
  return effect.source === MANUAL_OVERRIDE_SOURCE;
}

let manualCounter = 0;

/**
 * The sheet's Manual override, created on first use as a v2 effect instance (task M2), in the shape `convertV1EffectInstance`
 * gives a converted one (task Q3): its Armor adjustment is a passive `modify`, its recorded edits stay in `manualChanges`.
 */
function manualOverride(c: CharacterSheet): ActiveEffect {
  const existing = c.effects.find(isManualOverride);
  if (existing) return existing;
  const effect = { id: `e${Date.now().toString(36)}${manualCounter++}`, key: 'Manual override', name: 'Manual override', kind: 'buff',
    stacking: 'replaceKey', automation: { rules: [] }, until: 'manual', source: MANUAL_OVERRIDE_SOURCE } as unknown as ActiveEffect;
  c.effects.push(effect);
  return effect;
}

type ManualRules = { rules: Array<{ id: string; trigger: { type: string }; steps: Array<{ type: string; stat?: unknown; value?: unknown }> }> };

/** The Manual override's Armor adjustment: the passive `modify` of armorScore of its v2 automation. */
function manualArmor(effect: ActiveEffect): number {
  const automation = (effect as { automation?: ManualRules }).automation;
  return (automation?.rules ?? []).flatMap(rule => rule.trigger.type === 'passive' ? rule.steps : [])
    .filter(step => step.type === 'modify' && step.stat === 'armorScore').reduce((sum, step) => sum + Number(step.value), 0);
}

/** Sets the Manual override's Armor adjustment (a new automation object, so nothing cached for the previous one is reused). */
function setManualArmor(effect: ActiveEffect, value: number): void {
  (effect as { automation?: unknown }).automation = { rules: value ? [{ id: 'modifiers-0', trigger: { type: 'passive' },
    steps: [{ type: 'modify', stat: 'armorScore', value }] }] : [] };
}

function updateManualOverride(c: CharacterSheet, effect: ActiveEffect): void {
  const changes = Object.entries(effect.manualChanges ?? {}).filter(([, value]) => value);
  const armor = manualArmor(effect);
  const rows = [...changes.map(([key, value]) => `${key.startsWith('trait.') ? `${key.slice(6)} base trait` : key === 'hp' ? 'HP slots' : key === 'stress' ? 'Stress slots' : key === 'evasion' ? 'Evasion' : 'Proficiency'}: ${signed(value!)}`),
    ...(armor ? [`Armor slots: ${signed(armor)}`] : [])];
  effect.name = 'Manual override';
  effect.kind = 'buff';
  effect.until = 'manual';
  effect.text = rows.join('\n');
  if (!rows.length) c.effects = c.effects.filter(item => item !== effect);
}

function manualBase(c: CharacterSheet, stat: ManualStat): number {
  if (stat === 'hp' || stat === 'stress') return c[stat].slots;
  if (stat === 'proficiency') return c.proficiency.on;
  if (stat === 'evasion') return c.evasion;
  return c.traits.find(trait => `trait.${trait.name}` === stat)!.mod;
}

function writeManualBase(c: CharacterSheet, stat: ManualStat, value: number): void {
  if (stat === 'hp' || stat === 'stress') {
    const track = c[stat];
    track.slots = Math.max(stat === 'hp' ? hpHealingFloor(c) : 0, Math.min(track.total, value));
    track.on = Math.min(track.on, track.slots);
  } else if (stat === 'proficiency') c.proficiency.on = Math.max(0, Math.min(c.proficiency.slots, value));
  else if (stat === 'evasion') c.evasion = value;
  else c.traits.find(trait => `trait.${trait.name}` === stat)!.mod = value;
}

export function setManualStat(c: CharacterSheet, stat: ManualStat, value: number): void {
  const previous = manualBase(c, stat);
  writeManualBase(c, stat, value);
  const change = manualBase(c, stat) - previous;
  if (!change) return;
  const effect = manualOverride(c);
  effect.manualChanges ??= {};
  effect.manualChanges[stat] = (effect.manualChanges[stat] ?? 0) + change;
  if (!effect.manualChanges[stat]) delete effect.manualChanges[stat];
  updateManualOverride(c, effect);
}

export function removeManualOverride(c: CharacterSheet, effect: ActiveEffect): void {
  if (!isManualOverride(effect) || !c.effects.includes(effect)) return;
  for (const [stat, adjustment] of Object.entries(effect.manualChanges ?? {}) as Array<[ManualStat, number]>)
    writeManualBase(c, stat, manualBase(c, stat) - adjustment);
  c.effects = c.effects.filter(item => item !== effect);
  syncDerived(c);
}

/** Manual Armor capacity stays additive to equipment and buffs, including on older hosts. */
export function setTrackSlots(c: CharacterSheet, kind: 'hp' | 'stress' | 'armor', slots: number): void {
  const track = kind === 'armor' ? c.armorTrack : c[kind];
  const floor = kind === 'hp' ? hpHealingFloor(c) : 0;
  slots = Math.max(floor, Math.min(track.total, slots));
  if (kind === 'armor') {
    const effect = manualOverride(c);
    setManualArmor(effect, 0);
    setManualArmor(effect, slots - derivedStats(c).armorSlots);
    updateManualOverride(c, effect);
    syncDerived(c);
  } else setManualStat(c, kind, slots);
}

export interface RollBonus {
  value: number;
  dice: string[];
  names: string[];
  contributions: RollContribution[];
  /** v2 sources whose passive roll modifiers could not be evaluated; they contribute nothing and are shown to the roller. */
  problems?: Array<{ label: string; problem: string }>;
}

export function rollTargets(targets: string[], reaction: boolean): string[] {
  return [reaction ? 'reaction' : 'action', ...targets.filter((target) => target !== 'action' && target !== 'reaction')];
}

/** Collects roll modifiers matching any of the targets (for example ['attack', 'trait:Finesse']). */
export function rollBonus(c: CharacterSheet, targets: string[], weapon?: CharacterSheet['activeWeapons'][number], _withConsumables = true,
  event?: Pick<SheetRollInput, 'tags' | 'rollSource'>): RollBonus {
  const out: RollBonus = { value: 0, dice: [], names: [], contributions: [] };
  const add = (name: string, v: number, dice: string | undefined, key: string) => {
    out.value += v;
    if (dice) out.dice.push(dice);
    out.names.push(`${name} ${dice ? signedDice(dice) : v >= 0 ? `+${v}` : v}`);
    out.contributions.push({ label: name.slice(0, 120), expression: `${v}${dice ? signedDice(dice) : ''}`,
      rollSource: rollSourceFor(c, key) });
  };
  const sources = namedSources(c);
  // v2 passive roll modifiers of every active source, evaluated for this roll with the same fold session as stats.
  const v2 = sources.flatMap(s => isV2Automation(s.auto) ? [s.auto] : []);
  const folded = v2.length ? withDerivedValues(c, () => {
    const roll = sheetRollEvent(c, { tags: event?.tags ?? targets, ...weapon && { weapon }, ...event?.rollSource && { rollSource: event.rollSource } });
    return passiveRollModifierValues(c, v2, roll.roll, roll.meta);
  }) : undefined;
  const takeV2 = (s: { name: string; key: string; auto?: unknown }) => {
    const value = isV2Automation(s.auto) ? folded?.get(s.auto) : undefined;
    if (value?.problem) (out.problems ??= []).push({ label: s.name, problem: value.problem });
    for (const term of value?.terms ?? []) add(s.name, term.value, term.dice, s.key);
  };
  // Active effects first, then equipped gear, features, heritage, cards and items (the order v1 listed contributions in).
  for (const s of sources) if (s.effect) takeV2(s);
  for (const s of sources) if (!s.effect) takeV2(s);
  return out;
}

/** Alternate statistics and attack-linked die changes are copies of the equipped weapon with the same name and slot. */
export function sameWeapon(a: Weapon | undefined, b: Weapon | undefined): boolean {
  return !!a && !!b && (a === b || a.name === b.name && a.slot === b.slot);
}

/** A weapon's alternate statistics: the `weaponProfile` declarations of its v2 automation (Versatile). */
export function weaponProfiles(w: Weapon): WeaponProfile[] {
  return passiveDeclarations(w.automation, 'weaponProfile').map(step => ({ label: step.label, trait: step.trait as TraitName,
    range: step.range, damage: diceText(step.damage), ...step.damageType && { damageType: step.damageType } }));
}

/** Weapon damage text of a literal v2 dice value (`{count: 1, sides: 8, bonus: 3}` is `d8+3`). */
function diceText(dice: { count: unknown; sides: unknown; bonus?: unknown }): string {
  const count = Number(dice.count), bonus = Number(dice.bonus ?? 0);
  return `${count === 1 ? '' : count}d${Number(dice.sides)}${bonus > 0 ? `+${bonus}` : bonus < 0 ? bonus : ''}`;
}

/** The weapon as used with one of its alternate statistics; unknown labels return the weapon itself. */
export function weaponWithProfile(w: Weapon, label?: string): Weapon {
  const profile = label ? weaponProfiles(w).find(p => p.label === label) : undefined;
  return profile ? { ...w, trait: profile.trait, range: profile.range, damage: profile.damage,
    damageType: profile.damageType ?? w.damageType, profile: profile.label } : w;
}

/** Why the weapon cannot attack right now: the host's Unloaded effect (Reloading), a v2 `weaponRestriction` (Pompous). */
export function weaponAttackBlocker(c: CharacterSheet, w: Weapon): string | null {
  const unloaded = c.effects.find(e => e.unloadedWeapon === w.name);
  if (unloaded) return `${w.name} is unloaded. Reload it first (Effects or the weapon's Reload button).`;
  for (const requirement of passiveDeclarations(w.automation, 'weaponRestriction')) {
    const value = traitTotal(c, requirement.trait as TraitName);
    if (requirement.max !== undefined && value > requirement.max) return `Requires ${requirement.trait} ${signed(requirement.max)} or lower (currently ${signed(value)}).`;
    if (requirement.min !== undefined && value < requirement.min) return `Requires ${requirement.trait} ${signed(requirement.min)} or higher (currently ${signed(value)}).`;
  }
  return null;
}

/**
 * The sheet order of roll sources (equipped armor, weapons, features, heritage, cards, items with quantity, then effects): the
 * order a roll lists its v2 options and contributions in. A source listed twice matches its own automation first.
 */
export function rollOptionSourceIndex(c: CharacterSheet, _targets: readonly string[], candidate: { key: string; automation?: object }): number {
  const sources: Array<{ key: string; auto?: unknown }> = [
    ...(c.activeArmor ? [{ key: `armor:${c.activeArmor.name}`, auto: c.activeArmor.automation }] : []),
    ...activeWeapons(c).map(w => ({ key: `weapon:${w.name}`, auto: w.automation })),
    ...activeFeatures(c).map(f => ({ key: `feat:${f.name}`, auto: f.automation })),
    ...c.heritage.map(f => ({ key: `feat:${f.name}`, auto: f.automation })),
    ...activeCardSources(c),
    ...c.inventory.filter(i => i.qty > 0).map(i => ({ key: `item:${i.name}`, auto: i.automation })),
    ...c.effects.filter(e => actorAutomationAvailable(e.sourceActorId)).map(e => ({ key: `effect:${e.id}`, auto: (e as { automation?: unknown }).automation })),
  ];
  const key = candidate.key.replace(/:roll:[^:]+$/, '');
  const exact = sources.findIndex(source => source.key === key && source.auto !== undefined && source.auto === candidate.automation);
  if (exact >= 0) return exact;
  const fallback = sources.findIndex(source => source.key === key);
  return fallback < 0 ? Number.MAX_SAFE_INTEGER : fallback;
}

export function featureRollOrigin(c: CharacterSheet, f: Feature): string {
  if (f.source === 'Hope feature') return c.className || f.source;
  const multiclass = /^Multiclass (.+?) - (?:class feature|(.+) (?:foundation|specialization|mastery))$/.exec(f.source);
  if (multiclass) return multiclass[2] || multiclass[1];
  const origin = f.source.replace(/^(?:Ancestry|Community|Transformation|Class feature|Creation|Subclass (?:foundation|specialization|mastery)) - /, '');
  return f.source.startsWith('Ancestry - ') ? origin.replace(/ \((?:first|second)\)$/, '') : origin;
}

/** Variables available to action texts. Undefined values leave their placeholder literal. */
export function actionTextVars(parts: { actor?: string; source?: string; origin?: string; action?: Pick<ActionDef, 'label' | 'toggleEffect' | 'endEffect' | 'selectedAmount' | 'actionRoll'> & { dice?: string } }): TextVars {
  const action = parts.action;
  return { actor: parts.actor, source: parts.source, origin: parts.origin, label: action?.label,
    amount: action?.selectedAmount, dice: action?.dice, effect: action?.toggleEffect?.name ?? action?.endEffect };
}

/** Roll-dialog / mitigation row parts: the bold feature name and the short description shown after it. */
export function optionRowParts(s: { source: string; origin?: string; option: { label: string; texts?: ActionTexts } }): { name: string; text: string } {
  const vars = actionTextVars({ source: s.source, origin: s.origin, action: s.option as Pick<ActionDef, 'label'> });
  const { name, option } = s.option.texts ?? {};
  return { name: name ? formatText(name, vars) : s.source, text: option ? formatText(option, vars) : s.option.label };
}

/** Sheet/chat button text: the configured template (or the default) followed by the automatic cost. */
export function actionButtonText(template: string | undefined, fallback: string, vars: TextVars, cost: string): string {
  const text = template ? formatText(template, vars) : fallback;
  return cost ? `${text} (${cost})` : text;
}

/** Disabled-button tooltip: the configured prefix followed by the specific blocker. */
export function blockedTitle(action: ActionDef, blocker: string, vars: TextVars): string {
  return action.texts?.blocked ? `${formatText(action.texts.blocked, vars)} ${blocker}`.trim() : blocker;
}

export function sourceActionLabel(origin: string | undefined, source: string, action: string): string {
  const parts: string[] = [];
  for (const name of [origin, source, action]
    .filter((name): name is string => !!name?.trim())
    .map((name) => name.trim())) {
    const previous = parts[parts.length - 1];
    if (previous === name) continue;
    if (previous && [' (', ':', ' - '].some(suffix => name.startsWith(previous + suffix))) {
      parts[parts.length - 1] = name;
    } else {
      parts.push(name);
    }
  }
  return parts.join(' - ');
}

/** Doubles the damage roll for the applied labels of the selected v2 doubling options (`outgoingDamage multiplier: 2`). */
export function damageRollFormula(expression: string, contributions: RollContribution[],
  doubling: readonly string[] = []): { expression: string; contributions: RollContribution[] } {
  if (!doubling.length) return { expression, contributions };
  const notes = doubling.map(label => ({ label, impact: 'Double the rolled damage total' }));
  return {
    expression: `(${expression})*2`,
    contributions: contributions.map((part) => ({ ...part, expression: `(${part.expression})*2`, notes: [...(part.notes ?? []), ...notes] })),
  };
}

/** Replace one positive die with its maximum without rolling it. */
export function maximizeDamageDie(expression: string, index: number): string {
  let offset = 0;
  let changed = false;
  const result = expression.replace(/([+-]?)(\d*)d(\d+)(?:kh(\d+))?/gi, (term, sign: string, countText: string, sidesText: string, keptText: string | undefined) => {
    const count = Number(countText || 1), sides = Number(sidesText), kept = keptText ? Number(keptText) : count;
    const selected = index >= offset && index < offset + count;
    offset += count;
    if (!selected) return term;
    if (sign === '-' || kept < 1) throw new Error('This damage die cannot be maximized.');
    changed = true;
    const remaining = count - 1;
    const keptRemaining = kept - 1;
    return `${sign}${remaining ? `${remaining}d${sides}${keptRemaining < remaining ? `kh${keptRemaining}` : ''}+` : ''}${sides}`;
  });
  if (!changed) throw new Error('Choose an available damage die.');
  return result;
}

export function maximizableDamageDice(expression: string): Array<{ index: number; sides: number }> {
  const dice: Array<{ index: number; sides: number }> = [];
  let offset = 0;
  for (const match of expression.matchAll(/([+-]?)(\d*)d(\d+)(?:kh(\d+))?/gi)) {
    const count = Number(match[2] || 1), sides = Number(match[3]), kept = match[4] ? Number(match[4]) : count;
    if (match[1] !== '-' && kept > 0) {
      for (let i = 0; i < count; i++) dice.push({ index: offset + i, sides });
    }
    offset += count;
  }
  return dice;
}

export function signedDice(dice: string): string {
  const negative = dice.startsWith('-');
  const unsigned = negative ? dice.slice(1) : dice;
  return `${negative ? '-' : '+'}${unsigned.startsWith('d') ? `1${unsigned}` : unsigned}`;
}

/** A v2 roll option's Experience cost replacement (Adept: Stress instead of Hope, a multiplied modifier). */
export type ExperienceCost = NonNullable<RollOption['experience']>;

/** Roll tag of a roll that used one of the character's own Experiences (not a companion's), read by `on: "experience"` triggers. */
export const EXPERIENCE_ROLL_TAG = 'experience';

export function experienceResource(replacements: readonly ExperienceCost[] = []): 'hope' | 'stress' {
  return replacements[0]?.resource ?? 'hope';
}

export function experienceModifier(mod: number, replacements: readonly ExperienceCost[] = []): number {
  return mod * (replacements[0]?.multiplier ?? 1);
}

/**
 * Why the roll's own costs cannot be paid: the Experience spend (1 Hope, or Stress with a replacement) plus the track costs of
 * the selected v2 options; null when they can.
 */
export function rollCostBlocker(c: CharacterSheet, costs: Readonly<Record<string, number>>, experience: boolean,
  replacements: readonly ExperienceCost[] = []): string | null {
  if (replacements.length && !experience) return 'Select an Experience to use Adept';
  if (replacements.length > 1) return 'Choose only one Experience cost replacement';
  const total: Record<string, number> = { ...costs };
  if (experience) total[experienceResource(replacements)] = (total[experienceResource(replacements)] ?? 0) + 1;
  for (const [res, n] of Object.entries(total)) {
    if (!Number.isFinite(n) || n < 0) return `Invalid ${res} cost`;
    const t = res === 'hp' ? c.hp : res === 'stress' ? c.stress : res === 'hope' ? c.hope : res === 'armor' ? c.armorTrack : undefined;
    if (!t) continue;
    if (res === 'hope' ? t.on < n : t.on + n > t.slots) return res === 'hope' ? 'Not enough Hope' : `Not enough free ${res === 'armor' ? 'Armor Slots' : res.toUpperCase()}`;
  }
  return null;
}

/** Pays the Experience spend of a roll once it was sent (1 Hope, or 1 Stress with a replacement), unless it was refunded. */
export function payExperience(c: CharacterSheet, replacements: readonly ExperienceCost[] = []): void {
  if (experienceResource(replacements) === 'stress') c.stress.on++;
  else c.hope.on--;
}

export function experienceRefundResult(name: string, rule: { dice: string; min: number },
  roll: DiceRoll = rollLocal, additional: readonly ExperienceCost[] = []):
  { refunded: boolean; contribution: RollContribution } {
  const result = roll(rule.dice);
  const refunded = result >= rule.min;
  const resource = experienceResource(additional) === 'stress' ? 'Stress' : 'Hope';
  return { refunded, contribution: {
    label: `${name}: ${rule.dice} = ${result}`.slice(0, 120), expression: '0',
    notes: [{ label: 'Experience cost', impact: refunded ? `1 ${resource} refunded` : `1 ${resource} spent` }],
  } };
}

export function traitContributions(c: CharacterSheet, name: TraitName): RollContribution[] {
  return [
    { label: `${name} trait`, expression: String(c.traits.find((t) => t.name === name)?.mod ?? 0) },
    ...statSources(c, `trait.${name}`, 'traits').map((s) => ({ label: s.label.slice(0, 120), expression: String(s.value) })),
  ];
}

export function damageContributions(c: CharacterSheet, weapon: CharacterSheet['activeWeapons'][number], bonus: RollBonus, proficiencyBonus = 0, extra: readonly ExtraDamagePool[] = []): RollContribution[] {
  const label = weapon.generated === 'feature' ? damageRollLabel(weapon.name) : `${weapon.name} damage`;
  const proficiency = derivedStats(c).proficiency + proficiencyBonus;
  const pool = damagePool(weapon, extra);
  const applies = (p: ExtraDamagePool) => !p.proficiencyOnly || !weapon.fixedDice;
  const own = featureWeaponPool(weapon);
  const additions = !pool?.dropLowest && /^(?:\d*d\d+\+)*\d*d\d+(?:[+-]\d+)?$/i.test(weapon.damage.replace(/\s/g, '')) ? [
    ...(own?.extraDice ? [{ label: weapon.feature?.name ?? weapon.name, count: own.extraDice, rollSource: rollSourceFor(c, `weapon:${weapon.name}`) }] : []),
    ...extra.filter(p => p.extraDice && applies(p)).map(p => ({ label: p.label, count: p.extraDice, rollSource: p.rollSource })),
  ] : [];
  const base = damageExpression(weapon.damage, proficiency, { ...bonus, value: 0, dice: [] },
    additions.length ? { ...pool!, extraDice: 0 } : pool, weapon.fixedDice);
  const parts = /^((?:\d+d\d+(?:kh\d+)?\+)*\d+d\d+(?:kh\d+)?)([+-]\d+)?$/i.exec(base);
  const sources = statSources(c, 'proficiency');
  const raw = c.proficiency.on + sources.reduce((n, s) => n + s.value, 0);
  const diceCount = (n: number) => `${n >= 0 ? '+' : ''}${n} ${Math.abs(n) === 1 ? 'die' : 'dice'}`;
  const notes = [
    { label: 'Base Proficiency', impact: `${c.proficiency.on} dice` },
    ...(proficiencyBonus ? [{ label: 'Attack-linked Proficiency', impact: diceCount(proficiencyBonus) }] : []),
    ...sources.map((s) => ({ label: s.label.slice(0, 120), impact: diceCount(s.value) })),
    ...extra.filter(p => !additions.length && applies(p) && (p.extraDice || p.dropLowest)).map(p => ({
      label: p.label.slice(0, 120), impact: `Each pool: roll ${p.extraDice} extra; discard ${p.dropLowest} lowest`,
    })),
    ...(raw < 1 ? [{ label: 'Minimum Proficiency', impact: diceCount(1 - raw) }] : []),
    ...(weapon.profile ? [{ label: weapon.profile, impact: `Alternate statistics: ${weapon.trait}, ${weapon.range}, ${weapon.damage}`.slice(0, 120) }] : []),
    ...(weapon.dieOverride ? [{ label: 'Attack option', impact: `d${weapon.dieOverride} damage dice for this attack` }] : []),
  ];
  return [
    { label: `${label} (Proficiency ${proficiency})`.slice(0, 120), expression: parts?.[1] ?? base, rollSource: rollSourceFor(c, `weapon:${weapon.name}`), notes },
    ...(parts?.[2] ? [{ label: `${label} bonus`.slice(0, 120), expression: parts[2], rollSource: rollSourceFor(c, `weapon:${weapon.name}`) }] : []),
    ...additions.map(addition => ({
      label: addition.label.slice(0, 120),
      expression: [...weapon.damage.matchAll(/\d*d(\d+)/gi)].map(match => `${addition.count}d${match[1]}`).join('+'),
      rollSource: addition.rollSource,
    })),
    ...bonus.contributions,
  ];
}

export type RestKind = 'short' | 'long';

/** Expires effects and refreshes limited-use abilities for a rest. */
/** Returns the report lines of the effect.expired consequences of the v2 effects the rest ended (task G3h). */
export function applyRest(c: CharacterSheet, kind: RestKind, keep?: ReadonlySet<string>): string[] {
  for (const card of [...c.loadout, ...c.vault]) clearBorrowedCard(c, card);
  if (kind === 'long') returnCompanion(c);
  syncResources(c);
  // v2 resources' `loss` first: before the rest ends effects (Wild Surge's zeroing, effect.expired consequences).
  if (kind === 'long') applyPeriodResourceResets(c, new Set(), true);
  const expiring: Until[] = kind === 'long' ? ['rest', 'shortRest', 'longRest', 'scene'] : ['shortRest', 'rest', 'scene'];
  // Task G3h: the v2 effects this rest ends by their duration run their effect.expired consequences first, as v1 Wild Surge did.
  // Task RD1: effects the rest itself created (`keep`, a rest move's) last until the next rest: neither expired nor ended now.
  const reports = expireForRest(c, expiring, keep);
  c.effects = c.effects.filter((e) => keep?.has(e.id) || !expiring.includes(e.until ?? 'manual'));
  reconcileCapacity(c);
  // v2 sources: their resources' `reset`, then their counters.
  const periods = resetPeriods(kind === 'long' ? 'longRest' : 'shortRest');
  applyPeriodResourceResets(c, periods, false);
  resetAutomationCounters(c, periods);
  // The saved `usage` entries of the refreshed periods go too: a migrated sheet keeps them, and the state sync seeds v2 counters
  // from them (automation-state.ts), so a left entry would spend the refreshed counter again (the host clears them alike).
  for (const key of Object.keys(c.usage)) {
    const per = c.usage[key].per;
    if (per === 'shortRest' || per === 'rest' || per === 'scene' || (kind === 'long' && per === 'longRest')) delete c.usage[key];
  }
  return reports;
}

/** Player-facing reason an exhausted limited-use ability is blocked. */
export function noUsesLeftText(per: NonNullable<Automation['uses']>['per'] | undefined): string {
  return per === 'session' ? 'No uses left this session' : per === 'scene' ? 'No uses left this scene' : 'No uses left until a rest';
}

export function costText(cost?: ActionDef['cost'], c?: CharacterSheet): string {
  if (!cost) return '';
  const parts: string[] = [];
  const labels: Record<string, string> = { hope: 'Hope', stress: 'Stress', armor: 'Armor Slot', hp: 'HP', gold: 'gold coins' };
  for (const [res, value] of Object.entries(cost)) {
    if (value === undefined) continue;
    const n = c ? evalValue(value, c) : value;
    if (n) parts.push(`${n} ${labels[res] ?? res}`);
  }
  return parts.join(', ');
}

export type DiceRoll = (expression: string, clearingResource?: string) => number;

/** Default local dice roller for expressions such as "1d4+1". */
export const rollLocal: DiceRoll = (expression) => {
  let total = 0;
  for (const m of expression.toLowerCase().replace(/\s/g, '').matchAll(/([+-]?)(?:(\d*)d(\d+)|(\d+))/g)) {
    const sign = m[1] === '-' ? -1 : 1;
    if (m[3]) {
      const count = m[2] ? Number(m[2]) : 1;
      for (let i = 0; i < count; i++) total += sign * (1 + Math.floor(Math.random() * Number(m[3])));
    } else total += sign * Number(m[4]);
  }
  return total;
};

/** A weapon's damage dice pool: the v2 `damageRules` that apply to it (`ExtraDamagePool`) and a feature weapon's own extra dice. */
export interface DamagePool { extraDice: number; dropLowest: number; maximumOnes?: boolean; proficiencyOnly?: boolean;
  /** Host damage rule: damage dice showing 1 count as this value (Serrated 8, Self-Correcting 6). */
  onesAs?: number;
  /** Host damage rule: roll one die of this size for each kept damage die showing 1 and add it (Rampage d10). */
  onesBonus?: number;
  /** Host damage rule: each maximum face rolls one more die; `repeat` lets the new dice trigger again (Brutal/Recursive). */
  explode?: 'once' | 'repeat';
  /** Feature name shown in the damage breakdown for the host rules. */
  label?: string }

/** Parses a weapon damage string like "d8+1" or "1d10+2" against the proficiency (dice count). */
export function damageExpression(damage: string, proficiency: number, extra: RollBonus, pool?: DamagePool, fixed = false): string {
  let e = damage.replace(/\s/g, '');
  if (/^(?:\d*d\d+\+)*\d*d\d+(?:[+-]\d+)?$/i.test(e)) {
    e = e.replace(/(\d*)d(\d+)/gi, (_term, count: string, sides: string) => {
      const n = (fixed ? Number(count || 1) : proficiency) + (pool?.extraDice ?? 0);
      return `${n}d${sides}${pool?.dropLowest ? `kh${n - pool.dropLowest}` : ''}`;
    });
  }
  if (extra.value) e += extra.value > 0 ? `+${extra.value}` : `${extra.value}`;
  for (const d of extra.dice) e += signedDice(d);
  return e;
}

/** A damage pool contributed by another automation format (v2 `damageRules`), labelled for the breakdown. */
export type ExtraDamagePool = DamagePool & { label: string; rollSource?: RollSource };

/**
 * The extra dice of a feature weapon the sheet builds for a v2 `requestDamage` (`generated: "feature"`, an in-memory weapon that is
 * never saved): its `featureExtraDice` ride on the built weapon.
 */
function featureWeaponPool(weapon: Weapon): DamagePool | undefined {
  return weapon.generated === 'feature' && weapon.featureExtraDice ? { extraDice: weapon.featureExtraDice, dropLowest: 0 } : undefined;
}

/** The weapon's combined damage pool: a feature weapon's own extra dice and the v2 `damageRules` pools that apply to it (`extra`). */
export function damagePool(weapon: CharacterSheet['activeWeapons'][number], extra: readonly ExtraDamagePool[] = []): DamagePool | undefined {
  const own = featureWeaponPool(weapon);
  const pools = [...own ? [own] : [], ...extra].filter(p => !p.proficiencyOnly || !weapon.fixedDice);
  if (!pools.length) return undefined;
  const rule = pools.find(p => p.onesAs || p.explode || p.onesBonus);
  return { extraDice: pools.reduce((n, p) => n + (p.extraDice ?? 0), 0), dropLowest: pools.reduce((n, p) => n + (p.dropLowest ?? 0), 0),
    maximumOnes: pools.some(p => p.maximumOnes),
    ...(rule?.onesAs ? { onesAs: rule.onesAs } : {}),
    ...(pools.some(p => p.onesBonus) ? { onesBonus: Math.max(...pools.map(p => p.onesBonus ?? 0)) } : {}),
    ...(pools.some(p => p.explode) ? { explode: pools.some(p => p.explode === 'repeat') ? 'repeat' as const : 'once' as const } : {}),
    ...(rule?.label ? { label: rule.label } : {}) };
}

/** Host-applied damage dice rules of the weapon's damage pool, sent with the damage roll. */
export function weaponDamageRules(_c: CharacterSheet, weapon: Weapon, extra: readonly ExtraDamagePool[] = []): { onesAs?: number; onesBonus?: number; explode?: 'once' | 'repeat'; label?: string } | undefined {
  const pool = damagePool(weapon, extra);
  if (!pool?.onesAs && !pool?.explode && !pool?.onesBonus) return undefined;
  return { ...(pool.onesAs ? { onesAs: pool.onesAs } : {}), ...(pool.onesBonus ? { onesBonus: pool.onesBonus } : {}),
    ...(pool.explode ? { explode: pool.explode } : {}),
    label: (pool.label ?? weapon.feature?.name ?? weapon.name).slice(0, 60) };
}

/** Extra damage of a critical hit: the maximum result of the (kept) damage dice, never the modifiers. */
export function criticalBonus(expression: string): number {
  let sum = 0;
  for (const m of expression.matchAll(/(?:^|\+)(\d+)d(\d+)(?:kh(\d+))?/gi)) sum += Number(m[3] ?? m[1]) * Number(m[2]);
  return sum;
}

/** True when a spell's text asks the player to make a Spellcast Roll (not merely mentions one). */
export function asksSpellcastRoll(text: string): boolean {
  return /\b(make|makes|made|roll|rolls|cast)\b[^.]{0,40}spellcast roll/i.test(text);
}

export function isTrait(name: string): name is TraitName {
  return TRAIT_SET.has(name);
}

export interface RollContext {
  damageSource?: string;
  dice?: number[];
  deathrun?: { effectId: string; count: number };
  resourceOnes?: string[];
  /** Comma separated roll targets of the original roll, for example `attack,trait:Agility,action`. */
  source: string;
  hope: number;
  fear: number;
  total: number;
  outcome?: 'hope' | 'fear';
  weapon?: string;
  kind?: 'duality' | 'damage';
  difficulty?: number;
}

