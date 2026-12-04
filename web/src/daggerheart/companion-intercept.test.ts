// Loyal Friend (live Beastbound Ranger catalog): the companion takes the hit for its owner, marking its own Stress or, once trained
// in Armored, one of the owner's Armor Slots; an unavailable companion cannot intercept.
import { describe, expect, it } from 'vitest';
import { liveCatalog } from '../test-support/catalog-fixtures';
import { syncAutomationState } from './automation-state';
import { applyCompanionTraining, buildCompanion, companionRules } from './companion';
import { applyDamage, availableMitigations, computeDamage } from './damage';
import { emptyCharacter, type CharacterSheet } from './data';
import { syncDerived } from './engine';

type Entry = { id: string; kind: string; stage?: string; features?: { name: string; text?: string }[] };
const BEASTBOUND = ['ranger', 'ranger-beastbound-foundation', 'ranger-beastbound-specialization', 'ranger-beastbound-mastery'];

function ranger(setup: (c: CharacterSheet) => void = () => {}): CharacterSheet {
  const entries = liveCatalog<{ entries: Entry[] }>('classes').entries;
  const c = emptyCharacter('Ranger');
  c.className = 'Ranger'; c.subclass = 'Beastbound'; c.level = 8; c.hp.slots = 6; c.mancer!.done = true;
  c.features = BEASTBOUND.flatMap(id => {
    const entry = entries.find(item => item.id === id)!;
    return (entry.features ?? []).map(f => ({ ...structuredClone(f), text: f.text ?? '',
      source: entry.kind === 'class' ? 'Class feature - Ranger' : `Subclass ${entry.stage} - Beastbound` }));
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

/** Takes 9 physical damage with the Loyal Friend option `armored` (or the plain intercept) selected. */
function intercept(c: CharacterSheet, armored: boolean) {
  const options = availableMitigations(c).filter(m => m.source === 'Loyal Friend');
  const pick = options.find(m => !!m.option.companionArmored === armored && m.option.companionIntercept)!;
  const result = computeDamage(c, options, { damage: 9, type: 'physical', armor: false, selected: new Set([pick.id]) });
  return { result, report: applyDamage(c, result, 'physical', () => 6) };
}

describe('Loyal Friend intercepts', () => {
  it('marks a companion Stress instead of the owner\'s HP', () => {
    const c = ranger();
    const { result, report } = intercept(c, false);
    expect(result.hp).toBe(0);
    expect(report).toContain('Ash: marked 1 Stress.');
    expect([c.hp.on, c.companion!.stress.on]).toEqual([5, 1]);
  });

  it('marks an owner Armor Slot instead once the companion is trained in Armored', () => {
    const c = ranger(sheet => applyCompanionTraining(sheet, [{ id: 'armored' }], 1));
    const { report } = intercept(c, true);
    expect(report).toContain('Armored: marked one owner Armor Slot instead of companion Stress for Loyal Friend.');
    expect([c.hp.on, c.armorTrack.on, c.companion!.stress.on]).toEqual([5, 1, 0]);
  });

  it('applies nothing while the companion is unavailable', () => {
    const c = ranger(sheet => { sheet.companion!.unavailable = true; });
    const { result } = intercept(c, false);
    expect(Object.values(result.inactive)).toEqual(['Your companion is unavailable']);
    expect(result.hp).toBe(1);
  });
});
