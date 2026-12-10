// Daggerheart character sheet model, mock character and pure rule helpers.
// Rules content follows the Daggerheart SRD 1.0 (Darrington Press Community Gaming License).

import type { ActiveEffect } from './engine';
import type { Reset } from '../automation/schema';
import { syncDeathState } from './death';
import { migrateVitality } from './vitality';
import { fillLegacyOrigins, type FeatureOrigin } from './feature-origin';
import { syncAutomationState, type AutomationState } from './automation-state';
import { ignoresBurden } from './creation-declarations';
import type { Automation } from '../automation/schema';

export type TraitName = 'Agility' | 'Strength' | 'Finesse' | 'Instinct' | 'Presence' | 'Knowledge';

export interface Trait {
  name: TraitName;
  mod: number;
  marked: boolean;
  spellcast?: boolean;
}

export interface Track {
  /** usable slots */
  slots: number;
  /** pips shown (the rest are locked until gained through advancement) */
  total: number;
  /** marked pips */
  on: number;
}

export interface Weapon {
  /** Per-sheet source instance identity of an owned row (automation-state.ts). */
  instanceId?: string;
  pairedItem?: string;
  image?: string;
  catalog?: CatalogLink;
  generated?: string;
  name: string;
  slot: 'Primary' | 'Secondary';
  damageType: 'phys' | 'magic';
  trait: TraitName;
  range: string;
  damage: string;
  hands: 1 | 2;
  tier: number;
  feature?: { name: string; text: string };
  automation?: Automation;
  /** Spell damage with a fixed dice count instead of Proficiency dice. */
  fixedDice?: boolean;
  /** The catalog's `weapon.throwable`: the sheet offers a Throw attack (Finesse, Very Close) that unequips the weapon. */
  throwable?: boolean;
  /** The catalog's `weapon.classifiers` (`arrows`, `ammunition`, `firearm`...): hidden, read by roll triggers' `weaponClassifiers`. */
  classifiers?: string[];
  /** Attached items (Bloodstone, Gems...) and the pre-attachment values restored when the last one is detached. */
  attachments?: GearAttachment[];
  attachmentBase?: { feature?: Weapon['feature']; automation?: Automation; trait?: TraitName };
  /** Transient: label of the alternate statistics (Versatile) this roll uses; never saved. */
  profile?: string;
  /** Transient: the weapon as thrown (Finesse, Very Close; rolls carry the `thrown` tag); never saved. */
  thrown?: boolean;
  /** Transient: attack-linked replacement damage die size (Devastating); never saved. */
  dieOverride?: number;
  /** Transient: extra damage dice of a feature weapon the sheet builds for a `requestDamage` (`generated: "feature"`); never saved. */
  featureExtraDice?: number;
}

export interface Armor {
  instanceId?: string;
  image?: string;
  catalog?: CatalogLink;
  name: string;
  /** Armor Score: usable armor slots */
  score: number;
  /** Base damage thresholds printed on the armor (level is added on top) */
  major?: number;
  severe?: number;
  tier: number;
  feature?: { name: string; text: string };
  automation?: Automation;
  attachments?: GearAttachment[];
  attachmentBase?: { feature?: Armor['feature']; automation?: Automation };
}

/** An inventory item attached to a weapon or armor; detaching returns this unit to the inventory. */
export interface GearAttachment {
  item: InventoryItem;
}

export interface InventoryItem {
  instanceId?: string;
  pairedWeapon?: string;
  image?: string;
  witchTalisman?: { sourceActorId: string; activationId: string };
  /** The host-created item of an itemHolder linked grant (\Effect.linked\); it moves only by an inventory transfer. */
  linkedItem?: { sourceActorId: string; grantId: string };
  catalog?: CatalogLink;
  name: string;
  note?: string;
  type: 'gear' | 'consumable' | 'class item' | 'loot';
  qty: number;
  /** dice expression for a Use button (potions) */
  use?: string;
  capped?: boolean;
  /** Player-authored item: never linked to or refreshed from the compendium, and has no actions. */
  custom?: boolean;
  /**
   * A host-generated item (`potion`: a brewed potion) that carries its own text and automation, never refreshed from the
   * compendium; `potion` is a brewed potion's effects key, which ties its name to its effects.
   */
  generated?: string;
  potion?: string;
  /** Compendium automation: its actions replace the plain dice Use button */
  automation?: Automation;
}

/** One spell of a grimoire. It is an independent feature with its own rules and action buttons. */
export interface Spell {
  name: string;
  text: string;
  automation?: Automation;
}

export interface DomainCard {
  instanceId?: string;
  catalog?: CatalogLink;
  level: number;
  domain: string;
  type: 'Ability' | 'Spell' | 'Grimoire';
  name: string;
  text: string;
  recall: number;
  spellcast?: TraitName;
  banishDifficulty?: number;
  permanentlyVaulted?: boolean;
  borrowedCard?: { sourceActorId: string; sourceActorName: string; card: DomainCard };
  automation?: Automation;
  /** Grimoires only: the individual spells that make up `text` */
  spells?: Spell[];
}

export interface Feature {
  instanceId?: string;
  catalog?: CatalogLink;
  source: string;
  /** Where the row comes from, as data; the shown `source` text is never read to decide anything. */
  origin?: FeatureOrigin;
  name: string;
  text: string;
  hope?: boolean;
  cost?: number;
  automation?: Automation;
}

export interface CatalogLink {
  category: string;
  id: string;
  feature?: number;
  featureId?: string;
  values: Record<string, unknown>;
}

export interface Experience {
  name: string;
  mod: number;
}

/** Everything the player decided in the Character Mancer, kept so the choices can be reviewed and edited. */
export interface CreationChoices {
  backgroundDetails?: Record<string, string>;
  element?: string;
  companion?: CompanionChoices;
  stances?: string[];
  className: string;
  /** Compendium name of the subclass, e.g. "Ranger: Wayfinder" */
  subclass: string;
  ancestry: string;
  /** Mixed Ancestry: the ancestry that supplies the second feature */
  ancestry2?: string;
  ancestryFeature?: string;
  community: string;
  /** Optional transformation (Hope & Fear); a character can only have one */
  transformation?: string;
  traits: Record<TraitName, number>;
  primary: string;
  secondary?: string;
  armor: string;
  potion: 'health' | 'stamina';
  classItem: string;
  experiences: string[];
  /** Original creation Experience index chosen for a permanent creation bonus. */
  experienceBonusIndex?: number;
  cards: string[];
  /** Question and answer, one entry per background question */
  background: Array<{ question: string; answer: string }>;
  connections: Array<{ question: string; answer: string }>;
  name: string;
  pronouns: string;
  description: string;
}

export type AdvancementType = 'traits' | 'hp' | 'stress' | 'experiences' | 'card' | 'evasion' | 'subclass' | 'proficiency' | 'multiclass' | 'combo';

export interface Advancement {
  type: AdvancementType;
  /** traits: the two raised traits */
  traits?: TraitName[];
  /** experiences: indices of the two raised Experiences */
  experiences?: number[];
  /** card: extra domain card (compendium name) */
  card?: string;
  /** multiclass: class, one of its domains and the subclass whose Foundation card is gained */
  multiclass?: { className: string; domain: string; subclass: string };
}

export interface LevelUpRecord {
  backgroundDetails?: Record<string, string>;
  companionTraining?: CompanionTraining[];
  companionExperience?: string;
  stances?: string[];
  /** Level reached */
  level: number;
  /** Tier achievement: the new Experience gained at levels 2, 5 and 8 */
  experience?: string;
  advancements: Advancement[];
  /** Domain card acquired in step four (compendium name) */
  card?: string;
  /** Optional swap of a previously acquired card for another of equal or lower level */
  swap?: { out: string; in: string };
}

export interface CharacterSheet {
  /** Character-local bookmarks; inactive equipment/cards retain their keys. */
  quickAccessFavorites?: string[];
  element?: string;
  companion?: RangerCompanion;
  knownStances?: string[];
  brawlerTrait?: TraitName;
  /** The trait of the default unarmed attack (Strength or Finesse); unset uses the higher of the two. */
  unarmedTrait?: UnarmedTrait;
  /** Authoritative marker supplied by the actor's host, not a player toggle. */
  testingCharacter?: boolean;
  vitalityBenefits?: Array<'hp' | 'stress' | 'thresholds'>;
  vitalityEffectRemoved?: boolean;
  /** One-save edit-mode intent; the host checks the current sheet version and reversals. */
  vitalityRemoval?: { effectId: string; editMode: true };
  testingBuild?: TestingBuild;
  /** Host-owned transfer generation; stale inventory saves are rejected. */
  inventoryRevision?: number;
  compendiumRevision?: number;
  /** Character Mancer state; absent for sheets that were never created with it */
  mancer?: { done: boolean; choices?: CreationChoices };
  levelUps?: LevelUpRecord[];
  name: string;
  pronouns: string;
  className: string;
  subclass: string;
  domains: string[];
  ancestry: string;
  community: string;
  ancestryFeature?: string;
  /** Optional transformation (Hope & Fear); its features are in `heritage` */
  transformation?: string;
  player: string;
  level: number;
  /** Base Evasion from the class; armor and effects are added by derivedStats */
  evasion: number;
  /** Consecutive short rests since the last long rest (a party must take a long rest after three) */
  shortRestsInRow?: number;
  /** Active buffs and debuffs (Effects tab) */
  effects: ActiveEffect[];
  /** Limited-use counters keyed by source (features, cards, items) */
  /** Saved use counters by source key; an automation source's declared counters are seeded from them (automation-state.ts). */
  usage: Record<string, { used: number; per: Reset }>;
  /** Current custom spendable pools. Definitions live on active automation sources. */
  resources?: Record<string, number>;
  /** Generic source-namespaced automation state; unreadable values are preserved (see automation-state.ts). */
  automationState?: AutomationState;
  /** Next free row `instanceId` number; IDs are never reused within a sheet (see automation-state.ts). */
  nextInstanceId?: number;
  armorTrack: Track;
  hp: Track;
  stress: Track;
  hope: Track;
  scars?: number;
  permanentHp?: number;
  /** HP/Stress slots currently added or removed by hpSlots/stressSlots effect modifiers. */
  capacityApplied?: { hp: number; stress: number };
  spectralBlocked?: boolean;
  deathNarrative?: string;
  pendingDeathRoll?: { id: number; ts: number };
  longRestRevision?: number;
  proficiency: Track;
  traits: Trait[];
  experiences: Experience[];
  features: Feature[];
  heritage: Feature[];
  activeWeapons: Weapon[];
  activeArmor?: Armor;
  carriedWeapons: Weapon[];
  carriedArmor: Armor[];
  gold: number;
  inventory: InventoryItem[];
  loadout: DomainCard[];
  vault: DomainCard[];
  description: Record<string, string>;
  otherDetails: string;
  notes: string;
  backgroundQuestions: string[];
  connections: string[];
}

export interface CompanionChoices {
  name: string;
  animal: string;
  attack: string;
  damageType: 'phys' | 'magic';
  experiences: string[];
}

export interface CompanionTraining {
  id: string;
  experience?: number;
  increase?: 'damage' | 'range';
}

export interface RangerCompanion extends CompanionChoices {
  experienceStats: Experience[];
  training: CompanionTraining[];
  stress: Track;
  evasion: number;
  damage: string;
  range: string;
  unavailable?: boolean;
  bondedAttempted?: boolean;
}

export const TRAIT_ACTIONS: Record<TraitName, string> = {
  Agility: 'Sprint, Leap, Maneuver',
  Strength: 'Lift, Smash, Grapple',
  Finesse: 'Control, Hide, Tinker',
  Instinct: 'Perceive, Sense, Navigate',
  Presence: 'Charm, Perform, Deceive',
  Knowledge: 'Recall, Analyze, Comprehend',
};

export const TRAIT_ORDER: TraitName[] = ['Agility', 'Strength', 'Finesse', 'Instinct', 'Presence', 'Knowledge'];

/**
 * `Weapon.generated` of the active weapon a source grants while no other weapon is active (automation
 * `generatedWeapon`). Whatever its name, the value marks any source-granted weapon; saved sheets and older clients read it
 * unchanged.
 */
export const SOURCE_WEAPON = 'brawler';

/**
 * `Weapon.generated` of the default unarmed attack every character has while no weapon is active and no source grants
 * one (a source-granted weapon such as Brawler's Strike replaces it).
 */
export const UNARMED_WEAPON = 'unarmed';

/** The traits the default unarmed attack may use. */
export const UNARMED_TRAITS = ['Strength', 'Finesse'] as const;
export type UnarmedTrait = typeof UNARMED_TRAITS[number];

/** Whether a weapon row is the default unarmed attack. */
export function isUnarmedWeapon(w: Pick<Weapon, 'generated'>): boolean {
  return w.generated === UNARMED_WEAPON;
}

/** Whether a weapon row is a source-granted weapon. */
export function isSourceWeapon(w: Pick<Weapon, 'generated'>): boolean {
  return w.generated === SOURCE_WEAPON;
}

/** The name of the character's active source-granted weapon while it is the only active weapon (its own modifiers apply then). */
export function activeGeneratedWeapon(c: Pick<CharacterSheet, 'activeWeapons'>): string | undefined {
  return c.activeWeapons.length === 1 && isSourceWeapon(c.activeWeapons[0]) ? c.activeWeapons[0].name : undefined;
}

/** The class, domain and subclass of every multiclass advancement taken so far. */
export function multiclassesOf(c: CharacterSheet): Array<{ className: string; domain: string; subclass: string }> {
  if (c.testingCharacter) return c.testingBuild?.multiclasses ?? [];
  return (c.levelUps ?? []).flatMap((l) => l.advancements).flatMap((a) => (a.type === 'multiclass' && a.multiclass?.className ? [a.multiclass] : []));
}

export type TestingStage = 'foundation' | 'specialization' | 'mastery';

export interface TestingBuild {
  className: string;
  subclass: string;
  stage: TestingStage;
  level: number;
  ancestry: string;
  ancestry2?: string;
  ancestryFeature?: string;
  community: string;
  transformation?: string;
  multiclasses: Array<{ className: string; subclass: string; stage: TestingStage; domain: string }>;
}

/** The character tier of a level: 1 at level 1, 2 at levels 2-4, 3 at levels 5-7, 4 from level 8 (the host: `Rules.tier`). */
export function tierOf(level: number): number {
  if (level <= 1) return 1;
  if (level <= 4) return 2;
  if (level <= 7) return 3;
  return 4;
}

export function handsUsed(c: CharacterSheet): number {
  if (ignoresWeaponBurden(c)) return 0;
  return c.activeWeapons.reduce((n, w) => n + w.hands, 0);
}

export function ignoresWeaponBurden(c: CharacterSheet): boolean {
  return [...c.features, ...c.heritage].some(f => ignoresBurden(f.automation));
}

export function shortTrait(t: TraitName): string {
  return t.slice(0, 3);
}

export function traitMod(c: CharacterSheet, name: TraitName): number {
  return c.traits.find((t) => t.name === name)?.mod ?? 0;
}

export type Advantage = -1 | 0 | 1;
export type AdvantageDie = 4 | 6 | 8 | 10 | 12 | 20 | 100;

/** Builds the Hope/Fear expression plus an optional advantage die and modifier. */
export function dualityExpression(mod: number, adv: Advantage, hopeDie: 12 | 20 = 12, fearDie: 12 | 20 = 12, advantageDie: AdvantageDie = 6, disadvantageDie: AdvantageDie = 6): string {
  let e = hopeDie === 12 && fearDie === 12 ? '2d12' : `1d${hopeDie}+1d${fearDie}`;
  if (adv === 1) e += `+1d${advantageDie}`;
  else if (adv === -1) e += `-1d${disadvantageDie}`;
  if (mod > 0) e += `+${mod}`;
  else if (mod < 0) e += `${mod}`;
  return e;
}

export interface DualityResult {
  hope: number;
  fear: number;
  advantage: number;
  mod: number;
  total: number;
  outcome: 'crit' | 'hope' | 'fear';
}

/** Interprets host roll dice (Hope, Fear, optional signed advantage die) for a duality roll. */
export function dualityResult(rolls: number[], total: number): DualityResult {
  const [hope = 0, fear = 0, advantage = 0] = rolls;
  const mod = total - rolls.reduce((a, b) => a + b, 0);
  return { hope, fear, advantage, mod, total, outcome: hope === fear ? 'crit' : hope > fear ? 'hope' : 'fear' };
}

export function dualitySucceeds(r: DualityResult, difficulty: number): boolean {
  return r.outcome === 'crit' || r.total >= difficulty;
}


/** A blank level 1 sheet: nothing chosen yet, so the sheet offers the Character Mancer. */
export const COMMON_BACKGROUND_FIELDS = ['Name', 'Pronouns', 'Age', 'Height', 'Physique', 'Eyes', 'Hair', 'Skin / Fur', 'Attire', 'Attitude'];

export function emptyCharacter(name: string): CharacterSheet {
  return {
    mancer: { done: false },
    levelUps: [],
    name,
    pronouns: '',
    className: '',
    subclass: '',
    domains: [],
    ancestry: '',
    community: '',
    player: '',
    level: 1,
    evasion: 0,
    effects: [],
    usage: {},
    armorTrack: { slots: 0, total: 12, on: 0 },
    hp: { slots: 0, total: 12, on: 0 },
    stress: { slots: 6, total: 12, on: 0 },
    hope: { slots: 6, total: 6, on: 2 },
    proficiency: { slots: 6, total: 6, on: 1 },
    traits: TRAIT_ORDER.map((n) => ({ name: n, mod: 0, marked: false })),
    experiences: [],
    features: [],
    heritage: [],
    activeWeapons: [],
    carriedWeapons: [],
    carriedArmor: [],
    gold: 0,
    inventory: [],
    loadout: [],
    vault: [],
    description: Object.fromEntries(COMMON_BACKGROUND_FIELDS.map(field => [field, field === 'Name' ? name : ''])),
    otherDetails: '',
    notes: '',
    backgroundQuestions: [],
    connections: [],
  };
}

/** Fills fields missing from a stored sheet (older saves) with the blank defaults. */
export function normalizeSheet(stored: Partial<CharacterSheet>, name: string): CharacterSheet {
  const base = emptyCharacter(name);
  const sheet = { ...base, ...stored } as CharacterSheet;
  if (!stored.mancer) sheet.mancer = { done: true };
  migrateVitality(sheet);
  // A class or heritage row without an origin gets the one its source text named.
  fillLegacyOrigins(sheet.features);
  fillLegacyOrigins(sheet.heritage);
  syncDeathState(sheet);
  syncAutomationState(sheet, { copyRows: true });
  return sheet;
}

export function mockCharacter(): CharacterSheet {
  const flexible = { name: 'Flexible', text: '+1 to Evasion.' };
  return {
    name: 'Mira Ashvale',
    pronouns: 'she/her',
    className: 'Ranger',
    subclass: 'Wayfinder',
    domains: ['Bone', 'Sage'],
    ancestry: 'Human',
    community: 'Wildborne',
    player: '',
    level: 3,
    evasion: 12,
    effects: [],
    usage: {},
    armorTrack: { slots: 3, total: 12, on: 1 },
    hp: { slots: 6, total: 12, on: 2 },
    stress: { slots: 6, total: 12, on: 1 },
    hope: { slots: 6, total: 6, on: 4 },
    proficiency: { slots: 6, total: 6, on: 2 },
    traits: [
      { name: 'Agility', mod: 2, marked: false },
      { name: 'Strength', mod: -1, marked: false },
      { name: 'Finesse', mod: 1, marked: true },
      { name: 'Instinct', mod: 1, marked: true, spellcast: true },
      { name: 'Presence', mod: 0, marked: false },
      { name: 'Knowledge', mod: 0, marked: false },
    ],
    experiences: [
      { name: 'Raised by Wolves', mod: 2 },
      { name: 'Pathfinder', mod: 2 },
      { name: 'Fast Learner, always the first to pick up a new trick on the trail', mod: 2 },
    ],
    features: [
      { source: 'Class feature - Ranger', origin: { kind: 'class', name: 'Ranger' }, name: 'Class feature name', text: 'Feature text comes from the class data.' },
      { source: 'Hope feature - spend 3 Hope', name: 'Class Hope feature', text: 'Class Hope feature text comes from the class data.', hope: true, cost: 3 },
      { source: 'Subclass foundation - Wayfinder', origin: { kind: 'subclass', name: 'Wayfinder', stage: 'foundation' }, name: 'Foundation feature (Spellcast: Instinct)', text: 'Foundation feature text and Spellcast trait come from the subclass card.' },
    ],
    heritage: [
      { source: 'Ancestry - Human (first)', origin: { kind: 'ancestry', name: 'Human', slot: 'first' }, name: 'Ancestry feature one', text: 'Text from the ancestry card.' },
      { source: 'Ancestry - Human (second)', origin: { kind: 'ancestry', name: 'Human', slot: 'second' }, name: 'Ancestry feature two', text: 'Ancestry feature text.' },
      { source: 'Community - Wildborne', origin: { kind: 'community', name: 'Wildborne' }, name: 'Community feature', text: 'Community feature text from the community card.' },
    ],
    activeWeapons: [{ name: 'Shortbow', slot: 'Primary', damageType: 'phys', trait: 'Agility', range: 'Far', damage: '2d6+3', hands: 2, tier: 1 }],
    activeArmor: { name: 'Gambeson Armor', score: 3, major: 5, severe: 11, tier: 1, feature: flexible },
    carriedWeapons: [
      { name: 'Dagger', slot: 'Secondary', damageType: 'phys', trait: 'Finesse', range: 'Melee', damage: 'd8+1', hands: 1, tier: 1 },
      {
        name: 'Hunting Knife', slot: 'Primary', damageType: 'phys', trait: 'Agility', range: 'Melee', damage: 'd8+2', hands: 1, tier: 1,
        feature: { name: 'Quick', text: 'Mark Stress to target another creature in range' },
      },
    ],
    carriedArmor: [{ name: 'Leather Armor', score: 3, major: 6, severe: 13, tier: 1, feature: flexible }],
    gold: 12,
    inventory: [
      { name: 'Torch', note: 'Starting kit', type: 'gear', qty: 1 },
      { name: '50 feet of rope', type: 'gear', qty: 1 },
      { name: 'Basic supplies', type: 'gear', qty: 1 },
      { name: 'Minor Health Potion', note: 'Clear 1d4 HP', type: 'consumable', qty: 2 },
      { name: 'Minor Stamina Potion', note: 'Clear 1d4 Stress', type: 'consumable', qty: 5, capped: true },
      { name: 'Class item', note: 'Listed on the class character guide', type: 'class item', qty: 1 },
      { name: 'Silver Locket', note: 'Loot - Uncommon', type: 'loot', qty: 1 },
    ],
    loadout: [
      { level: 1, domain: 'Bone', type: 'Ability', name: 'Sample Bone Ability', text: 'Card feature text appears here from the domain card data.', recall: 1 },
      { level: 1, domain: 'Sage', type: 'Spell', name: 'Sample Sage Spell', text: 'Card feature text. Spells can start a Spellcast roll.', recall: 1, spellcast: 'Instinct' },
      { level: 3, domain: 'Bone', type: 'Ability', name: 'Sample Level 3 Card', text: 'Card feature text. Usage limits can be ticked here.', recall: 2 },
    ],
    vault: [{ level: 2, domain: 'Sage', type: 'Spell', name: 'Sample Vault Card', text: 'Card feature text.', recall: 1 }],
    description: { Name: 'Mira Ashvale', Pronouns: 'she/her', Age: '29', Height: '5\'7"', Eyes: 'Grey', Hair: 'Black, braided', Skin: 'Tanned', Attire: 'Green travel cloak' },
    otherDetails: 'Scar across the left hand, carries a wolf-tooth charm.',
    notes: '',
    backgroundQuestions: ['', '', ''],
    connections: ['', ''],
  };
}
