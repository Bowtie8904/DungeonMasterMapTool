// Automation engine for the dmmap-daggerheart data format (see docs/DAGGERHEART_DATA.md).
// Pure functions over the CharacterSheet so they can be unit-tested without a DOM.

import { Advantage, CharacterSheet, Feature, Weapon, TraitName, TRAIT_ORDER, signed, tierOf } from './data';
import type { AdvantageDie } from './data';
import type { RollContribution, RollSource } from '../protocol';
import type { MitigationOption } from './damage';
import { hpHealingFloor, syncDeathState } from './death';
import { syncGeneratedWeapon } from './generated-weapon';
import { clearCompanionStress, companionAvailable, companionFeatures, companionWeapon, returnCompanion, syncCompanion } from './companion';
import type { CompanionRules } from './companion';
import { activeCards, activeCardSources, actorAutomationAvailable, clearBorrowedCard } from './copycat';
import { applyPeriodResourceResets, materializeSharedPools, passiveFoldSession, passiveRollModifierValues, type PassiveFoldSession } from '../automation-v2/dispatch';
import { armorCleared, expireForRest, queueLifecycleReports, settleEffects } from '../automation-v2/lifecycle';
import { counterMaxima } from '../automation-v2/runtime';
import { resetAutomationCounters, resetPeriods } from './automation-state';
import type { Automation as V2Automation } from '../automation-v2/schema';
import { sheetRollEvent, type SheetRollInput } from './sheet-roll-event';
import { migrateVitality } from './vitality';
import { rollSourceFor } from './roll-source';
import { applyReportLines, damageRollLabel, formatText } from './texts';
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
  damage?: Automation['damage'];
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
  damage?: { extraDice: number; dropLowest: number; maximumOnes?: boolean; proficiencyOnly?: boolean;
    /** Host damage rule: damage dice showing 1 count as this value (Serrated 8, Self-Correcting 6). */
    onesAs?: number;
    /** Host damage rule: roll one die of this size for each kept damage die showing 1 and add it (Rampage d10). */
    onesBonus?: number;
    /** Host damage rule: each maximum face rolls one more die; `repeat` lets the new dice trigger again (Brutal/Recursive). */
    explode?: 'once' | 'repeat';
    /** Feature name shown in the damage breakdown for the host rules. */
    label?: string };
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

/** A transformation form: a v1 Beastform effect or a v2 effect with `transformation` (task J1). */
export function isTransformationEffect(e: Pick<EffectDef, 'beastform'>): boolean {
  const transformation = (e as { transformation?: unknown }).transformation;
  return !!e.beastform || typeof transformation === 'object' && transformation !== null;
}

/** The label of the character's transformation form ("Beastform" for a v1 Beastform effect), if any. */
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

export function syncEffectDependencies(c: CharacterSheet): void {
  c.effects = c.effects.filter(e => !e.tokenResource || (c.resources?.[e.tokenResource] ?? 0) > 0);
  c.effects = c.effects.filter(e => !e.requiresCompanion || companionAvailable(c));
  if (c.hp.slots > 0 && c.hp.on >= c.hp.slots) c.effects = c.effects.filter(e => !isTransformationEffect(e));
  let count: number;
  do {
    count = c.effects.length;
    c.effects = c.effects.filter(e => !e.requiresEffect || c.effects.some(parent => parent.name === e.requiresEffect));
  } while (c.effects.length !== count);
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

function conditionMatches(c: CharacterSheet, condition: SheetCondition): boolean {
  const hp = c.hp.slots - c.hp.on;
  return (condition.markedHp === undefined || c.hp.on >= condition.markedHp)
    && (!condition.feature || hasFeature(c, condition.feature))
    && (!condition.unmarkedHp || hp >= condition.unmarkedHp.min && hp <= condition.unmarkedHp.max)
    && (!condition.stressFull || c.stress.slots > 0 && c.stress.on >= c.stress.slots);
}

export function actionCost(c: CharacterSheet, action: ActionDef): ActionDef['cost'] {
  let cost = action.cost;
  for (const condition of action.costConditions ?? []) {
    if (conditionMatches(c, condition)) cost = { ...cost, ...condition.cost };
  }
  return cost;
}

export function loadoutDomainMatches(c: CharacterSheet, condition?: { domain: string; min: number }): boolean {
  return !condition || c.loadout.filter(card => card.domain.toLowerCase() === condition.domain.toLowerCase()).length >= condition.min;
}

function modifierActive(c: CharacterSheet, modifier: Modifier): boolean {
  return (modifier.hopeMin === undefined || c.hope.on >= modifier.hopeMin)
    && (!modifier.requiresArmor || !!c.activeArmor)
    && loadoutDomainMatches(c, modifier.loadoutDomain)
    && (!modifier.armorFull || c.armorTrack.slots > 0 && c.armorTrack.on >= c.armorTrack.slots)
    && (!modifier.requiresEffect || c.effects.some(e => e.name === modifier.requiresEffect));
}

/** Overflowing: clearing more Armor Slots than are marked gains Hope instead (once per clear). */
export function armorOverflowHope(c: CharacterSheet, requested: number, cleared: number): string | null {
  // Task Z4: a v2 armor's armor.cleared rules (the converted overflowHope), applied on the same Armor clears.
  if (c.activeArmor?.automation && Object.hasOwn(c.activeArmor.automation, 'rules')) {
    const lines = armorCleared(c, requested, cleared);
    return lines.length ? lines.join('\n') : null;
  }
  const gain = c.activeArmor?.automation?.overflowHope;
  if (!gain || requested <= cleared) return null;
  const gained = Math.min(gain, Math.max(0, c.hope.slots - c.hope.on));
  c.hope.on += gained;
  return `${c.activeArmor!.feature?.name ?? c.activeArmor!.name}: gained ${gained} Hope.`;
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

export function resourceDefinitions(c: CharacterSheet): ResourceDef[] {
  const copied = activeCardSources(c).filter(source => source.key.startsWith('card:Copycat/')).flatMap(source => source.auto ? [source.auto] : []);
  return [...new Map([...automationSources(c), ...copied, ...c.effects].flatMap((a) => a.resources ?? []).map((r) => [r.id, r])).values()];
}

export function poolDice(c: CharacterSheet, pool: NonNullable<Automation['dicePool']>): ActiveEffect[] {
  return c.effects.filter(e => e.dicePool === pool.id);
}

export function rollDicePool(c: CharacterSheet, pool: NonNullable<Automation['dicePool']>, roll: DiceRoll = rollLocal): string[] {
  const count = Math.max(0, Math.floor(evalValue(pool.count, c)));
  const extra = Object.entries(pool.extraByFeature ?? {}).reduce((n, [feature, amount]) => n + (hasFeature(c, feature) ? amount : 0), 0);
  const faces = count > 0 ? Array.from({ length: count + extra }, () => roll(`1d${pool.sides}`)) : [];
  const kept = [...faces].sort((a, b) => b - a).slice(0, count);
  c.effects = c.effects.filter(e => e.dicePool !== pool.id);
  for (const [index, value] of kept.entries()) {
    const id = `pool-${pool.id}-${Date.now()}-${index}`;
    const name = `${pool.label} ${index + 1} (${value})`;
    c.effects.push({
      id, name, dicePool: pool.id, kind: 'buff', until: 'session', counter: { value, max: pool.sides },
      rollTriggers: [{ id: 'spend', label: `Prayer die: +${value}`, on: 'any', audience: 'any',
        addDice: String(value), endEffect: name, usesSource: false,
        description: 'Spend this die to aid yourself or an ally within Far range.' }],
      mitigation: [{ id: 'spend', label: `Prayer die: reduce by ${value}`, reduce: value, requiresEffect: name, endEffect: name }],
    });
  }
  return [`Rolled ${count + (count > 0 ? extra : 0)}d${pool.sides}${extra && count > 0 ? `, keep highest ${count}` : ''}: ${faces.join(', ') || 'no dice (Spellcast trait is 0 or lower)'}.`,
    `Available ${pool.label}: ${kept.join(', ') || 'none'}.`];
}

export function syncResources(c: CharacterSheet): void {
  c.resources ??= {};
  for (const r of resourceDefinitions(c)) {
    const max = r.max === undefined ? Infinity : Math.max(0, evalValue(r.max, c));
    const value = r.whileEffect && !c.effects.some(e => e.name === r.whileEffect) ? 0 : c.resources[r.id] ?? evalValue(r.initial, c);
    c.resources[r.id] = Math.max(0, Math.min(max, value));
  }
  const used = new Map<string, number>();
  for (const r of resourceDefinitions(c)) {
    if (!r.group || r.groupMax === undefined) continue;
    const before = used.get(r.group) ?? 0;
    c.resources[r.id] = Math.max(0, Math.min(c.resources[r.id], evalValue(r.groupMax, c) - before));
    used.set(r.group, before + c.resources[r.id]);
  }
  // Shared pools of v2 sources live in the same map (task N1): store their initial values for v1 readers too.
  materializeSharedPools(c);
}

function resourceLabel(c: CharacterSheet, id: string): string {
  return resourceDefinitions(c).find(r => r.id === id)?.label ?? id;
}

/** Highest value `r` may hold, given its own maximum and the remaining combined maximum of its group. */
export function resourceGroupRoom(c: CharacterSheet, r: ResourceDef): number {
  const own = r.max === undefined ? Infinity : Math.max(0, evalValue(r.max, c));
  if (!r.group || r.groupMax === undefined) return own;
  const others = resourceDefinitions(c).filter(o => o.group === r.group && o.id !== r.id)
    .reduce((n, o) => n + (c.resources?.[o.id] ?? 0), 0);
  return Math.max(0, Math.min(own, evalValue(r.groupMax, c) - others));
}

export interface SummonCircle {
  resource: string;
  label: string;
  entity: string;
  held: number;
  /** Entities this circle can still take on its own, ignoring the shared limit. */
  space: number;
}

/** Circles unlocked by the cards on the sheet, in the order their resources are defined. */
export function summonCircles(c: CharacterSheet): SummonCircle[] {
  const defs = resourceDefinitions(c);
  const found = new Map<string, SummonCircle>();
  for (const e of automationSources(c).flatMap(a => a.entity ? [a.entity] : [])) {
    const def = defs.find(r => r.id === e.resource);
    if (!def || found.has(def.id)) continue;
    const held = c.resources?.[def.id] ?? 0;
    const max = def.max === undefined ? Infinity : Math.max(0, evalValue(def.max, c));
    found.set(def.id, { resource: def.id, label: def.label, entity: e.name, held, space: Math.max(0, max - held) });
  }
  return [...found.values()].sort((x, y) => defs.findIndex(r => r.id === x.resource) - defs.findIndex(r => r.id === y.resource));
}

/** Entities one summon action may add, the shared limit and what is already held. */
export function summonLimits(c: CharacterSheet, action: ActionDef): { perAction: number; total: number; held: number; room: number } {
  const perAction = Math.max(0, Math.floor(evalValue(action.summon?.count, c)));
  const first = summonCircles(c).map(circle => resourceDefinitions(c).find(r => r.id === circle.resource)).find(r => r?.group && r.groupMax !== undefined);
  if (!first) return { perAction, total: Infinity, held: 0, room: Infinity };
  const total = Math.max(0, Math.floor(evalValue(first.groupMax, c)));
  const held = resourceDefinitions(c).filter(r => r.group === first.group).reduce((n, r) => n + (c.resources?.[r.id] ?? 0), 0);
  return { perAction, total, held, room: Math.max(0, total - held) };
}

/** Why `additions` (Entities per circle resource) cannot be summoned, or null when they can. Empty selections are not a problem. */
export function summonProblem(c: CharacterSheet, action: ActionDef, additions: Record<string, number>): string | null {
  const circles = summonCircles(c);
  const entries = Object.entries(additions).filter(([, n]) => n !== 0);
  const limits = summonLimits(c, action);
  let total = 0;
  for (const [id, n] of entries) {
    const circle = circles.find(ci => ci.resource === id);
    if (!circle) return 'That circle is not unlocked.';
    if (!Number.isInteger(n) || n < 0) return 'Enter whole numbers of Entities.';
    if (n > circle.space) return `${circle.label} can hold ${circle.space} more ${circle.entity}${circle.space === 1 ? '' : 's'}.`;
    total += n;
  }
  if (total > limits.perAction) return `One summon adds at most ${limits.perAction} Entit${limits.perAction === 1 ? 'y' : 'ies'}.`;
  if (total > limits.room) return `You can hold ${limits.total} Entit${limits.total === 1 ? 'y' : 'ies'} in total; ${limits.room} more fit.`;
  return null;
}

/** Pays the action's cost and adds the chosen Entities to their circles. Throws when the choice breaks a limit. */
export function summonEntities(c: CharacterSheet, key: string, a: Automation, action: ActionDef, label: string, additions: Record<string, number>, roll: DiceRoll = rollLocal): string[] {
  const picked = summonCircles(c).map(circle => ({ circle, n: additions[circle.resource] ?? 0 })).filter(p => p.n !== 0);
  const problem = summonProblem(c, action, additions);
  if (problem) throw new Error(problem);
  if (!picked.length) throw new Error('Choose at least one Entity to summon.');
  const log = runActionDetailed(c, key, a, action, label, roll);
  if (!log) throw new Error(actionBlocker(c, key, a, action) ?? 'This action is no longer available.');
  for (const { circle, n } of picked) {
    c.resources![circle.resource] = circle.held + n;
    log.push(`summoned ${n} ${circle.entity}${n === 1 ? '' : 's'} (${circle.label})`);
    const steps = automationSources(c).find(s => s.entity?.resource === circle.resource)?.entity?.steps;
    if (steps?.length) log.push(...runActionDetailed(c, key, { ...a, uses: undefined }, { id: `summon-${circle.resource}`, label, steps }, label, roll) ?? []);
  }
  return log;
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
function isV2Automation(automation: unknown): automation is object {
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
 * Each active source's contribution to the given stats: its active v1 modifiers plus, for a v2 source, its passive
 * `modify`/`grant` operations. A v2 source that cannot be evaluated contributes nothing and carries the problem.
 */
function sourceStats(c: CharacterSheet, stats: readonly string[]): StatSource[] {
  const sources = namedSources(c);
  const v2 = sources.flatMap(s => isV2Automation(s.auto) ? [s.auto] : []);
  const folded = v2.length ? withDerivedValues(c, scope => (scope.fold ??= passiveFoldSession(c))
    .values(v2, stats.flatMap(stat => V2_STATS[stat] ?? [stat]))) : undefined;
  return sources.map(s => {
    const v2Auto = isV2Automation(s.auto) ? s.auto : undefined;
    const mods = s.mods ?? (v2Auto ? [] : [...(s.auto?.modifiers ?? []), ...(s.auto?.conditionalModifiers ?? [])]);
    const value = mods.filter((m) => modifierActive(c, m) && m.stat && stats.includes(m.stat)).reduce((n, m) => n + modifierValue(m, c), 0);
    const v2Value = v2Auto ? folded?.get(v2Auto) : undefined;
    return { label: s.name, value: value + (v2Value?.value ?? 0), ...(v2Value?.problem ? { problem: v2Value.problem } : {}) };
  });
}

function modifierValue(m: Modifier, c: CharacterSheet): number {
  if (m.markedHpDivisor && m.markedHpDivisor > 0) return Math.floor(c.hp.on / m.markedHpDivisor);
  if (m.markedHpMultiplier !== undefined) return c.hp.on * m.markedHpMultiplier;
  if (m.markedStressMultiplier !== undefined) return c.stress.on * m.markedStressMultiplier;
  const value = m.traitValue ? traitTotal(c, m.traitValue) : evalValue(m.value, c);
  const scaled = m.divisor ? m.round === 'up' ? Math.ceil(value / m.divisor) : Math.floor(value / m.divisor) : value;
  return Math.min(m.max ?? Infinity, Math.max(m.min ?? -Infinity, scaled));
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
 * minimumProficiency: 0` (task H1) scales by it; v1 Deathrun's `deathrunProficiency` adds one to it for the run's first roll.
 */
export function unflooredProficiency(c: CharacterSheet): number {
  return Math.max(0, c.proficiency.on + withDerivedValues(c, () => statTotal(c, 'proficiency')));
}

/** v1 Deathrun (v1 sources only; a converted run uses the v2 rules of task H1). */
export function deathrunProficiency(c: CharacterSheet, count: number): number {
  const run = c.effects.find(e => e.deathrun && e.deathrunRoll);
  if (run?.deathrunRemaining) return run.deathrunRemaining.length - 1;
  return Math.max(0, c.proficiency.on + withDerivedValues(c, () => statTotal(c, 'proficiency'))) + 1 - count;
}

/**
 * A loadout card's unarmored base: v1 `unarmoredBase`, or (task L2c) a v2 card's `unarmoredBase` declaration (a step of an
 * unconditional passive rule; the validator allows one per source).
 */
function cardUnarmoredBase(automation: unknown): Automation['unarmoredBase'] | undefined {
  if (!isV2Automation(automation)) return (automation as Automation | undefined)?.unarmoredBase;
  for (const rule of (automation as V2Automation).rules)
    if (rule.trigger.type === 'passive' && rule.condition === undefined)
      for (const step of rule.steps) if (step.type === 'unarmoredBase')
        return { score: step.score, trait: step.trait, thresholdsByTier: step.thresholdsByTier as Record<string, [number, number]> };
  return undefined;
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
function namedSources(c: CharacterSheet): Array<{ key: string; name: string; auto?: Automation; mods?: Modifier[]; effect?: ActiveEffect; weapon?: CharacterSheet['activeWeapons'][number] }> {
  const effectAutomation = (e: ActiveEffect) => {
    const automation = (e as { automation?: unknown }).automation;
    return isV2Automation(automation) ? { auto: automation as Automation } : {};
  };
  return [
    ...(c.activeArmor ? [{ key: `armor:${c.activeArmor.name}`, name: c.activeArmor.name, auto: c.activeArmor.automation }] : []),
    ...activeWeapons(c).map((w) => ({ key: `weapon:${w.name}`, name: w.feature ? `${w.name} - ${w.feature.name}` : w.name, auto: w.automation, weapon: w })),
    ...activeFeatures(c).map((f) => ({ key: `feat:${f.name}`, name: f.name, auto: f.automation })),
    ...c.heritage.map((f) => ({ key: `feat:${f.name}`, name: f.name, auto: f.automation })),
    ...activeCards(c).map((d) => ({ key: c.loadout.some(card => card.borrowedCard?.card === d) ? `card:Copycat/${d.name}` : `card:${d.name}`, name: d.name, auto: d.automation })),
    ...c.inventory.filter((i) => i.qty > 0).map((i) => ({ key: `item:${i.name}`, name: i.name, auto: i.automation })),
    ...c.effects.map((e) => ({ key: `effect:${e.id}`, name: e.name, effect: e, mods: e.modifiers ?? [], ...effectAutomation(e) })),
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
  const stances = automationSources(c).flatMap(a => a.stances ?? []);
  c.effects = c.effects.filter(e => !e.stance || c.hp.on < c.hp.slots
    && c.knownStances?.includes(e.name) && stances.some(s => s.name === e.name && s.tier <= tierOf(c.level)));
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

function manualOverride(c: CharacterSheet): ActiveEffect {
  const existing = c.effects.find(isManualOverride);
  return existing ?? addEffect(c, { name: 'Manual override', kind: 'buff', until: 'manual', modifiers: [] }, MANUAL_OVERRIDE_SOURCE);
}

type ManualRules = { rules: Array<{ id: string; trigger: { type: string }; steps: Array<{ type: string; stat?: unknown; value?: unknown }> }> };

/** The automation of a Manual override converted to a v2 instance (task Q3, `convertV1EffectInstance`), else undefined. */
function manualV2(effect: ActiveEffect): ManualRules | undefined {
  const automation = (effect as { automation?: unknown }).automation;
  return automation && typeof automation === 'object' && Object.hasOwn(automation, 'rules') ? automation as ManualRules : undefined;
}

/** The Manual override's Armor adjustment: its v1 `armorScore` modifier, or the passive `modify` of a converted v2 instance. */
function manualArmor(effect: ActiveEffect): number {
  const v2 = manualV2(effect);
  if (v2) return v2.rules.flatMap(rule => rule.trigger.type === 'passive' ? rule.steps : [])
    .filter(step => step.type === 'modify' && step.stat === 'armorScore').reduce((sum, step) => sum + Number(step.value), 0);
  return Number(effect.modifiers?.find(modifier => modifier.stat === 'armorScore')?.value ?? 0);
}

/** Sets the Manual override's Armor adjustment in the instance's own form, so a converted v2 instance never gains v1 keys. */
function setManualArmor(effect: ActiveEffect, value: number): void {
  if (manualV2(effect)) {
    // A new automation object, so nothing cached for the previous one is reused.
    (effect as { automation?: unknown }).automation = { rules: value ? [{ id: 'modifiers-0', trigger: { type: 'passive' },
      steps: [{ type: 'modify', stat: 'armorScore', value }] }] : [] };
  } else effect.modifiers = value ? [{ stat: 'armorScore', value }] : [];
}

function updateManualOverride(c: CharacterSheet, effect: ActiveEffect): void {
  const changes = Object.entries(effect.manualChanges ?? {}).filter(([, value]) => value);
  if (!manualV2(effect)) effect.modifiers = (effect.modifiers ?? []).filter(modifier => modifier.value !== 0);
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
  /** Effects whose consume modifiers contributed; call consumeBonus after the roll was sent. */
  applied: Array<{ effect: ActiveEffect; modifier: Modifier }>;
  names: string[];
  contributions: RollContribution[];
  /** v2 sources whose passive roll modifiers could not be evaluated; they contribute nothing and are shown to the roller. */
  problems?: Array<{ label: string; problem: string }>;
}

export function rollTargets(targets: string[], reaction: boolean): string[] {
  return [reaction ? 'reaction' : 'action', ...targets.filter((target) => target !== 'action' && target !== 'reaction')];
}

/** Collects roll modifiers matching any of the targets (for example ['attack', 'trait:Finesse']). */
export function rollBonus(c: CharacterSheet, targets: string[], weapon?: CharacterSheet['activeWeapons'][number], withConsumables = true,
  event?: Pick<SheetRollInput, 'tags' | 'rollSource'>): RollBonus {
  const out: RollBonus = { value: 0, dice: [], applied: [], names: [], contributions: [] };
  const add = (name: string, v: number, dice: string | undefined, key: string) => {
    out.value += v;
    if (dice) out.dice.push(dice);
    out.names.push(`${name} ${dice ? signedDice(dice) : v >= 0 ? `+${v}` : v}`);
    out.contributions.push({ label: name.slice(0, 120), expression: `${v}${dice ? signedDice(dice) : ''}`,
      rollSource: rollSourceFor(c, key) });
  };
  const take = (m: Modifier, name: string, effect?: ActiveEffect, sourceKey?: string) => {
    if (!modifierActive(c, m)) return;
    if (!m.roll || !(targets.includes(m.roll) || m.roll === 'damage' && targets.includes('spelldamage'))) return;
    if (m.consume && !withConsumables) return;
    const v = m.traitValue ? traitTotal(c, m.traitValue) : modifierValue(m, c);
    const level = Object.keys(m.diceByLevel ?? {}).map(Number).filter((n) => n <= c.level).sort((a, b) => b - a)[0];
    const dice = level === undefined ? m.dice : m.diceByLevel![String(level)];
    add(name, v, dice, effect ? `effect:${effect.id}` : sourceKey ?? `feat:${name}`);
    if (effect && m.consume) out.applied.push({ effect, modifier: m });
  };
  const sources = namedSources(c);
  // v2 passive roll modifiers of every active source, evaluated for this roll with the same fold session as stats.
  const v2 = sources.flatMap(s => isV2Automation(s.auto) ? [s.auto] : []);
  const folded = v2.length ? withDerivedValues(c, () => {
    const roll = sheetRollEvent(c, { tags: event?.tags ?? targets, ...weapon && { weapon }, ...event?.rollSource && { rollSource: event.rollSource } });
    return passiveRollModifierValues(c, v2, roll.roll, roll.meta);
  }) : undefined;
  const takeV2 = (s: { name: string; key: string; auto?: Automation }) => {
    const value = isV2Automation(s.auto) ? folded?.get(s.auto) : undefined;
    if (value?.problem) (out.problems ??= []).push({ label: s.name, problem: value.problem });
    for (const term of value?.terms ?? []) add(s.name, term.value, term.dice, s.key);
  };
  const damageModifiers = (modifiers: Modifier[]) => {
    const seen = new Map<string, string>();
    return modifiers.filter(m => {
      if (!m.roll || !['damage', 'spelldamage', 'magicdamage', 'physicaldamage'].includes(m.roll)
          || !(targets.includes(m.roll) || m.roll === 'damage' && targets.includes('spelldamage'))) return true;
      const { roll: _roll, ...rule } = m;
      const signature = JSON.stringify(rule);
      if (seen.has(signature) && seen.get(signature) !== m.roll) return false;
      seen.set(signature, m.roll);
      return true;
    });
  };
  // v1 order: active effects first, then equipped gear, features, heritage, cards and items; a v2 source folds in at its place.
  for (const e of c.effects) {
    for (const m of damageModifiers(e.modifiers ?? [])) take(m, e.name, e);
    const own = sources.find(s => s.effect === e);
    if (own) takeV2(own);
  }
  for (const s of sources) {
    if (s.effect) continue;
    takeV2(s);
    for (const m of damageModifiers([...(s.auto?.modifiers ?? []), ...(s.auto?.conditionalModifiers ?? [])])) {
      if (s.weapon && m.roll && !weaponModifierApplies(c, s.weapon, m, weapon)) continue;
      take(m, s.name, undefined, s.key);
    }
  }
  return out;
}

/** A weapon's roll modifier counts only for rolls made with that weapon, or with the slot it explicitly names. */
function weaponModifierApplies(c: CharacterSheet, source: Weapon, m: Modifier, weapon?: Weapon): boolean {
  if (!weapon) return false;
  if (m.weapon) return weapon.slot.toLowerCase() === m.weapon && activeWeapons(c).some(w => w.name === weapon.name);
  return sameWeapon(source, weapon);
}

/** Alternate statistics and attack-linked die changes are copies of the equipped weapon with the same name and slot. */
export function sameWeapon(a: Weapon | undefined, b: Weapon | undefined): boolean {
  return !!a && !!b && (a === b || a.name === b.name && a.slot === b.slot);
}

export function weaponProfiles(w: Weapon): WeaponProfile[] {
  return w.automation?.alternateProfiles ?? [];
}

/** The weapon as used with one of its alternate statistics; unknown labels return the weapon itself. */
export function weaponWithProfile(w: Weapon, label?: string): Weapon {
  const profile = label ? weaponProfiles(w).find(p => p.label === label) : undefined;
  return profile ? { ...w, trait: profile.trait, range: profile.range, damage: profile.damage,
    damageType: profile.damageType ?? w.damageType, profile: profile.label } : w;
}

/** Why the weapon cannot attack right now (Pompous requirement, Reloading). */
export function weaponAttackBlocker(c: CharacterSheet, w: Weapon): string | null {
  const unloaded = c.effects.find(e => e.unloadedWeapon === w.name);
  if (unloaded) return `${w.name} is unloaded. Reload it first (Effects or the weapon's Reload button).`;
  const requirement = w.automation?.requirement;
  if (requirement) {
    const value = traitTotal(c, requirement.trait);
    if (requirement.max !== undefined && value > requirement.max) return `Requires ${requirement.trait} ${signed(requirement.max)} or lower (currently ${signed(value)}).`;
    if (requirement.min !== undefined && value < requirement.min) return `Requires ${requirement.trait} ${signed(requirement.min)} or higher (currently ${signed(value)}).`;
  }
  return null;
}

export interface AvailableRollOption {
  key: string;
  source: string;
  /** Display-only provenance; source and key retain their automation identity. */
  origin?: string;
  automation: Automation;
  option: RollOption;
  item?: CharacterSheet['inventory'][number];
  /** The option's own effect is already running, so using it again is free. */
  active?: boolean;
  /** A prepared single-use bonus (for example a drunk potion): ticked by default, removed once the roll was sent. */
  prepared?: { effect: ActiveEffect; modifier: Modifier };
}

export function rollOptionQuantityMax(c: CharacterSheet, option: RollOption): number {
  const resource = option.quantity?.resource;
  const available = resource === 'hope' ? c.hope.on
    : resource === 'stress' ? Math.max(0, c.stress.slots - c.stress.on)
      : c.resources?.[resource ?? ''] ?? 0;
  return Math.min(option.quantity?.max ?? Infinity, available);
}

export function configuredRollOption(c: CharacterSheet, selection: AvailableRollOption, input?: number): AvailableRollOption {
  const { option } = selection;
  if (!option.input && !option.quantity) return selection;
  const min = option.input?.min ?? 1;
  const max = option.input?.max ?? rollOptionQuantityMax(c, option);
  const value = input ?? option.input?.default ?? 1;
  if (!Number.isInteger(value) || value < min || value > max) throw new Error(`${option.input?.label ?? option.quantity?.label}: choose a whole number from ${min} to ${max}`);
  return { ...selection, option: { ...option,
    value: option.input ? value : evalValue(option.value, c) * value,
    ...(option.quantity ? {
      dice: rollOptionDice(c, option)?.replace(/(\d*)d(\d+)/gi, (_term, count: string, sides: string) => `${Number(count || 1) * value}d${sides}`),
      diceByLevel: undefined, diceByFeature: undefined, diceConditions: undefined,
      ...(option.linkedDamageTrait ? { linkedDamageMultiplier: (option.linkedDamageMultiplier ?? 2) * value } : {}),
    } : {}),
    cost: option.quantity ? Object.fromEntries(Object.entries(option.cost ?? {}).map(([key, cost]) => [key, evalValue(cost, c) * value])) : option.cost,
  } };
}

export function featureRollOrigin(c: CharacterSheet, f: Feature): string {
  if (f.source === 'Hope feature') return c.className || f.source;
  const multiclass = /^Multiclass (.+?) - (?:class feature|(.+) (?:foundation|specialization|mastery))$/.exec(f.source);
  if (multiclass) return multiclass[2] || multiclass[1];
  const origin = f.source.replace(/^(?:Ancestry|Community|Transformation|Class feature|Creation|Subclass (?:foundation|specialization|mastery)) - /, '');
  return f.source.startsWith('Ancestry - ') ? origin.replace(/ \((?:first|second)\)$/, '') : origin;
}

export function rollOptionLabel(s: Pick<AvailableRollOption, 'source' | 'origin' | 'option'>): string {
  return sourceActionLabel(s.origin, s.source, s.option.label);
}

/** Variables available to action texts. Undefined values leave their placeholder literal. */
export function actionTextVars(parts: { actor?: string; source?: string; origin?: string; action?: Pick<ActionDef, 'label' | 'toggleEffect' | 'endEffect' | 'selectedAmount' | 'actionRoll'> & { dice?: string } }): TextVars {
  const action = parts.action;
  return { actor: parts.actor, source: parts.source, origin: parts.origin, label: action?.label,
    amount: action?.selectedAmount, dice: action?.dice, effect: action?.toggleEffect?.name ?? action?.endEffect };
}

/** Roll-dialog option row text: `texts.option` when configured, otherwise the generated source label. */
export function rollOptionText(s: Pick<AvailableRollOption, 'source' | 'origin' | 'option'>): string {
  const template = s.option.texts?.option;
  return template ? formatText(template, actionTextVars({ source: s.source, origin: s.origin, action: s.option })) : rollOptionLabel(s);
}

/** Roll-dialog / mitigation row parts: the bold feature name and the short description shown after it. */
export function optionRowParts(s: { source: string; origin?: string; option: { label: string; texts?: ActionTexts } }): { name: string; text: string } {
  const vars = actionTextVars({ source: s.source, origin: s.origin, action: s.option as Pick<ActionDef, 'label'> });
  const { name, option } = s.option.texts ?? {};
  return { name: name ? formatText(name, vars) : s.source, text: option ? formatText(option, vars) : s.option.label };
}

/** Label of an applied roll contribution: `texts.applied` when configured, otherwise the generated source label. */
export function rollOptionAppliedLabel(s: Pick<AvailableRollOption, 'source' | 'origin' | 'option'>): string {
  const template = s.option.texts?.applied;
  return template ? formatText(template, actionTextVars({ source: s.source, origin: s.origin, action: s.option })) : rollOptionLabel(s);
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

type RollOptionSource = { key: string; name: string; origin?: string; auto?: Automation;
  item?: CharacterSheet['inventory'][number]; weapon?: CharacterSheet['activeWeapons'][number] };

function rollOptionSources(c: CharacterSheet, targets: readonly string[]): RollOptionSource[] {
  return [
    ...(c.activeArmor ? [{ key: `armor:${c.activeArmor.name}`, name: c.activeArmor.name, auto: c.activeArmor.automation }] : []),
    ...activeWeapons(c).map((w) => ({ key: `weapon:${w.name}`, name: w.name, auto: w.automation, weapon: w })),
    ...activeFeatures(c).map((f) => ({ key: `feat:${f.name}`, name: f.name, origin: featureRollOrigin(c, f), auto: f.automation })),
    ...c.heritage.map((f) => ({ key: `feat:${f.name}`, name: f.name, origin: featureRollOrigin(c, f), auto: f.automation })),
    ...activeCardSources(c),
    ...c.inventory.filter((i) => i.qty > 0 || i.automation?.rollOptions?.some((o) => o.effect && c.effects.some((e) => e.name === o.effect!.name))).map((i) => ({ key: `item:${i.name}`, name: i.name, auto: i.automation, item: i })),
    ...c.effects.filter(e => actorAutomationAvailable(e.sourceActorId)).map((e) => ({ key: `effect:${e.id}`, name: e.name, auto: {
      rollOptions: (e.unique ? e.rollOptions?.filter(o => targets.includes(o.roll)).slice(0, 1) : e.rollOptions)
        ?.map(o => o.effectValue ? { ...o, value: e.counter?.value ?? 0 } : o),
    } })),
  ];
}

/** Source precedence used by v1 roll options, including mixed legacy and v2 sheets. */
export function rollOptionSourceIndex(c: CharacterSheet, targets: readonly string[],
  candidate: { key: string; automation?: object; option?: RollOption }): number {
  const sources = rollOptionSources(c, targets);
  const key = candidate.key.replace(/:roll:[^:]+$/, '');
  const exact = sources.findIndex(source => source.key === key && source.auto && (source.auto === candidate.automation
    || candidate.option && [...source.auto.rollOptions ?? [], ...source.auto.conditionalRollOptions ?? []].includes(candidate.option)));
  if (exact >= 0) return exact;
  const fallback = sources.findIndex(source => source.key === key);
  return fallback < 0 ? Number.MAX_SAFE_INTEGER : fallback;
}

/** Optional effects are selected by the player, never inferred from situational prose. */
export function availableRollOptions(c: CharacterSheet, targets: string[], weapon?: CharacterSheet['activeWeapons'][number], outcome?: 'hope' | 'fear' | 'critical'): AvailableRollOption[] {
  const sources = rollOptionSources(c, targets);
  const prepared: AvailableRollOption[] = c.effects.filter(e => actorAutomationAvailable(e.sourceActorId)).flatMap((e) => (e.modifiers ?? []).flatMap((modifier, i) => {
    if (!modifier.consume || !modifier.roll || !targets.includes(modifier.roll)) return [];
    const option: RollOption = { id: `prepared:${e.id}:${i}`, label: 'prepared', roll: modifier.roll, value: modifier.value, dice: modifier.dice, diceByLevel: modifier.diceByLevel };
    return [{ key: `effect:${e.id}:${i}`, source: e.name, automation: {}, option, active: true, prepared: { effect: e, modifier } }];
  }));
  return [...prepared, ...sources.flatMap((s) => [...(s.auto?.rollOptions ?? []), ...(s.auto?.conditionalRollOptions ?? [])]
    .filter((o) => loadoutDomainMatches(c, o.loadoutDomain))
    .filter((o) => targets.includes(o.roll) || o.roll === 'trait' && targets.some(t => t.startsWith('trait:'))
      || o.roll === 'duality' && (targets.includes('action') || targets.includes('reaction')))
    .filter((o) => !o.requiresFeature || hasFeature(c, o.requiresFeature))
    .filter((o) => !o.excludesFeature || !hasFeature(c, o.excludesFeature))
    .filter((o) => !o.excludesEffect || !c.effects.some(e => e.name === o.excludesEffect))
    .filter((o) => !o.condition || conditionMatches(c, o.condition))
    .filter((o) => !o.requiresRollOutcome || outcome === 'hope' || outcome === 'critical')
    .filter((o) => o.weapon !== 'any' || !!weapon && !targets.includes('spelldamage'))
    .filter((o) => !o.chooseTrait || !!weapon && targets.includes('attack'))
    .filter((o) => !o.secondaryWeaponDie || activeWeapons(c).some(w => w.slot === 'Secondary' && /\d*d\d+/i.test(w.damage)))
    .filter((o) => !o.weaponRange || weapon?.range.toLowerCase() === o.weaponRange.toLowerCase())
    .filter((o) => !o.weaponRanges || !!weapon && !targets.includes('spelldamage') && o.weaponRanges.some(range => range.toLowerCase() === weapon.range.toLowerCase()))
    .filter((o) => !o.excludeRolls?.some(target => targets.includes(target)))
    .filter((o) => !o.magicOnly || weapon?.damageType === 'magic' || targets.includes('magicdamage') || targets.includes('spelldamage'))
    .filter((o) => !o.requiresEffect || c.effects.some((e) => e.name === o.requiresEffect))
    .filter((o) => !o.resourceEmpty || (c.resources?.[o.resourceEmpty] ?? 0) === 0)
    .filter((o) => !o.requiresResource || (c.resources?.[o.requiresResource] ?? 0) > 0)
    .filter((o) => !o.resourceMultiplier || (c.resources?.[o.resourceMultiplier.resource] ?? 0) > 0)
    .filter((o) => !o.weaponName || weapon?.name === o.weaponName && activeWeapons(c).some(w => w.name === o.weaponName))
    .filter((o) => o.weapon === 'primary' || o.weapon === 'secondary'
      ? weapon?.slot.toLowerCase() === o.weapon && activeWeapons(c).some(w => sameWeapon(w, weapon))
      : !s.weapon || o.weapon === 'any' || !weapon || sameWeapon(weapon, s.weapon))
    .map((option) => ({
      key: option.uses ? `${s.key}:roll:${option.id}` : s.key,
      source: s.name, origin: s.origin, automation: option.uses ? { ...s.auto!, uses: option.uses } : option.usesSource === false ? { ...s.auto!, uses: undefined } : s.auto!, option,
      item: s.item,
      active: !!option.effect && c.effects.some((e) => e.name === option.effect!.name),
    })))];
}

export function rollOptionDice(c: CharacterSheet, option: RollOption): string | undefined {
  if (option.allResourceDice) return `${c.resources?.[option.allResourceDice.resource] ?? 0}d${option.allResourceDice.sides}`;
  if (option.secondaryWeaponDie) {
    const damage = activeWeapons(c).find(w => w.slot === 'Secondary')?.damage;
    const sides = /\d*d(\d+)/i.exec(damage ?? '')?.[1];
    return sides ? `1d${sides}` : undefined;
  }
  const level = Object.keys(option.diceByLevel ?? {}).map(Number).filter((n) => n <= c.level).sort((a, b) => b - a)[0];
  let dice = level === undefined ? option.dice ?? (option.dieSizes?.length ? `1d${option.dieSizes[0]}` : undefined) : option.diceByLevel![String(level)];
  for (const [feature, replacement] of Object.entries(option.diceByFeature ?? {})) {
    if (hasFeature(c, feature)) dice = replacement;
  }
  for (const condition of option.diceConditions ?? []) {
    if (!conditionMatches(c, condition)) continue;
    if (condition.dice) dice = condition.dice;
    if (condition.dieSize) dice = dice?.replace(/d\d+/g, `d${condition.dieSize}`);
  }
  if (dice?.includes('@fear') && evalValue('@fear', c) <= 0) return undefined;
  return dice?.replace(/@tier/g, String(tierOf(c.level))).replace(/@fear/g, String(Math.max(0, evalValue('@fear', c))));
}

export function damageRollFormula(expression: string, contributions: RollContribution[], selected: AvailableRollOption[],
  /** Applied labels of doubling options from another automation format (v2 `outgoingDamage`). */
  otherDoubling: readonly string[] = []): { expression: string; contributions: RollContribution[] } {
  const doubling = selected.filter((s) => s.option.multiplier === 2);
  if (!doubling.length && !otherDoubling.length) return { expression, contributions };
  const notes = [...doubling.map(rollOptionAppliedLabel), ...otherDoubling].map(label => ({ label, impact: 'Double the rolled damage total' }));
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

export function selectedRollBonus(c: CharacterSheet, base: RollBonus, selected: AvailableRollOption[]): RollBonus {
  const out = { ...base, dice: [...base.dice], names: [...base.names], contributions: [...base.contributions] };
  for (const selection of selected) {
    const { option } = selection;
    if (option.helpAllyDie) continue;
    const value = option.resourceMultiplier ? (c.resources?.[option.resourceMultiplier.resource] ?? 0) * option.resourceMultiplier.value
      : option.traitValue ? traitTotal(c, option.traitValue)
      : option.derivedProficiency ? derivedStats(c).proficiency : evalValue(option.value, c);
    const dice = rollOptionDice(c, option);
    const label = rollOptionAppliedLabel(selection).slice(0, 120);
    out.value += value;
    if (dice) out.dice.push(dice);
    out.names.push(label);
    out.contributions.push({ label, expression: `${value}${dice ? signedDice(dice) : ''}`,
      rollSource: rollSourceFor(c, selection.key.replace(/:roll:[^:]+$/, '')),
      ...(option.diceResource ? { notes: [{ label: 'Dice resource', impact: option.diceResource }] } : {}) });
  }
  return out;
}

export function signedDice(dice: string): string {
  const negative = dice.startsWith('-');
  const unsigned = negative ? dice.slice(1) : dice;
  return `${negative ? '-' : '+'}${unsigned.startsWith('d') ? `1${unsigned}` : unsigned}`;
}

export function suggestedAdvantage(selected: AvailableRollOption[]): Advantage {
  const balance = selected.filter(s => s.option.advantage === 'advantage').length
    - selected.filter(s => s.option.advantage === 'disadvantage').length;
  return balance === 0 ? 0 : balance > 0 ? 1 : -1;
}

export function rollAdvantageDie(selected: AvailableRollOption[], extra?: AdvantageDie): AdvantageDie {
  const die = selected.reduce<AdvantageDie | undefined>((current, { option }) => {
    const candidate = option.helpAllyDie ? undefined : option.advantageDie;
    return candidate !== undefined && (current === undefined || candidate > current) ? candidate : current;
  }, extra);
  return die ?? 6;
}

export function rollDisadvantageDie(c: CharacterSheet, extra?: AdvantageDie): AdvantageDie {
  const die = c.effects.find(effect => effect.disadvantageDie !== undefined)?.disadvantageDie;
  return extra !== undefined && (die === undefined || extra > die) ? extra : die ?? 6;
}

export function effectiveAdvantage(requested: Advantage, selected: AvailableRollOption[]): Advantage {
  return requested === -1 && selected.some((s) => s.option.ignoreDisadvantage) ? 0 : requested;
}

export type ExperienceCost = NonNullable<RollOption['experience']>;

export function selectionBlocker(c: CharacterSheet, selected: AvailableRollOption[], experience = false,
  additionalExperience: readonly ExperienceCost[] = []): string | null {
  const replacements = [...selected.flatMap(s => s.option.experience ?? []), ...additionalExperience];
  if (replacements.length && !experience) return 'Select an Experience to use Adept';
  if (replacements.length > 1) return 'Choose only one Experience cost replacement';
  if (selected.filter(s => s.option.combo).length > 1) return 'Choose only one Combo Strike cost';
  const groups = selected.map(s => s.option.exclusive).filter(Boolean);
  if (new Set(groups).size !== groups.length) return 'Choose only one cost or bonus from each exclusive group';
  const cost: Record<string, number> = experience ? { [experienceResource(selected, additionalExperience)]: 1 } : {};
  const uses = new Map<string, number>();
  const items = new Map<CharacterSheet['inventory'][number], number>();
  for (const s of selected) {
    if (s.option.allResourceDice && (c.resources?.[s.option.allResourceDice.resource] ?? 0) < 1)
      return `${s.source}: no dice left`;
    if (s.option.resourceMultiplier && (c.resources?.[s.option.resourceMultiplier.resource] ?? 0) < 1)
      return `${s.source}: no tokens left`;
    if (!loadoutDomainMatches(c, s.option.loadoutDomain)) return 'Required domain cards are no longer in the active loadout';
    if (s.option.condition && !conditionMatches(c, s.option.condition)) return 'A selected bonus no longer meets its condition';
    if (s.key.startsWith('effect:') && !c.effects.some(e => s.key === `effect:${e.id}` || s.key === `effect:${e.id}:pending` || s.prepared?.effect === e)) return 'This effect is no longer active';
    if (s.active) continue;
    const block = actionBlocker(c, s.key, s.automation, s.option);
    if (block) return block;
    if (s.item && (!c.inventory.includes(s.item) || s.item.qty <= 0)) return `${s.source}: none left`;
    if (s.option.consumeItem && s.item) items.set(s.item, (items.get(s.item) ?? 0) + 1);
    if (s.automation.uses) {
      const count = (uses.get(s.key) ?? 0) + 1;
      uses.set(s.key, count);
      const left = usesLeft(c, s.key, s.automation);
      if (left !== null && count > left) return `${s.source}: not enough uses left`;
    }
    for (const [res, value] of Object.entries(actionCost(c, s.option) ?? {})) cost[res] = (cost[res] ?? 0) + evalValue(value, c);
  }
  for (const [item, count] of items) if (item.qty < count) return `${item.name}: not enough inventory`;
  return costBlocker(c, cost);
}

/** Commit only after the send succeeded and the entire selection was checked together. */
export function commitRollOptions(c: CharacterSheet, selected: AvailableRollOption[], experience = false, targets: string[] = [],
  refundExperience = false, additionalExperience: readonly ExperienceCost[] = []): void {
  selected = selected.filter(s => !s.option.hostOwned);
  const blocker = selectionBlocker(c, selected, experience, additionalExperience);
  if (blocker) throw new Error(blocker);
  if (experience && !refundExperience) {
    if (experienceResource(selected, additionalExperience) === 'stress') c.stress.on++;
    else c.hope.on--;
  }
  for (const s of selected) {
    if (s.option.hostOwned) continue;
    if (s.prepared) {
      const { effect, modifier } = s.prepared;
      effect.modifiers = (effect.modifiers ?? []).filter((m) => m !== modifier);
      if (!effect.modifiers.length && c.effects.includes(effect)) c.effects.splice(c.effects.indexOf(effect), 1);
      continue;
    }
    if (s.active) continue;
    const steps = s.option.effect ? [...(s.option.steps ?? []), { op: 'effect' as const, effect: s.option.effect }] : s.option.steps;
    runAction(c, s.key, s.automation, { ...s.option, steps }, s.source);
    if (s.option.consumeItem && s.item) s.item.qty--;
  }
  if (targets.includes('damage')) c.effects = c.effects.filter(e => !e.endOnDealtDamage || selected.some(s => s.option.preserveEffect === e.name));
}

/** Roll tag of a roll that used one of the character's own Experiences (not a companion's), read by `on: "experience"` triggers. */
export const EXPERIENCE_ROLL_TAG = 'experience';

export function experienceResource(selected: AvailableRollOption[], additional: readonly ExperienceCost[] = []): 'hope' | 'stress' {
  return selected.find(s => s.option.experience)?.option.experience?.resource ?? additional[0]?.resource ?? 'hope';
}

export function experienceModifier(mod: number, selected: AvailableRollOption[], additional: readonly ExperienceCost[] = []): number {
  return mod * (selected.find(s => s.option.experience)?.option.experience?.multiplier ?? additional[0]?.multiplier ?? 1);
}

export function experienceRefundResult(name: string, rule: NonNullable<Automation['experienceRefund']>,
  selected: AvailableRollOption[], roll: DiceRoll = rollLocal, additional: readonly ExperienceCost[] = []):
  { refunded: boolean; contribution: RollContribution } {
  const result = roll(rule.dice);
  const refunded = result >= rule.min;
  const resource = experienceResource(selected, additional) === 'stress' ? 'Stress' : 'Hope';
  return { refunded, contribution: {
    label: `${name}: ${rule.dice} = ${result}`.slice(0, 120), expression: '0',
    notes: [{ label: 'Experience cost', impact: refunded ? `1 ${resource} refunded` : `1 ${resource} spent` }],
  } };
}

export function rollExperienceRefund(c: CharacterSheet, selected: AvailableRollOption[], roll: DiceRoll = rollLocal):
  { refunded: boolean; contribution: RollContribution } | undefined {
  const feature = [...activeFeatures(c), ...c.heritage].find(f => f.automation?.experienceRefund);
  const rule = feature?.automation?.experienceRefund;
  return feature && rule ? experienceRefundResult(feature.name, rule, selected, roll) : undefined;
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
  const pool = damagePool(c, weapon, extra);
  const applies = (p: ExtraDamagePool) => !p.proficiencyOnly || !weapon.fixedDice;
  const additions = !pool?.dropLowest && /^(?:\d*d\d+\+)*\d*d\d+(?:[+-]\d+)?$/i.test(weapon.damage.replace(/\s/g, '')) ? [
    ...(weapon.automation?.damage?.extraDice ? [{
      label: weapon.feature?.name ?? weapon.name, count: weapon.automation.damage.extraDice,
      rollSource: rollSourceFor(c, `weapon:${weapon.name}`),
    }] : []),
    ...c.effects.filter(e => e.damage?.extraDice && (!e.damage.proficiencyOnly || !weapon.fixedDice)).map(e => ({
      label: e.name, count: e.damage!.extraDice!, rollSource: rollSourceFor(c, `effect:${e.id}`),
    })),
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
    ...c.effects.filter(e => !additions.length && e.damage && (!e.damage.proficiencyOnly || !weapon.fixedDice) && (e.damage.extraDice || e.damage.dropLowest)).map(e => ({
      label: e.name, impact: `Each pool: roll ${e.damage!.extraDice} extra; discard ${e.damage!.dropLowest} lowest`,
    })),
    ...extra.filter(p => !additions.length && applies(p) && (p.extraDice || p.dropLowest)).map(p => ({
      label: p.label.slice(0, 120), impact: `Each pool: roll ${p.extraDice} extra; discard ${p.dropLowest} lowest`,
    })),
    ...(raw < 1 ? [{ label: 'Minimum Proficiency', impact: diceCount(1 - raw) }] : []),
    ...(!additions.length && weapon.automation?.damage && (weapon.automation.damage.extraDice || weapon.automation.damage.dropLowest)
      ? [{ label: weapon.feature?.name ?? weapon.name, impact: `Roll ${weapon.automation.damage.extraDice} extra; discard ${weapon.automation.damage.dropLowest} lowest` }] : []),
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

/** Removes the consumable modifiers (and emptied effects) once their roll was sent. */
export function consumeBonus(c: CharacterSheet, bonus: RollBonus): void {
  for (const { effect, modifier } of bonus.applied) {
    effect.modifiers = (effect.modifiers ?? []).filter((m) => m !== modifier);
    if (!effect.modifiers.length) c.effects.splice(c.effects.indexOf(effect), 1);
  }
}

let effectCounter = 0;

export function addEffect(c: CharacterSheet, def: EffectDef, source?: string): ActiveEffect {
  const effect: ActiveEffect = {
    ...def,
    ...(def.counter ? { counter: { ...def.counter } } : {}),
    until: def.until ?? 'manual',
    modifiers: (def.modifiers ?? []).map((m) => ({ ...m })),
    id: `e${Date.now().toString(36)}${effectCounter++}`,
    source,
  };
  if (def.group) c.effects = c.effects.filter(e => e.dmManaged || e.group !== def.group);
  syncEffectDependencies(c);
  const existing = c.effects.findIndex((e) => !e.dmManaged && e.name === def.name);
  if (existing >= 0) c.effects.splice(existing, 1);
  c.effects.push(effect);
  return effect;
}

export type RestKind = 'short' | 'long';

/** Expires effects and refreshes limited-use abilities for a rest. */
/** Returns the report lines of the effect.expired consequences of the v2 effects the rest ended (task G3h). */
export function applyRest(c: CharacterSheet, kind: RestKind, keep?: ReadonlySet<string>): string[] {
  for (const card of [...c.loadout, ...c.vault]) clearBorrowedCard(c, card);
  if (kind === 'long') returnCompanion(c);
  syncResources(c);
  const restResources = [...new Map([
    ...c.vault.flatMap(card => card.automation?.resources ?? []),
    ...resourceDefinitions(c),
  ].map(resource => [resource.id, resource])).values()];
  if (kind === 'long') for (const r of resourceDefinitions(c)) {
    if (r.longRestLoss) c.resources![r.id] = Math.max(0, c.resources![r.id] - r.longRestLoss);
  }
  // v2 resources' `loss` at the same point: before the rest ends effects (Wild Surge's zeroing, effect.expired consequences).
  if (kind === 'long') applyPeriodResourceResets(c, new Set(), true);
  const expiring: Until[] = kind === 'long' ? ['rest', 'shortRest', 'longRest', 'scene'] : ['shortRest', 'rest', 'scene'];
  for (const effect of c.effects.filter(e => e.surgeResource)) {
    c.stress.on = Math.min(c.stress.slots, c.stress.on + 1);
    c.resources![effect.surgeResource!] = 0;
  }
  // Task G3h: the v2 effects this rest ends by their duration run their effect.expired consequences first, as v1 Wild Surge did.
  // Task RD1: effects the rest itself created (`keep`, a rest move's) last until the next rest: neither expired nor ended now.
  const reports = expireForRest(c, expiring, keep);
  c.effects = c.effects.filter((e) => keep?.has(e.id) || !expiring.includes(e.until ?? 'manual'));
  reconcileCapacity(c);
  for (const r of restResources) {
    if (r.resetOn === 'rest' || r.resetOn === 'shortRest' || (kind === 'long' && r.resetOn === 'longRest')) {
      c.resources![r.id] = Math.max(r.minimumReset ?? 0, evalValue(r.resetValue ?? r.initial, c));
    }
  }
  // v2 sources: their resources' `reset`, then their counters, by the same rest rules as v1 resources and usage.
  const periods = resetPeriods(kind === 'long' ? 'longRest' : 'shortRest');
  applyPeriodResourceResets(c, periods, false);
  resetAutomationCounters(c, periods);
  for (const key of Object.keys(c.usage)) {
    const per = c.usage[key].per;
    if (per === 'shortRest' || per === 'rest' || per === 'scene' || (kind === 'long' && (per === 'longRest'))) {
      delete c.usage[key];
    }
  }
  return reports;
}

export function usesLeft(c: CharacterSheet, key: string, a: Automation): number | null {
  if (!a.uses) return null;
  return Math.max(0, usesMax(c, key, a) - (c.usage[key]?.used ?? 0));
}

/** Player-facing reason an exhausted limited-use ability is blocked. */
export function noUsesLeftText(per: NonNullable<Automation['uses']>['per'] | undefined): string {
  return per === 'session' ? 'No uses left this session' : per === 'scene' ? 'No uses left this scene' : 'No uses left until a rest';
}

export function usesMax(c: CharacterSheet, key: string, a: Automation): number {
  return automationSources(c).reduce((max, source) => Math.max(max, source.usesOverrides?.[key] ?? 0,
    // Task G3h: a v2 source's `counterMax` of this source's uses (its `source` counter) raises them too.
    Object.hasOwn(source, 'rules') ? v2UsesOverride(source as unknown as V2Automation, key) : 0), a.uses?.max ?? 0);
}

function v2UsesOverride(automation: V2Automation, key: string): number {
  return counterMaxima(automation).reduce((max, step) => step.source === key && step.counter === 'source' ? Math.max(max, step.max) : max, 0);
}

export function costText(cost?: ActionDef['cost'], c?: CharacterSheet): string {
  if (!cost) return '';
  const parts: string[] = [];
  const labels: Record<string, string> = { hope: 'Hope', stress: 'Stress', armor: 'Armor Slot', hp: 'HP', gold: 'gold coins' };
  for (const [res, value] of Object.entries(cost)) {
    if (value === undefined) continue;
    const n = c ? evalValue(value, c) : value;
    if (n) parts.push(`${n} ${labels[res] ?? (c && resourceDefinitions(c).find((r) => r.id === res)?.label) ?? res}`);
  }
  return parts.join(', ');
}

function track(c: CharacterSheet, r: Resource) {
  return r === 'hp' ? c.hp : r === 'stress' ? c.stress : r === 'hope' ? c.hope : r === 'armor' ? c.armorTrack : undefined;
}

export function amountAvailable(c: CharacterSheet, resource: string): number {
  syncResources(c);
  if (resource === 'gold') return Math.max(0, Math.floor(c.gold ?? 0));
  const t = track(c, resource);
  return Math.max(0, t ? resource === 'hope' ? t.on : t.slots - t.on : c.resources?.[resource] ?? 0);
}

function costBlocker(c: CharacterSheet, cost: ActionDef['cost']): string | null {
  syncResources(c);
  for (const [res, value] of Object.entries(cost ?? {})) {
    const n = evalValue(value, c);
    if (!Number.isFinite(n) || n < 0) return `Invalid ${res} cost`;
    if (res === 'gold') {
      if ((c.gold ?? 0) < n) return `Not enough gold (${n} coins needed)`;
      continue;
    }
    const t = track(c, res);
    if (t) {
      if (res === 'hope' ? t.on < n : t.on + n > t.slots) return res === 'hope' ? 'Not enough Hope' : `Not enough free ${res === 'armor' ? 'Armor Slots' : res.toUpperCase()}`;
    } else {
      const def = resourceDefinitions(c).find((r) => r.id === res);
      if (!def) return `Resource unavailable: ${res}`;
      if ((c.resources?.[res] ?? 0) < n) return `Not enough ${def.label}`;
    }
  }
  return null;
}

function payCost(c: CharacterSheet, cost: ActionDef['cost']): void {
  for (const [res, value] of Object.entries(cost ?? {})) {
    const n = evalValue(value, c);
    if (res === 'gold') { c.gold = Math.max(0, (c.gold ?? 0) - n); continue; }
    const t = track(c, res);
    if (t) t.on += res === 'hope' ? -n : n;
    else c.resources![res] -= n;
  }
}

export function isRestOnlyAction(action: ActionDef): boolean {
  return action.timing === 'downtime' || action.timing === 'rest';
}

export function sheetActions(a: Automation | undefined): ActionDef[] {
  return [...(a?.actions ?? []), ...(a?.conditionalActions ?? [])].filter((action) => !action.chatOnly && (!isRestOnlyAction(action) || action.ancestryChoice));
}

export function routeDeathAction(action: ActionDef, open: (move: string) => void): boolean {
  if (!action.deathMove) return false;
  open(action.deathMove);
  return true;
}

/** Returns why the action cannot be used, or null when it can. */
export function actionBlocker(c: CharacterSheet, key: string, a: Automation, action: ActionDef, context: 'sheet' | 'rest' = 'sheet'): string | null {
  const amountResource = action.castTokens?.resource ?? action.selectAmount?.resource ?? action.resourceRoll?.resource;
  const minimum = action.selectAmount?.min ?? 1;
  if (amountResource && amountAvailable(c, amountResource) < minimum) return `Not enough ${amountResource}`;
  if (!loadoutDomainMatches(c, action.loadoutDomain)) return 'Requires more matching domain cards in the active loadout';
  if (action.requiresZeroHope && c.hope.on !== 0) return 'Requires zero Hope';
  if (action.minimumHope && c.hope.on < action.minimumHope) return 'Not enough Hope';
  if (action.usesSource === false) a = { ...a, uses: undefined };
  if ((action.companion || action.requiresCompanion) && !companionAvailable(c)) return 'Your companion is unavailable';
  if (action.aura && !c.effects.some(e => e.group === 'channel')) return 'Channel an element first';
  if ((action.patronDice || action.spendFavor) && (c.resources?.favor ?? 0) < 1) return 'Not enough Favor';
  if (action.menacingReach && !activeWeapons(c).some(w => w.slot === 'Primary')) return 'Equip a primary weapon first';
  if (action.menacingReach && c.effects.some(e => e.name === 'Menacing Reach')) return 'Menacing Reach is already active';
  if (action.requiresFeature && !hasFeature(c, action.requiresFeature)) return 'Required feature is not available';
  if (action.excludesFeature && hasFeature(c, action.excludesFeature)) return 'This option has been replaced by another feature';
  if (action.actionRoll?.trait === 'spellcast' && !c.traits.some(t => t.spellcast)) return 'No Spellcast trait is available';
  if (action.witchAction === 'talisman' && c.hope.on < 1) return 'Not enough Hope';
  if (action.witchAction === 'lunarAdvance' && !c.effects.some(e => e.group === 'lunar-phases')) return 'Roll your Lunar Phases die first';
  if (action.sendRoll?.dice.includes('@spellcast') && evalValue('@spellcast', c) < 1) return 'Requires a positive Spellcast trait to roll dice';
  if (action.deathMove && c.hp.slots > 0 && (c.permanentHp ?? 0) >= c.hp.slots) return 'All Hit Points are permanently marked; this character has crossed the veil of death.';
  if (action.deathMove && (c.hp.on < c.hp.slots || c.pendingDeathRoll)) return 'Requires all HP marked and no pending death recovery';
  if (context !== 'rest' && isRestOnlyAction(action) && !action.ancestryChoice) return 'Choose this move in the rest dialog';
  if (action.requiresEffect && !c.effects.some((e) => e.name === action.requiresEffect)) return 'Required effect is not active';
  if (action.excludesEffect && c.effects.some(e => e.name === action.excludesEffect)) return 'Effect is already active';
  if (action.requiresResource && (c.resources?.[action.requiresResource] ?? 0) <= 0) return `Requires ${resourceLabel(c, action.requiresResource)}`;
  if (action.resourceEmpty && (c.resources?.[action.resourceEmpty] ?? 0) > 0) return `Only while ${resourceLabel(c, action.resourceEmpty)} is empty`;
  if (action.summon && (summonLimits(c, action).room <= 0 || !summonCircles(c).some(circle => circle.space > 0))) return 'Your Entity limit is reached';
  if (action.uses) { key = `${key}:action:${action.id}`; a = { ...a, uses: action.uses }; }
  const left = usesLeft(c, key, a);
  if (left !== null && left <= 0) return noUsesLeftText(a.uses?.per);
  for (const step of action.steps ?? []) {
    if (step.resource === 'scars' || step.resource === 'permanentHp') continue;
    if (step.resource && !step.fallbackEffect && !track(c, step.resource) && !resourceDefinitions(c).some((r) => r.id === step.resource)) return `Resource unavailable: ${step.resource}`;
  }
  return costBlocker(c, actionCost(c, action));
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

/** Runs an action: pays costs, counts the use, executes steps. Returns a chat-friendly summary. */
export function runAction(c: CharacterSheet, key: string, a: Automation, action: ActionDef, label: string, roll: DiceRoll = rollLocal, context: 'sheet' | 'rest' = 'sheet'): string | null {
  const result = runActionDetailed(c, key, a, action, label, roll, context);
  return result && `${label}: ${result.join(', ') || 'used'}`;
}

/** Like {@link runAction}, but returns the individual effects (empty when nothing visible happened). */
export function runActionDetailed(c: CharacterSheet, key: string, a: Automation, action: ActionDef, label: string, roll: DiceRoll = rollLocal, context: 'sheet' | 'rest' = 'sheet'): string[] | null {
  if (actionBlocker(c, key, a, action, context)) return null;
  const lunar = action.witchAction === 'lunarRoll' || action.witchAction === 'lunarAdvance';
  const previousFace = c.effects.find(e => e.group === 'lunar-phases')?.counter?.value ?? 0;
  const face = lunar ? action.witchAction === 'lunarRoll' ? roll('1d6') : previousFace % 6 + 1 : 0;
  const phase = lunar ? a.lunarPhases?.find(p => p.faces.includes(face)) : undefined;
  if (lunar && !phase) throw new Error(`No Lunar Phases effect configured for ${face}.`);
  if (action.usesSource === false) a = { ...a, uses: undefined };
  if (action.uses) { key = `${key}:action:${action.id}`; a = { ...a, uses: action.uses }; }
  const log: string[] = [];
  const resolvedCost = actionCost(c, action);
  const costFreeResource = action.report?.resource ? c.resources?.[action.report.resource] ?? 0 : 0;
  payCost(c, resolvedCost);
  const cost = costText(resolvedCost, c);
  if (cost) log.push(`spent ${cost}`);
  if (action.toggleEffect) {
    const definition = action.toggleEffect;
    if (c.effects.some(effect => !effect.dmManaged && effect.name === definition.name)) {
      c.effects = c.effects.filter(effect => effect.dmManaged || effect.name !== definition.name);
      log.push(`ended ${definition.name}`);
    } else {
      addEffect(c, structuredClone(definition), label);
      log.push(`gained ${definition.name}`);
    }
  }
  if (a.uses && !action.deferSourceUse) {
    const u = c.usage[key] ?? { used: 0, per: a.uses.per };
    u.used++;
    c.usage[key] = u;
  }
  if (action.rollDicePool && a.dicePool) log.push(...rollDicePool(c, a.dicePool, roll));
  if (phase) {
    addEffect(c, { ...structuredClone(phase.effect), group: 'lunar-phases', counter: { value: face, max: 6 }, until: 'session' }, label);
    log.push(`Lunar Phases: ${action.witchAction === 'lunarRoll' ? 'rolled' : 'increased to'} ${face}. ${phase.effect.text}`);
  }
  if (action.companion === 'comfortHope') {
    const gained = Math.min(1, Math.max(0, c.hope.slots - c.hope.on));
    c.hope.on += gained;
    log.push(`gained ${gained} Hope`);
  }
  if (action.companion === 'comfortStress') {
    const cleared = Math.min(1, c.stress.on);
    c.stress.on -= cleared;
    const companionCleared = clearCompanionStress(c, 1);
    log.push(`cleared ${cleared} owner Stress and ${companionCleared} companion Stress`);
  }
  const steps = [...action.steps ?? []];
  if (action.table) {
    const total = roll(action.table.dice);
    const outcome = action.table.outcomes.find(o => total >= o.min && total <= (o.max ?? o.min));
    log.push(`rolled ${action.table.dice} = ${total}${outcome ? `: ${outcome.text}` : ''}`);
    steps.push(...outcome?.steps ?? []);
  }
  if (action.refreshUses) {
    const kinds = action.refreshUses === 'long' ? ['shortRest', 'rest', 'longRest'] : ['shortRest', 'rest'];
    const keys = Object.keys(c.usage).filter(k => kinds.includes(c.usage[k].per) && k !== key);
    for (const k of keys) delete c.usage[k];
    // v2 counters of the same periods (the acting source is v1, so it has none of them).
    const refreshed = keys.length + resetAutomationCounters(c, new Set(kinds as Array<'shortRest' | 'rest' | 'longRest'>));
    log.push(`refreshed ${refreshed} limited feature use${refreshed === 1 ? '' : 's'} as if after a ${action.refreshUses} rest`);
  }
  if (action.doomsday) log.push(...rollDoomsday(c, action.doomsday.effect, label, roll));
  // Report amounts describe the state before this action's steps (Lightning Scarab clears the pool it reports).
  const reportAmount = action.report ? (() => {
    const trait = TRAIT_ORDER.find(name => action.report!.amount === `@${name}`);
    return action.report!.resource ? Math.max(0, costFreeResource) * (action.report!.per ?? 1) : action.report!.dice ? roll(action.report!.dice) : trait ? traitTotal(c, trait) : evalValue(action.report!.amount, c);
  })() : 0;
  for (const step of steps) {
    if (step.fallbackEffect && !(step.resource && track(c, step.resource)) && !resourceDefinitions(c).some(r => r.id === step.resource)) {
      addEffect(c, structuredClone(step.fallbackEffect), label);
      log.push(`gained ${step.fallbackEffect.name}`);
      continue;
    }
    const t = step.resource ? track(c, step.resource) : null;
    const rawAmount = (fallback: number) => typeof step.amount === 'number' ? step.amount
      : step.amount && /\d*d\d+/i.test(step.amount)
        ? roll(step.amount.replace(/@[a-z]+/gi, (value) => String(evalValue(value, c))), step.op === 'clear' && t ? step.resource : undefined)
        : step.amount ? evalValue(step.amount, c) : fallback;
    const amount = (fallback: number) => Math.max(step.minimumAmount ?? 0, rawAmount(fallback));
    if (step.resource === 'scars' || step.resource === 'permanentHp') {
      const n = Math.max(0, amount(1));
      if (step.resource === 'scars') {
        const before = c.scars ?? 0;
        c.scars = step.op === 'clear' ? Math.max(0, before - n) : Math.min(c.hope.total, before + n);
        log.push(`${step.op === 'clear' ? 'healed' : 'gained'} ${Math.abs(c.scars - before)} scar${Math.abs(c.scars - before) === 1 ? '' : 's'}`);
      } else if (step.op !== 'clear') {
        const lost = Math.min(n, Math.max(0, c.hp.slots - (c.permanentHp ?? 0)));
        c.permanentHp = (c.permanentHp ?? 0) + lost;
        c.hp.on = Math.min(c.hp.slots, c.hp.on + lost);
        log.push(`permanently lost ${lost} HP slot${lost === 1 ? '' : 's'}`);
      }
      syncDeathState(c);
      continue;
    }
    if (step.resource && !t) {
      const def = resourceDefinitions(c).find((r) => r.id === step.resource)!;
      const before = c.resources![def.id];
      const n = Math.max(0, step.amount === 'all' ? before : amount(1));
      c.resources![def.id] = step.op === 'gain' ? Math.min(resourceGroupRoom(c, def), before + n) : Math.max(0, before - n);
      log.push(`${step.op === 'gain' ? 'gained' : 'spent'} ${Math.abs(c.resources![def.id] - before)} ${def.label}`);
      continue;
    }
    if (step.op === 'clear' && t && step.resource) {
      const n = step.amount === 'all' ? t.on : amount(1);
      const cleared = Math.min(Math.max(0, t.on - (step.resource === 'hp' ? hpHealingFloor(c) : 0)), Math.max(0, n));
      t.on -= cleared;
      const detail = typeof step.amount === 'string' && step.amount !== 'all' && !/^[+-]?\d+$/.test(step.amount.trim())
        ? ` (${step.amount})` : '';
      log.push(`cleared ${cleared} ${step.resource === 'hp' ? 'HP' : step.resource === 'armor' ? 'Armor Slots' : 'Stress'}${detail}`);
      if (step.resource === 'armor') {
        const overflow = armorOverflowHope(c, Math.max(0, n), cleared);
        if (overflow) log.push(overflow);
      }
    } else if (step.op === 'gain' && t && step.resource) {
      const n = Math.max(0, amount(1));
      const before = t.on;
      t.on = Math.min(t.slots, t.on + n);
      log.push(`gained ${t.on - before} ${step.resource === 'hope' ? 'Hope' : step.resource}`);
    } else if (step.op === 'mark' && t && step.resource) {
      const n = step.amount === 'all' ? t.slots - t.on : Math.max(0, amount(1));
      const before = t.on;
      t.on = Math.min(t.slots, t.on + n);
      log.push(`marked ${t.on - before} ${step.resource === 'hp' ? 'HP' : step.resource === 'armor' ? 'Armor Slots' : step.resource === 'stress' ? 'Stress' : step.resource}`);
    } else if (step.op === 'effect' && step.effect) {
      const form = c.effects.find(e => e.beastform && e.features?.some(f => key === `feat:${f.name}`));
      addEffect(c, { ...step.effect, ...(form ? { requiresEffect: form.name } : {}) }, label);
      log.push(`${step.effect.kind === 'debuff' ? 'afflicted by' : 'gained'} ${step.effect.name}`);
    }
  }
  if (action.endEffect) {
    c.effects = c.effects.filter((e) => e.dmManaged || e.name !== action.endEffect);
    log.push(`ended ${action.endEffect}`);
  }
  if (action.report) log.push(formatText(action.report.text, { amount: Math.max(0, reportAmount) }));
  syncEffectDependencies(c);
  syncDeathState(c);
  const origin = [...c.features, ...c.heritage].find(f => key === `feat:${f.name}`);
  return applyReportLines(action.texts, log, actionTextVars({ actor: c.name, source: label, action,
    origin: origin ? featureRollOrigin(c, origin) : undefined }), cost ? `spent ${cost}` : undefined);
}

/** Doomsday Potion: d12 per Hope slot (2d12 keep highest if marked); below 12 scars the slot, a 12 stops and grants `effect`. */
export function rollDoomsday(c: CharacterSheet, effect: EffectDef, label: string, roll: DiceRoll = rollLocal): string[] {
  const log: string[] = [];
  const slots = c.hope.slots;
  const marked = c.hope.on;
  let scars = 0;
  for (let slot = 0; slot < slots; slot++) {
    const isMarked = slot < marked;
    const first = roll('1d12');
    const result = isMarked ? Math.max(first, roll('1d12')) : first;
    const text = `Hope slot ${slot + 1}${isMarked ? ' (marked, 2d12 keep highest)' : ''}: ${result}`;
    if (result >= 12) {
      const clearedHp = Math.max(0, c.hp.on - hpHealingFloor(c));
      c.hp.on -= clearedHp;
      const clearedStress = c.stress.on;
      c.stress.on = 0;
      addEffect(c, structuredClone(effect), label);
      log.push(`${text}: stopped rolling`, `cleared ${clearedHp} HP and ${clearedStress} Stress`, `gained ${effect.name}`);
      break;
    }
    scars++;
    log.push(`${text}: crossed out (scar)`);
  }
  if (scars) {
    c.scars = (c.scars ?? 0) + scars;
    log.push(`gained ${scars} scar${scars === 1 ? '' : 's'}`);
  }
  if (!slots) log.push('no Hope slots to roll');
  return log;
}

/**
 * Uses up one consumable unit after its sheet action, unless the action keeps it or portions of the unit remain.
 * Consuming a unit refills its portion pools for the next unit; an emptied stack leaves the inventory.
 */
export function useConsumableUnit(c: CharacterSheet, item: CharacterSheet['inventory'][number], action: ActionDef): void {
  if (action.keepItem) return;
  if (action.portions && (c.resources?.[action.portions] ?? 0) > 0) return;
  item.qty = Math.max(0, item.qty - 1);
  for (const id of new Set((item.automation?.actions ?? []).map(a => a.portions).filter((p): p is string => !!p))) {
    const def = item.automation?.resources?.find(r => r.id === id);
    if (def) c.resources = { ...c.resources, [id]: Math.max(0, evalValue(def.initial, c)) };
  }
  if (item.qty <= 0) c.inventory = c.inventory.filter(i => i !== item);
}

/** Replaces `@amount` in an action's cost, steps and damage dice with the amount chosen in its `selectAmount` dialog. */
export function withSelectedAmount<T extends ActionDef>(action: T, amount: number): T {
  const sub = <V>(value: V): V => (typeof value === 'string' ? value.replace(/@amount\b/g, String(amount)) : value) as V;
  return {
    ...action,
    selectedAmount: amount,
    ...(action.cost ? { cost: Object.fromEntries(Object.entries(action.cost).map(([k, v]) => [k, sub(v)])) } : {}),
    ...(action.steps ? { steps: action.steps.map(step => ({ ...step, amount: sub(step.amount) })) } : {}),
    ...(action.damage ? { damage: { ...action.damage, dice: sub(action.damage.dice) } } : {}),
  };
}

/** Parses a weapon damage string like "d8+1" or "1d10+2" against the proficiency (dice count). */
export function damageExpression(damage: string, proficiency: number, extra: RollBonus, pool?: Automation['damage'], fixed = false): string {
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
export type ExtraDamagePool = NonNullable<Automation['damage']> & { label: string; rollSource?: RollSource };

export function damagePool(c: CharacterSheet, weapon: CharacterSheet['activeWeapons'][number], extra: readonly ExtraDamagePool[] = []): Automation['damage'] {
  const pools = [weapon.automation?.damage, ...c.effects.map(e => e.damage), ...extra]
    .filter((p): p is NonNullable<Automation['damage']> => !!p && (!p.proficiencyOnly || !weapon.fixedDice));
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
export function weaponDamageRules(c: CharacterSheet, weapon: Weapon, extra: readonly ExtraDamagePool[] = []): { onesAs?: number; onesBonus?: number; explode?: 'once' | 'repeat'; label?: string } | undefined {
  const pool = damagePool(c, weapon, extra);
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

export interface AvailableRollTrigger { key: string; source: string; automation: Automation; trigger: RollTrigger }

export function effectCounterMax(c: CharacterSheet, effect: EffectDef): number {
  const counter = effect.counter;
  const level = Object.keys(counter?.maxByLevel ?? {}).map(Number).filter(n => n <= c.level).sort((a, b) => b - a)[0];
  return level === undefined ? counter?.max ?? 0 : counter!.maxByLevel![String(level)];
}

export function effectCounterText(c: CharacterSheet, name: string): string {
  const effect = c.effects.find(e => e.name === name && e.counter);
  return effect ? `${effect.counter!.value} / d${effectCounterMax(c, effect)}` : 'Inactive';
}

function triggerApplies(c: CharacterSheet, t: RollTrigger, ctx: RollContext): boolean {
  if (t.damageSource && (ctx.kind !== 'damage' || ctx.damageSource !== t.damageSource)) return false;
  if (t.spellDomain && !activeCards(c).some(card => card.domain === t.spellDomain
    && ctx.source.split(',').includes(`card:${card.name}`))) return false;
  if (t.containsDie !== undefined && !ctx.dice?.includes(t.containsDie)) return false;
  if (t.deathrunResult && !ctx.deathrun) return false;
  if (t.weaponDamage && (!ctx.weapon || ctx.kind !== 'damage' || ctx.source.split(',').includes('spelldamage'))) return false;
  if (t.criticalOnly && (ctx.kind === 'damage' || ctx.hope < 1 || ctx.hope !== ctx.fear)) return false;
  if (!loadoutDomainMatches(c, t.loadoutDomain)) return false;
  if (t.successIfKnown && ctx.difficulty !== undefined && ctx.hope !== ctx.fear && ctx.total < ctx.difficulty) return false;
  if (t.failedOnly && (ctx.hope === ctx.fear || ctx.difficulty !== undefined && ctx.total >= ctx.difficulty)) return false;
  if (t.rerollResourceDice && (!(ctx.source.split(',').some(target => target === 'attack' || target === 'damage'))
      || !ctx.resourceOnes?.includes(t.rerollResourceDice))) return false;
  const targets = ctx.source.split(',');
  const profile = targets.find(tag => tag.startsWith('weaponProfile:'))?.slice('weaponProfile:'.length);
  const weapons = activeWeapons(c).map(w => profile && w.name === ctx.weapon ? weaponWithProfile(w, profile) : w);
  if (t.primaryWeapon && !weapons.some(w => w.slot === 'Primary' && w.name === ctx.weapon)) return false;
  if (t.spendFavor && ctx.difficulty !== undefined && ctx.total < ctx.difficulty) return false;
  const magic = targets.includes('magicdamage') || targets.includes('spelldamage')
    || weapons.some(w => w.name === ctx.weapon && w.damageType === 'magic');
  if (t.magicOnly && !magic) return false;
  if (t.magicAction && !(targets.includes('spellcast') || targets.includes('attack') && magic)) return false;
  if (t.on === 'companion' && !companionAvailable(c)) return false;
  if (t.swapDuality && (ctx.kind === 'damage' || ctx.hope === ctx.fear)) return false;
  const companion = companionWeapon(c);
  if (t.weaponRange && ![...weapons, ...(companion ? [companion] : [])].some(w => w.name === ctx.weapon && w.range.toLowerCase() === t.weaponRange!.toLowerCase())) return false;
  if (t.weaponRanges && !weapons.some(w => w.name === ctx.weapon && t.weaponRanges!.some(range => range.toLowerCase() === w.range.toLowerCase()))) return false;
  if (t.excludeRolls?.some((target) => ctx.source.split(',').includes(target))) return false;
  if (t.on === 'duality' && ctx.kind === 'damage') return false;
  if (t.on === 'trait' && !targets.some(target => target.startsWith('trait:'))) return false;
  if (t.on !== 'any' && t.on !== 'duality' && t.on !== 'trait' && !targets.includes(t.on)) return false;
  if (t.requiresEffect && !c.effects.some((e) => e.name === t.requiresEffect)) return false;
  if (t.requiresResource && (c.resources?.[t.requiresResource] ?? 0) <= 0) return false;
  if (t.resourceEmpty && (c.resources?.[t.resourceEmpty] ?? 0) > 0) return false;
  if (t.weapon && t.weapon !== ctx.weapon) return false;
  if (t.weaponAttack && (!ctx.weapon || !ctx.source.split(',').includes('attack'))) return false;
  if (ctx.kind === 'damage' && t.when && t.when !== 'always') return false;
  // Without a known difficulty any roll but a critical may have failed (Hope rolls included); the table confirms it.
  const failed = ctx.hope !== ctx.fear && (ctx.difficulty === undefined || ctx.total < ctx.difficulty);
  switch (t.when ?? 'always') {
    case 'fear': return ctx.hope !== ctx.fear && (ctx.outcome ? ctx.outcome === 'fear' : ctx.fear > ctx.hope);
    case 'hopeOrCritical': return ctx.hope === ctx.fear || (ctx.outcome ? ctx.outcome === 'hope' : ctx.hope > ctx.fear);
    case 'hope': return ctx.hope !== ctx.fear && (ctx.outcome ? ctx.outcome === 'hope' : ctx.hope > ctx.fear);
    case 'failure': return failed;
    case 'success': {
      const difficulty = t.difficulty ?? ctx.difficulty;
      return difficulty !== undefined && (ctx.hope === ctx.fear || ctx.total >= difficulty);
    }
    case 'hopeDie': return ctx.hope === t.die;
    case 'dieMatches': {
      const n = t.matchResource ? c.resources?.[t.matchResource] ?? 0 : 0;
      return n > 0 && (ctx.hope === n || ctx.fear === n);
    }
    default: return true;
  }
}

/** Chat section of a roll button: its own `rollSection`, otherwise derived from whether the trigger's feature made the roll. */
export function rollTriggerSection(t: AvailableRollTrigger, rollSource: string): RollActionSection {
  if (t.trigger.rollSection) return t.trigger.rollSection;
  const tags = rollSource.split(',');
  const own = !!t.trigger.damageSource || /^(card|feat|featureAction|option):/.test(t.trigger.on)
    || tags.some(tag => tag === t.key || tag.startsWith(`featureAction:${t.key}:`));
  if (!own) return 'other';
  return t.trigger.damage || t.trigger.resourceRoll || t.trigger.spentTokenDamage ? 'result' : 'feature';
}

/** Buttons the character's features offer on a finished roll. */
export function availableRollTriggers(c: CharacterSheet, ctx: RollContext): AvailableRollTrigger[] {
  const sources: Array<{ key: string; name: string; auto?: Automation }> = [
    ...(c.activeArmor ? [{ key: `armor:${c.activeArmor.name}`, name: c.activeArmor.name, auto: c.activeArmor.automation }] : []),
    ...activeWeapons(c).map((w) => ({ key: `weapon:${w.name}`, name: w.name, auto: w.automation })),
    ...activeFeatures(c).map((f) => ({ key: `feat:${f.name}`, name: f.name, auto: f.automation })),
    ...c.heritage.map((f) => ({ key: `feat:${f.name}`, name: f.name, auto: f.automation })),
    ...activeCardSources(c),
    ...c.inventory.filter((i) => i.qty > 0).map((i) => ({ key: `item:${i.name}`, name: i.name, auto: i.automation })),
    ...c.effects.filter(e => actorAutomationAvailable(e.sourceActorId)).map((e) => ({ key: `effect:${e.id}`, name: e.name, auto: { rollTriggers: e.rollTriggers } })),
  ];
  return sources.flatMap((s) => [...(s.auto?.rollTriggers ?? []), ...(s.auto?.conditionalRollTriggers ?? [])].filter((t) => !t.automatic && triggerApplies(c, t, ctx))
    .filter((t) => !s.key.startsWith('weapon:') || t.primaryWeapon || t.anyWeapon || ctx.weapon === s.name)
    .map((trigger) => ({ key: s.key, source: s.name,
      automation: trigger.usesSource === false ? { ...s.auto!, uses: undefined } : s.auto!, trigger })));
}
