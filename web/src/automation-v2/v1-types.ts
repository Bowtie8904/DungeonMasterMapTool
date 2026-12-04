// The retired version-1 automation shapes (task M5: moved out of engine.ts). There is no v1 interpreter: these types describe
// saved and catalog data still typed in v1 form (a row's `automation` before conversion, stored v1 effect instances) for the
// converter (convert-v1.ts), the data migration and the frozen v1 references of the parity tests. Contract: docs/AUTOMATION_V2.md.

import type { Until, RollActionSection, ManualStat, DamagePool, RestKind, SheetCondition } from '../daggerheart/engine';
import type { CharacterSheet, Feature, Weapon, TraitName } from '../daggerheart/data';
import type { MitigationOption } from '../daggerheart/damage';
import type { CompanionRules } from '../daggerheart/companion';
import type { ActionTexts } from '../daggerheart/texts';

export type Resource = string;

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
  helpAlly?: { die: import('../daggerheart/data').AdvantageDie; spellcastOnly?: boolean };
  disadvantageDie?: import('../daggerheart/data').AdvantageDie;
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
  helpAlly?: { die: import('../daggerheart/data').AdvantageDie; spellcastOnly?: boolean; description?: string };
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
  helpAllyDie?: import('../daggerheart/data').AdvantageDie;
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
  advantageDie?: import('../daggerheart/data').AdvantageDie;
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
  helpAllyDie?: { die: import('../daggerheart/data').AdvantageDie; markedHp?: number };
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
