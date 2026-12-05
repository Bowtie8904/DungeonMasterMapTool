// A companion intercept (the Beastbound Ranger's Loyal Friend): the mastery feature "Test Intercept" of the test subclass
// "Test Companion Class: Companion Path" lets the companion take the hit for its owner, marking its own Stress or, once trained in
// the armored option, one of the owner's Armor Slots; an unavailable companion cannot intercept.
import { describe, expect, it } from 'vitest';
import { testCatalog } from '../test-support/test-catalogs';
import { syncAutomationState } from './automation-state';
import { applyCompanionTraining, buildCompanion, companionRules, optionCapabilities } from './companion';
import { applyDamage, availableMitigations, computeDamage } from './damage';
import { emptyCharacter, type CharacterSheet } from './data';
import { syncDerived } from './engine';
import { sharedText } from './text-catalog';

type Entry = { id: string; kind: string; stage?: string; features?: { name: string; text?: string; automation?: unknown }[] };
const ENTRIES = ['test-companion-class', 'test-companion-class-companion-path-foundation', 'test-companion-class-companion-path-specialization',
  'test-companion-class-companion-path-mastery'];
const entries = testCatalog<{ entries: Entry[] }>('classes').entries;
const INTERCEPT = 'Test Intercept';
/** The `require` refusal the intercept rules declare while the companion is unavailable. */
const unavailable = () => {
  const feature = entries.find(e => e.id === 'test-companion-class-companion-path-mastery')!.features!.find(f => f.name === INTERCEPT)!;
  const rules = (feature.automation as { rules: Array<{ id: string; steps: Array<{ type: string; unavailable?: string }> }> }).rules;
  return rules.find(rule => rule.id === 'mitigation-intercept')!.steps.find(step => step.type === 'require')!.unavailable!;
};

function owner(setup: (c: CharacterSheet) => void = () => {}): CharacterSheet {
  const c = emptyCharacter('Owner');
  c.className = 'Test Companion Class'; c.subclass = 'Companion Path'; c.level = 8; c.hp.slots = 6; c.mancer!.done = true;
  c.features = ENTRIES.flatMap(id => {
    const entry = entries.find(item => item.id === id)!;
    return (entry.features ?? []).map(f => ({ ...structuredClone(f), text: f.text ?? '',
      source: entry.kind === 'class' ? 'Class feature - Test Companion Class' : `Subclass ${entry.stage} - Companion Path` }));
  }) as CharacterSheet['features'];
  c.traits[0].spellcast = true; c.traits[0].mod = 2;
  c.activeArmor = { name: 'Leather', score: 3, tier: 1 } as CharacterSheet['activeArmor'];
  c.companion = buildCompanion({ name: 'Ash', animal: 'Wolf', attack: 'Bite', damageType: 'phys', experiences: ['Scout', 'Loyal'] }, companionRules(c)!);
  c.hp.on = 5;
  syncDerived(c);
  setup(c);
  syncDerived(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

/** Takes 9 physical damage with the intercept option `armored` (or the plain intercept) selected. */
function intercept(c: CharacterSheet, armored: boolean) {
  const options = availableMitigations(c).filter(m => m.source === INTERCEPT);
  const pick = options.find(m => !!m.option.companionArmored === armored && m.option.companionIntercept)!;
  const result = computeDamage(c, options, { damage: 9, type: 'physical', armor: false, selected: new Set([pick.id]) });
  return { result, report: applyDamage(c, result, 'physical', () => 6) };
}

describe('a companion intercept', () => {
  it('marks a companion Stress instead of the owner\'s HP', () => {
    const c = owner();
    const { result, report } = intercept(c, false);
    expect(result.hp).toBe(0);
    expect(report).toContain(sharedText('companion.stressMarked', { companion: 'Ash' }));
    expect([c.hp.on, c.companion!.stress.on]).toEqual([5, 1]);
  });

  it('marks an owner Armor Slot instead once the companion is trained in the armored option', () => {
    const armored = (c: CharacterSheet) => companionRules(c)!.options.find(option => optionCapabilities(option).armored)!;
    const c = owner(sheet => applyCompanionTraining(sheet, [{ id: armored(sheet).id }], 1));
    const { report } = intercept(c, true);
    expect(report).toContain(sharedText('companion.armoredMarkedFor', { option: armored(c).name, source: INTERCEPT }));
    expect([c.hp.on, c.armorTrack.on, c.companion!.stress.on]).toEqual([5, 1, 0]);
  });

  it('applies nothing while the companion is unavailable', () => {
    const c = owner(sheet => { sheet.companion!.unavailable = true; });
    const { result } = intercept(c, false);
    expect(Object.values(result.inactive)).toEqual([unavailable()]);
    expect(result.hp).toBe(1);
  });
});
