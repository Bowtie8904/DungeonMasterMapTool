// A companion (the Beastbound Ranger's): the test subclass "Test Companion Class: Companion Path" declares one (its foundation's
// `companion` step, extra training picks at specialization and mastery); "Test Companion Class: Plain Path" has none. The tests
// read the statistics and training options from that declaration.
import { describe, expect, it, vi } from 'vitest';
import { fakeThrownDice } from '../test-support/thrown-dice';
import { testCatalog, testRulesData } from '../test-support/test-catalogs';
import type { CompendiumFile } from './compendium';
import { emptyCharacter, normalizeSheet } from './data';
import type { CharacterSheet, CompanionTraining, LevelUpRecord } from './data';
import { applyRest, damageExpression, derivedStats, rollBonus, syncDerived } from './engine';
import { applyCompanionTraining, buildCompanion, companionAvailable, companionDeclaration, companionEntitlements, companionRules, companionTrainingProblems, companionWeapon, markCompanionDamage, resolveBonded, throwBondedRescue } from './companion';
import { applyLevelUp, buildCharacter, companionLevelUpCount, companionLevelUpProblems, creationProblems, emptyChoices, type RulesData } from './rules';
import { applyDamage, computeDamage } from './damage';
import { resolveRest } from './rest';
import { updateCharacterAutomation } from './persist';
import { rollSourceFor } from './roll-source';
import { sharedJoin, sharedText } from './text-catalog';

const catalog: CompendiumFile = testCatalog('classes');
const CLASS = 'Test Companion Class';
const SUBCLASS = 'Test Companion Class: Companion Path';
const classEntry = catalog.entries.find(e => e.id === 'test-companion-class')!;
const foundation = catalog.entries.find(e => e.id === 'test-companion-class-companion-path-foundation')!;
const companionFeature = foundation.features!.find(f => companionDeclaration(f.automation))!;
/** The companion declaration of the test entry. */
const declared = companionDeclaration(companionFeature.automation)!;
const option = (key: 'armored' | 'rescue' | 'hope' | 'stress' | 'evasion' | 'experience' | 'attack') => declared.options.find(o =>
  key === 'armored' || key === 'rescue' ? (o as unknown as Record<string, unknown>)[key] === true
    : key === 'experience' || key === 'attack' ? o.choose === key : o.stat === key)!;
const choices = { name: 'Ash', animal: 'Wolf', attack: 'Bite', damageType: 'phys' as const, experiences: ['Scout', 'Loyal'] };
function owner(create = true): CharacterSheet {
  const c = emptyCharacter('Owner');
  c.className = CLASS; c.subclass = 'Companion Path'; c.hp.slots = 6; c.mancer!.done = true;
  c.features = [classEntry, foundation].flatMap(e =>
    e.features!.map(f => ({ ...structuredClone(f), source: e === foundation ? 'Subclass foundation - Companion Path' : `Class feature - ${CLASS}` })));
  c.traits[0].spellcast = true; c.traits[0].mod = 2;
  c.experiences = [{ name: 'Owner only', mod: 2 }, { name: 'Tracker', mod: 2 }];
  if (create) c.companion = buildCompanion(choices, companionRules(c)!);
  return c;
}
const rulesData = (): RulesData => testRulesData();
const train = (c: CharacterSheet, picks: CompanionTraining[]) => applyCompanionTraining(c, picks, picks.length);
const level = (n: number, advancements: LevelUpRecord['advancements'] = [{ type: 'hp' }, { type: 'hp' }]): LevelUpRecord =>
  ({ level: n, advancements, companionTraining: [{ id: option('evasion').id }], ...(n === 2 || n === 5 || n === 8 ? { experience: 'Veteran', companionExperience: 'Protector' } : {}) });

describe('a companion declaration', () => {
  it('starts the companion with the declared values without creating a separate actor', () => {
    const c = owner(), pet = c.companion!;
    expect(pet.stress).toEqual({ on: 0, slots: declared.stress, total: declared.maxStress });
    expect(pet.evasion).toBe(declared.evasion); expect(pet.damage).toBe(declared.damage); expect(pet.range).toBe(declared.range);
    expect(pet.experienceStats).toEqual([{ name: 'Scout', mod: 2 }, { name: 'Loyal', mod: 2 }]);
    expect(companionRules(c)!.options.map(o => o.max)).toEqual(declared.options.map(o => o.max));
    expect(c.activeWeapons).toEqual([]);
    expect(normalizeSheet(JSON.parse(JSON.stringify(c)), c.name).companion).toEqual(pet);
  });
  it('requires companion creation for the subclass that declares one but not other subclasses', () => {
    const d = rulesData(), ch = { ...emptyChoices(), className: CLASS, subclass: SUBCLASS, cards: [] };
    expect(creationProblems(d, ch)).toContain('Set up your companion.');
    expect(creationProblems(d, { ...ch, subclass: 'Test Companion Class: Plain Path' })).not.toContain('Set up your companion.');
    const ownerClass = structuredClone(d.classes.find(e => e.id === 'test-companion-class')!);
    ownerClass.automation = { rules: [{ id: 'creation', trigger: { type: 'passive' }, steps: [{ type: 'creation', domainCards: -2 }] }] } as never;
    d.classes = [ownerClass, foundation];
    const c = buildCharacter(d, { ...ch, experiences: ['Owner', 'Tracker'], companion: choices });
    expect(c.companion?.name).toBe('Ash'); expect(c.mancer?.choices?.companion).toEqual(choices);
  });
  it('requires and records training and milestone Experiences as part of the owner level-up', () => {
    const c = owner(), d = rulesData(), rec = level(2);
    expect(companionLevelUpProblems(d, c, { ...rec, companionTraining: [] })).toContain('Choose 1 companion training option(s).');
    expect(() => applyLevelUp(d, c, { ...rec, companionExperience: '' })).toThrow('companion Experience');
    expect(c.level).toBe(1);
    expect(companionLevelUpProblems(d, c, rec)).toEqual([]);
    applyLevelUp(d, c, rec);
    expect(c.companion!.evasion).toBe(declared.evasion + option('evasion').value!);
    expect(c.companion!.experienceStats[2]).toEqual({ name: 'Protector', mod: 2 });
    expect(c.levelUps![0].companionTraining).toEqual(rec.companionTraining);
  });
  it('grants the extra training picks of later stages only at their acquisition, not every later level', () => {
    const c = owner(), d = rulesData();
    const extra = (stage: string) => catalog.entries.find(e => e.id === `test-companion-class-companion-path-${stage}`)!.features!
      .flatMap(f => (f.automation as unknown as { rules: Array<{ steps: Array<{ type: string; count?: number }> }> } | undefined)?.rules ?? [])
      .flatMap(rule => rule.steps).find(step => step.type === 'companionTraining')!.count!;
    c.level = 4;
    const rec = level(5, [{ type: 'subclass' }, { type: 'hp' }]);
    rec.companionTraining!.push(...Array.from({ length: extra('specialization') }, () => ({ id: option('stress').id })));
    expect(companionLevelUpCount(d, c, rec)).toBe(1 + extra('specialization'));
    applyLevelUp(d, c, rec);
    expect(companionLevelUpCount(d, c, level(6))).toBe(1);
    c.level = 7;
    const mastery = level(8, [{ type: 'subclass' }, { type: 'hp' }]);
    mastery.companionTraining!.push({ id: option('stress').id }, { id: option('hope').id });
    expect(companionLevelUpCount(d, c, mastery)).toBe(1 + extra('mastery'));
    applyLevelUp(d, c, mastery);
    expect(companionLevelUpCount(d, c, level(9))).toBe(1);
  });
  it('keeps multiclass companion setup empty and catches up only eligible levels', () => {
    const c = owner(false); c.className = 'Test Class'; c.subclass = 'Test Path'; c.level = 4; c.features = [];
    const rec = level(5, [{ type: 'multiclass', multiclass: { className: CLASS, domain: 'Valor', subclass: SUBCLASS } }]);
    delete rec.companionTraining;
    applyLevelUp(rulesData(), c, rec);
    expect(companionRules(c)).toBeDefined(); expect(c.companion).toBeUndefined();
    expect(companionEntitlements(c)).toEqual({ training: 1, experiences: 3 });
    applyLevelUp(rulesData(), c, level(6));
    expect(companionEntitlements(c)).toEqual({ training: 2, experiences: 3 });
    expect(c.companion).toBeUndefined();
  });
  it('validates Experience targets, damage die/range steps and repeat limits before mutation', () => {
    const c = owner(), rules = companionRules(c)!, experience = option('experience').id, attack = option('attack').id;
    expect(() => train(c, [{ id: experience, experience: 99 }])).toThrow('Experience');
    train(c, [{ id: experience, experience: 1 }, { id: attack, increase: 'range' }, { id: attack, increase: 'damage' }]);
    expect(c.companion!.experienceStats[1].mod).toBe(3);
    expect(c.companion!.range).toBe(declared.ranges[1]); expect(c.companion!.damage).toBe(declared.dice[1]);
    train(c, [{ id: attack, increase: 'damage' }]);
    expect(option('attack').max).toBe(3);
    const before = JSON.stringify(c.companion);
    expect(companionTrainingProblems(rules, c.companion!, [{ id: attack, increase: 'damage' }], 1)).not.toEqual([]);
    expect(() => train(c, [{ id: attack, increase: 'damage' }])).toThrow('available');
    expect(JSON.stringify(c.companion)).toBe(before);
    expect(() => train(c, [{ id: 'unknown' }])).toThrow('available');
  });
  it('adds the extra Hope slot of a Hope option exactly once and preserves scars and spent Hope', () => {
    const c = owner(); c.hope.on = 4;
    const slots = option('hope').value!;
    train(c, [{ id: option('hope').id }]);
    syncDerived(c); syncDerived(c);
    expect(c.hope).toEqual({ slots: 6 + slots, total: 6 + slots, on: 4 });
    expect(() => train(c, [{ id: option('hope').id }])).toThrow('available');
    c.scars = 2; syncDerived(c);
    expect(c.hope.slots).toBe(4 + slots);
    c.features = []; syncDerived(c);
    expect(c.hope.total).toBe(6);
  });
  it('uses owner Spellcast and Proficiency for companion rolls', () => {
    const c = owner(); c.proficiency.on = 3;
    const weapon = companionWeapon(c)!;
    expect(weapon.trait).toBe(c.traits[0].name);
    expect(damageExpression(weapon.damage, derivedStats(c).proficiency, rollBonus(c, ['damage'], weapon))).toBe(`3${declared.damage}`);
    expect(rollSourceFor(c, `weapon:${weapon.name}`)?.source).toContain('Companion');
  });
  it('words the attack row and command from the companion declaration\'s texts', () => {
    const c = owner();
    const texts = (declared as unknown as { texts: Record<string, string> }).texts;
    const weapon = companionWeapon(c)!;
    expect(weapon.name).toBe(sharedText('companion.weaponName', { companion: 'Ash', attack: 'Bite' }));
    expect(weapon.feature).toEqual({ name: texts.weaponFeature, text: texts.weaponText });
    expect(rollSourceFor(c, `weapon:${weapon.name}`)?.text).toBe(texts.command);
    // An untrained armored option is named by the declaration, not by code, in its refusal.
    c.activeArmor = { name: 'Armor', score: 3, tier: 1 }; syncDerived(c);
    expect(() => markCompanionDamage(c, true)).toThrow(sharedText('companion.armoredNeedsSlot', { option: option('armored').name }));
  });
  it('marks one Stress per damage, offers the armored option and locks out a full-stress companion until a long rest', () => {
    const c = owner();
    train(c, [{ id: option('armored').id }, { id: option('stress').id }, { id: option('stress').id }, { id: option('stress').id }]);
    c.activeArmor = { name: 'Armor', score: 3, tier: 1 }; syncDerived(c);
    expect(markCompanionDamage(c, true)).toBe(sharedText('companion.armoredMarked', { option: option('armored').name }));
    expect(c.armorTrack.on).toBe(1); expect(c.companion!.stress.on).toBe(0);
    const slots = c.companion!.stress.slots;
    expect(slots).toBe(declared.maxStress);
    for (let i = 0; i < slots; i++) markCompanionDamage(c);
    expect(companionAvailable(c)).toBe(false);
    expect(() => markCompanionDamage(c)).toThrow(sharedText('companion.unavailableLongRest'));
    applyRest(c, 'short'); expect(companionAvailable(c)).toBe(false);
    applyRest(c, 'long'); expect(companionAvailable(c)).toBe(true); expect(c.companion!.stress.on).toBe(slots - 1);
  });
  it('clears companion Stress with owner downtime recovery and returns before long-rest moves', () => {
    const c = owner(); c.stress.on = 3; c.companion!.stress.on = 2;
    resolveRest(c, 'short', [{ move: 'stress' }], {}, () => 2);
    expect(c.stress.on).toBe(1); expect(c.companion!.stress.on).toBe(0);
    c.companion!.stress.on = 3; syncDerived(c); c.stress.on = 4;
    const result = resolveRest(c, 'long', [{ move: 'stress-all' }]);
    expect(result.lines).toContain(sharedText('companion.returns', { companion: 'Ash' }));
    expect(c.companion!.stress.on).toBe(0); expect(companionAvailable(c)).toBe(true);
  });
  it.each([true, false])('a rescue option spends every free companion Stress and resolves a rescue only on a six (%s)', rescued => {
    const c = owner(); train(c, [{ id: option('rescue').id }]); c.hp.on = c.hp.slots; c.companion!.stress.on = 1;
    const face = rescued ? 6 : 3;
    const report = resolveBonded(c, () => face);
    expect(report).toBe(sharedText(rescued ? 'companion.rescued' : 'companion.notRescued',
      { option: option('rescue').name, companion: 'Ash', dice: [face, face].join(sharedJoin('damage.facesJoin')), count: 2 }));
    expect(c.hp.on).toBe(c.hp.slots - (rescued ? 1 : 0));
    expect(companionAvailable(c)).toBe(false);
    expect(resolveBonded(c, () => 6)).toBeUndefined();
  });
  it('applies the rescue from incoming damage, not just manual HP pips', () => {
    const c = owner(); train(c, [{ id: option('rescue').id }]); c.hp.on = 5;
    const r = computeDamage(c, [], { damage: 1, type: 'physical', armor: false, selected: new Set() });
    expect(applyDamage(c, r, 'physical', () => 6)).toContain(sharedText('companion.rescued',
      { option: option('rescue').name, companion: 'Ash', dice: [6, 6, 6].join(sharedJoin('damage.facesJoin')), count: 3 }));
    expect(c.hp.on).toBe(5);
  });
  it('throws the dice of a due rescue once, applies nothing while they roll, then uses exactly their faces', async () => {
    const dice = fakeThrownDice(sides => sides.map((_, i) => i === 1 ? 6 : 2));
    try {
      const c = owner(); train(c, [{ id: option('rescue').id }]); c.hp.on = c.hp.slots; c.companion!.stress.on = 1;
      const settle = vi.fn();
      // The sheet renders twice while the dice roll: one throw.
      throwBondedRescue(c, () => true, settle);
      throwBondedRescue(c, () => true, settle);
      expect(dice.throws).toEqual([[6, 6]]);
      expect(c.companion!.stress.on).toBe(1);
      expect(c.hp.on).toBe(c.hp.slots);
      await vi.waitFor(() => expect(settle).toHaveBeenCalledOnce());
      expect(settle).toHaveBeenCalledWith(sharedText('companion.rescued',
        { option: option('rescue').name, companion: 'Ash', dice: [2, 6].join(sharedJoin('damage.facesJoin')), count: 2 }));
      expect(c.hp.on).toBe(c.hp.slots - 1);
      // Resolved: no rescue is due any more.
      throwBondedRescue(c, () => true, settle);
      expect(dice.throws).toHaveLength(1);
    } finally { dice.restore(); }
  });
  it('applies no rescue whose HP was healed while its dice rolled', async () => {
    const dice = fakeThrownDice();
    try {
      const c = owner(); train(c, [{ id: option('rescue').id }]); c.hp.on = c.hp.slots;
      const settle = vi.fn();
      throwBondedRescue(c, () => true, settle);
      c.hp.on--;
      await vi.waitFor(() => expect(settle).toHaveBeenCalledWith(undefined));
      expect(c.companion!.stress.on).toBe(0);
      expect(companionAvailable(c)).toBe(true);
    } finally { dice.restore(); }
  });
  it('does not consume companion Stress for HP that cannot be healed', () => {
    const c = owner(); train(c, [{ id: option('rescue').id }]); c.hp.on = c.hp.slots;
    c.effects.push({ id: 'locked', name: 'HP lock', kind: 'debuff', lockedHp: c.hp.slots });
    expect(resolveBonded(c, () => 6)).toBeUndefined();
    expect(c.companion!.stress.on).toBe(0);
  });
  it('rejects incomplete training rows instead of throwing', () => {
    const c = owner();
    expect(companionTrainingProblems(companionRules(c)!, c.companion!, new Array(2), 2)).toHaveLength(2);
  });
  it('refreshes old multiclass foundation metadata without resetting companion state or spent uses', () => {
    const c = owner(); c.className = 'Test Class';
    const row = c.features.find(f => f.name === companionFeature.name)!;
    row.source = 'Multiclass Test Companion Class - Companion Path foundation';
    row.automation = undefined;
    row.text = 'Old companion description';
    c.levelUps = [{ level: 5, advancements: [{ type: 'multiclass', multiclass: { className: CLASS, domain: 'Valor', subclass: SUBCLASS } }] }];
    c.companion!.stress.on = 1; c.usage[`feat:${companionFeature.name}`] = { used: 1, per: 'longRest' };
    const before = JSON.stringify(c.companion);
    updateCharacterAutomation(c, [catalog]);
    expect(companionRules(c)).toBeDefined(); expect(JSON.stringify(c.companion)).toBe(before);
    expect(row.text).toBe(companionFeature.text);
    expect(c.usage[`feat:${companionFeature.name}`].used).toBe(1);
  });
});
