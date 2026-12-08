import type { CharacterSheet, CompanionChoices, CompanionTraining, Feature, RangerCompanion, Weapon } from './data';
import type { DiceRoll } from './engine';
import { rollFaces } from '../dice3d/physical-roll';
import { hpHealingFloor } from './death';
import { featureOrigin } from './feature-origin';
import type { Automation } from '../automation/schema';
import { companionText } from '../automation/required-texts';
import { isAutomation, type CompanionText, type CompanionTexts } from '../automation/schema';
import { sharedJoin, sharedText } from './text-catalog';

export interface CompanionOption {
  id: string;
  name: string;
  text: string;
  max: number;
  choose?: 'experience' | 'attack';
  stat?: 'hope' | 'stress' | 'evasion';
  value?: number;
  automation?: Automation;
}

export interface CompanionRules {
  evasion: number;
  stress: number;
  maxStress: number;
  damage: string;
  range: string;
  dice: string[];
  ranges: string[];
  options: CompanionOption[];
}

// A source declares the companion as a `companion` step (an unconditional passive rule of its
// automation); `companionTraining` likewise. Its options name their capabilities (`stat: "hope"`, `armored`, `rescue`).
// See "Companion lifecycle" in docs/AUTOMATION_V2_SCHEMA.md.

type V2Companion = CompanionRules & { type: 'companion'; options: (CompanionOption & { armored?: true; rescue?: true })[] };

/** The steps of an automation's unconditional passive rules of the given type (declarations the sheet reads). */
function declarations<T>(automation: { rules: unknown }, type: string): T[] {
  if (!Array.isArray(automation.rules)) return [];
  return automation.rules.flatMap((rule: unknown) => {
    const item = rule as { trigger?: { type?: unknown }; condition?: unknown; steps?: unknown };
    if (!item || item.trigger?.type !== 'passive' || item.condition !== undefined || !Array.isArray(item.steps)) return [];
    return item.steps.filter((step: unknown) => !!step && (step as { type?: unknown }).type === type) as T[];
  });
}

/** The companion rules an automation declares (its `companion` step), or undefined. */
export function companionDeclaration(automation: unknown): V2Companion | undefined {
  return isAutomation(automation) ? declarations<V2Companion>(automation, 'companion')[0] : undefined;
}

/** The extra companion training picks an automation grants (its `companionTraining` step). */
export function companionTrainingCount(automation: unknown): number {
  return isAutomation(automation) ? declarations<{ count: number }>(automation, 'companionTraining')[0]?.count ?? 0 : 0;
}

/** What training an option gives beyond its own fields: extra owner Hope slots, the Armored and the last-HP rescue capabilities. */
export function optionCapabilities(option: CompanionOption): { hope: number; armored: boolean; rescue: boolean } {
  const v2 = option as V2Companion['options'][number];
  return { hope: v2.stat === 'hope' ? v2.value ?? 0 : 0, armored: v2.armored === true, rescue: v2.rescue === true };
}

/** The trained option that gives a capability: its name, or undefined while none is trained. */
function trainedCapability(c: CharacterSheet, capability: 'armored' | 'rescue'): string | undefined {
  const rules = companionRules(c);
  if (!rules || !c.companion) return undefined;
  return rules.options.find(option => optionCapabilities(option)[capability]
    && c.companion!.training.some(t => t.id === option.id))?.name;
}

/** The trained option that lets an owner Armor Slot replace companion Stress (Armored), by name. */
export const armoredTraining = (c: CharacterSheet): string | undefined => trainedCapability(c, 'armored');
/** The trained last-HP rescue option (Bonded), by name. */
export const rescueTraining = (c: CharacterSheet): string | undefined => trainedCapability(c, 'rescue');

/** The trained options that give the owner extra Hope slots, each with its name and slot count, once however often picked. */
export function companionHopeTraining(c: CharacterSheet): { name: string; slots: number }[] {
  const rules = companionRules(c);
  if (!rules || !c.companion) return [];
  return rules.options.filter(option => c.companion!.training.some(t => t.id === option.id))
    .map(option => ({ name: option.name, slots: optionCapabilities(option).hope })).filter(item => item.slots > 0);
}

export function companionRules(c: CharacterSheet): CompanionRules | undefined {
  for (const feature of c.features) {
    const rules = companionDeclaration(feature.automation);
    if (rules) return rules;
  }
  return undefined;
}

export function emptyCompanionChoices(): CompanionChoices {
  return { name: '', animal: '', attack: '', damageType: 'phys', experiences: ['', ''] };
}

export function companionStartLevel(c: CharacterSheet): number {
  // A companion from a multiclass subclass starts at the level of that multiclass (read from the row's origin).
  const row = c.features.find(f => companionDeclaration(f.automation));
  const origin = row && featureOrigin(row);
  if (origin?.kind !== 'multiclass') return 1;
  const record = c.levelUps?.find(r => r.advancements.some(a => a.multiclass && origin.name === a.multiclass.className
    && origin.subclass === a.multiclass.subclass.replace(/^[^:]+:\s*/, '')));
  return record?.level ?? c.level;
}

export function companionEntitlements(c: CharacterSheet): { training: number; experiences: number } {
  const start = companionStartLevel(c);
  const extra = c.features.reduce((n, f) => n + companionTrainingCount(f.automation), 0);
  const earned = Math.max(0, c.level - start + (start > 1 ? 1 : 0)) + extra;
  const milestones = [2, 5, 8].filter(level => level >= start && level <= c.level).length;
  return { training: Math.max(0, earned - (c.companion?.training.length ?? 0)), experiences: 2 + milestones };
}

export function companionChoiceProblems(ch: CompanionChoices, experiences = 2): string[] {
  const p: string[] = [];
  if (!ch.name.trim() || !ch.animal.trim()) p.push('Give your companion a name and animal type.');
  if (!ch.attack.trim()) p.push('Describe your companion\'s standard attack.');
  if (ch.damageType !== 'phys' && ch.damageType !== 'magic') p.push('Choose physical or magic damage.');
  if (ch.experiences.length !== experiences || ch.experiences.some(n => !n.trim())) p.push(`Write ${experiences} companion Experiences.`);
  return p;
}

export function buildCompanion(ch: CompanionChoices, rules: CompanionRules): RangerCompanion {
  return {
    ...structuredClone(ch), name: ch.name.trim(), animal: ch.animal.trim(), attack: ch.attack.trim(),
    experienceStats: ch.experiences.map(name => ({ name: name.trim(), mod: 2 })),
    training: [], stress: { slots: rules.stress, total: rules.maxStress, on: 0 },
    evasion: rules.evasion, damage: rules.damage, range: rules.range,
  };
}

export function companionFeatures(c: CharacterSheet): Feature[] {
  const rules = companionRules(c);
  return (rules?.options ?? []).filter(o => c.companion?.training.some(t => t.id === o.id)).map(o => ({
    source: `Companion - ${c.companion!.name}`, name: o.name, text: o.text, automation: o.automation,
  }));
}

export function hasCompanionTraining(c: CharacterSheet, id: string): boolean {
  return !!companionRules(c) && !!c.companion?.training.some(t => t.id === id);
}

export function companionAvailable(c: CharacterSheet): boolean {
  return !!companionRules(c) && !!c.companion && !c.companion.unavailable && c.companion.stress.on < c.companion.stress.slots;
}

export function companionTrainingProblems(rules: CompanionRules, companion: RangerCompanion, picks: CompanionTraining[], count: number): string[] {
  if (picks.length !== count) return [`Choose ${count} companion training option(s).`];
  const p: string[] = [];
  let damage = companion.damage;
  let range = companion.range;
  const selected = [...companion.training];
  for (const pick of picks) {
    if (!pick) { p.push('Choose an available companion training option.'); continue; }
    const option = rules.options.find(o => o.id === pick.id);
    if (!option || selected.filter(t => t.id === pick.id).length >= option.max) {
      p.push('Choose an available companion training option.');
      continue;
    }
    if (option.choose === 'experience' && (!Number.isInteger(pick.experience) || !companion.experienceStats[pick.experience!])) p.push('Choose a companion Experience to improve.');
    if (option.choose === 'attack') {
      if (pick.increase === 'damage' && rules.dice.indexOf(damage) >= 0 && rules.dice.indexOf(damage) < rules.dice.length - 1) damage = rules.dice[rules.dice.indexOf(damage) + 1];
      else if (pick.increase === 'range' && rules.ranges.indexOf(range) >= 0 && rules.ranges.indexOf(range) < rules.ranges.length - 1) range = rules.ranges[rules.ranges.indexOf(range) + 1];
      else p.push('Choose a damage die or range that can increase by one step.');
    }
    selected.push(pick);
  }
  return p;
}

export function applyCompanionTraining(c: CharacterSheet, picks: CompanionTraining[], count: number): void {
  const rules = companionRules(c);
  if (!rules || !c.companion) throw new Error('Create your companion before choosing training.');
  const problems = companionTrainingProblems(rules, c.companion, picks, count);
  if (problems.length) throw new Error(problems.join(' '));
  const pet = c.companion;
  for (const pick of picks) {
    const option = rules.options.find(o => o.id === pick.id)!;
    if (option.choose === 'experience') pet.experienceStats[pick.experience!].mod++;
    if (option.choose === 'attack') {
      if (pick.increase === 'damage') pet.damage = rules.dice[rules.dice.indexOf(pet.damage) + 1];
      else pet.range = rules.ranges[rules.ranges.indexOf(pet.range) + 1];
    }
    if (option.stat === 'stress') pet.stress.slots = Math.min(pet.stress.total, pet.stress.slots + (option.value ?? 1));
    if (option.stat === 'evasion') pet.evasion += option.value ?? 0;
    pet.training.push(structuredClone(pick));
  }
  syncCompanion(c);
}

export function syncCompanion(c: CharacterSheet): void {
  if (!companionRules(c) && !c.companion) return;
  const pet = c.companion;
  if (pet && pet.stress.on >= pet.stress.slots) pet.unavailable = true;
  if (pet && c.hp.on < c.hp.slots) pet.bondedAttempted = false;
  const extra = companionHopeTraining(c).reduce((sum, option) => sum + option.slots, 0);
  c.hope.total = 6 + extra;
  c.hope.slots = Math.max(0, c.hope.total - (c.scars ?? 0));
  c.hope.on = Math.min(c.hope.on, c.hope.slots);
}

export function companionWeapon(c: CharacterSheet): Weapon | undefined {
  const rules = companionRules(c);
  if (!c.companion || !rules) return undefined;
  const pet = c.companion;
  // The attack row's name is a shared text; its feature is the companion declaration's (a stored declaration without
  // its texts, which validation rejects, shows none rather than wording from code).
  const feature = declaredText(rules, 'weaponFeature'), text = declaredText(rules, 'weaponText');
  return {
    generated: 'companion', name: sharedText('companion.weaponName', { companion: pet.name, attack: pet.attack }), slot: 'Primary', hands: 1,
    damageType: pet.damageType, trait: c.traits.find(t => t.spellcast)?.name ?? 'Agility',
    range: pet.range, damage: pet.damage, tier: 1,
    ...feature !== undefined && text !== undefined && { feature: { name: feature, text } },
  };
}

/** The command text a companion roll's source shows (the companion declaration's), or undefined without one. */
export function companionCommandText(c: CharacterSheet): string | undefined {
  const rules = companionRules(c);
  return rules ? declaredText(rules, 'command') : undefined;
}

/**
 * A companion declaration's text (its step's `texts`), or undefined when a stored copy lacks it (`companionText`
 * throws there).
 */
function declaredText(rules: CompanionRules, field: CompanionText): string | undefined {
  try { return companionText(rules as CompanionRules & { texts?: CompanionTexts }, field); } catch { return undefined; }
}

/**
 * The name of the companion option that lets an owner Armor Slot replace companion Stress: the trained one, else the
 * one the companion declaration offers (no code wording).
 */
export function armoredOptionName(c: CharacterSheet): string {
  return armoredTraining(c) ?? companionRules(c)?.options.find(option => optionCapabilities(option).armored)?.name ?? '';
}

export function markCompanionDamage(c: CharacterSheet, armored = false): string {
  if (!companionAvailable(c)) throw new Error(sharedText('companion.unavailableLongRest'));
  if (armored) {
    const name = armoredTraining(c);
    if (!name || c.armorTrack.on >= c.armorTrack.slots) throw new Error(sharedText('companion.armoredNeedsSlot', { option: armoredOptionName(c) }));
    c.armorTrack.on++;
    return sharedText('companion.armoredMarked', { option: name });
  }
  const pet = c.companion!;
  pet.stress.on++;
  syncCompanion(c);
  return sharedText(pet.unavailable ? 'companion.stressMarkedUnavailable' : 'companion.stressMarked', { companion: pet.name });
}

export function clearCompanionStress(c: CharacterSheet, amount: number): number {
  if (!companionAvailable(c)) return 0;
  const n = Math.min(c.companion!.stress.on, Math.max(0, amount));
  c.companion!.stress.on -= n;
  return n;
}

export function returnCompanion(c: CharacterSheet): string | undefined {
  if (!companionRules(c) || !c.companion?.unavailable) return undefined;
  c.companion.unavailable = false;
  c.companion.stress.on = Math.max(0, c.companion.stress.on - 1);
  return sharedText('companion.returns', { companion: c.companion.name });
}

/**
 * The number of d6 the companion's rescue (Bonded) rolls now: the character marked its last HP and the rescue was not tried
 * for it yet; undefined when no rescue is due.
 */
export function bondedRescueDice(c: CharacterSheet): number | undefined {
  const pet = c.companion;
  if (!pet || c.pendingDeathRoll || hpHealingFloor(c) >= c.hp.slots || !rescueTraining(c) || !companionAvailable(c) || c.hp.on < c.hp.slots || pet.bondedAttempted) return undefined;
  return pet.stress.slots - pet.stress.on;
}

/** The companion's rescue (Bonded), when one is due ({@link bondedRescueDice}): rolls its d6 with `roll` and returns the report line. */
export function resolveBonded(c: CharacterSheet, roll: DiceRoll): string | undefined {
  const count = bondedRescueDice(c);
  const pet = c.companion;
  const rescue = rescueTraining(c);
  if (count === undefined || !pet || !rescue) return undefined;
  pet.bondedAttempted = true;
  const dice = Array.from({ length: count }, () => roll('1d6'));
  pet.stress.on = pet.stress.slots;
  pet.unavailable = true;
  const rescued = dice.includes(6) && c.hp.on > hpHealingFloor(c);
  if (rescued) c.hp.on--;
  return sharedText(rescued ? 'companion.rescued' : 'companion.notRescued', { option: rescue, companion: pet.name, dice: dice.join(sharedJoin('damage.facesJoin')), count });
}

/** The characters whose companion's rescue dice are being thrown (one throw per rescue, however often the sheet renders). */
const rescuing = new WeakSet<CharacterSheet>();

/**
 * Starts the companion's rescue (Bonded) when one is due ({@link bondedRescueDice}): its d6 are thrown physically together,
 * and once they stopped the rescue is applied to `c` with their faces and `settle` gets its report line. Nothing changes while
 * the dice roll, and a sheet that renders again meanwhile does not throw again. When the dice stopped on a sheet that can no
 * longer change (`editable`), nothing is applied; when the rescue is no longer due as thrown (the HP or the companion's Stress
 * changed), `settle` gets undefined and the next render throws again if a rescue is still due.
 */
export function throwBondedRescue(c: CharacterSheet, editable: () => boolean, settle: (line: string | undefined) => void): void {
  const count = bondedRescueDice(c);
  if (count === undefined || rescuing.has(c)) return;
  rescuing.add(c);
  void rollFaces(Array.from({ length: count }, () => 6)).then(faces => {
    rescuing.delete(c);
    if (!editable()) return;
    if (bondedRescueDice(c) !== count) { settle(undefined); return; }
    let at = 0;
    settle(resolveBonded(c, () => faces[at++]));
  }, () => rescuing.delete(c));
}
