import { liveCatalogText, v1CatalogText } from '../catalog-fixtures';
import { describe, expect, it } from 'vitest';
import { emptyCharacter } from './data';
import type { CompendiumFile } from './compendium';
import { syncDerived } from './engine';
import { comboDie, martialStances, missingStanceChoices, stanceProblems } from './brawler';
import { advancementLeft, applyLevelUp, buildCharacter, creationProblems, emptyChoices, levelUpProblems, type RulesData } from './rules';

// The v1 stance/Focus/Combo/mitigation automation (shiftStance, refocus, v1 roll options and triggers, v1 unarmed weapon) was
// retired (task M2); its v2 replacement is covered by brawler-v2-parity.test.ts. What remains here is catalog and rules data.

const catalog: CompendiumFile = JSON.parse(liveCatalogText('classes'));

function brawler(subclass = 'martial-artist', level = 10) {
  const c = emptyCharacter('Brawler');
  c.className = 'Brawler';
  c.subclass = subclass === 'martial-artist' ? 'Martial Artist' : 'Juggernaut';
  c.level = level;
  c.hp.slots = 6;
  c.evasion = 10;
  c.hope.on = 6;
  c.proficiency.on = 3;
  c.traits.find(t => t.name === 'Instinct')!.mod = 3;
  c.features = catalog.entries.filter(e => e.id === 'brawler' || e.id.startsWith(`brawler-${subclass}-`))
    .flatMap(e => (e.features ?? []).map(f => ({ ...structuredClone(f), source: e.kind === 'class' ? 'Class feature - Brawler' : `Subclass ${e.stage} - ${c.subclass}` })));
  c.knownStances = martialStances(c).map(s => s.name);
  syncDerived(c);
  return c;
}

describe('Brawler automation', () => {
  it('limits legacy stance catch-up to levels after acquiring the foundation', () => {
    const c = brawler('martial-artist', 7);
    c.knownStances = [];
    expect(missingStanceChoices(c)).toBe(8);
    c.levelUps = [{ level: 5, advancements: [{ type: 'multiclass', multiclass: {
      className: 'Brawler', domain: 'Bone', subclass: 'Brawler: Martial Artist',
    } }] }];
    expect(missingStanceChoices(c)).toBe(4);
    c.knownStances = ['Reliable', 'Quick'];
    expect(missingStanceChoices(c)).toBe(2);
  });

  it('scales the Combo die with Combo advancements', () => {
    const c = brawler();
    expect(comboDie(c)).toBe(4);
    c.levelUps = [{ level: 2, advancements: [{ type: 'combo' }] }, { level: 5, advancements: [{ type: 'combo' }] }];
    expect(comboDie(c)).toBe(8);
    expect(advancementLeft(c, 'combo', 6)).toBe(0);
    expect(advancementLeft(c, 'combo', 8)).toBe(1);
  });

  it('keeps the supplied descriptions verbatim for all sixteen stance choices and buffs', () => {
    const stances = martialStances(brawler());
    expect(Object.fromEntries(stances.map(s => [s.name, s.effect.text]))).toEqual({
      Favored: 'Gain a bonus to damage rolls equal to a trait of your choice.',
      Invigorating: 'On a successful attack, roll a d4. On a result of 4, gain a Focus.',
      Quick: 'When you make an attack, you can spend a Focus or mark a Stress to target another creature within range with that attack.',
      Reliable: 'Gain a +1 bonus to your attack rolls.',
      Aggressive: 'Gain a −1 penalty to your Evasion. On a successful attack, roll an additional damage die and discard the lowest result.',
      Anchored: 'Gain a +2 bonus to your damage thresholds. While in this stance, you can’t be moved against your will.',
      Defensive: 'Attack rolls targeting you from within Melee range have disadvantage unless the attacker marks a Stress to negate the disadvantage.',
      Otherworldly: 'On a successful attack, you can deal physical or magic damage.',
      Grappling: 'On a successful attack within Melee range, you can spend a Focus or mark a Stress to temporarily Restrain the target or throw the target up to Close range.',
      Scary: 'On a successful attack, the target must mark a Stress.',
      Stable: 'You can spend a Focus instead of an Armor Slot to reduce damage.',
      Vigilant: 'When you are targeted by an attack, you can mark a Stress to gain a d6 bonus to your Evasion against the attack.',
      Crushing: 'When you deal Severe damage, you can spend a Hope to force the target to mark an additional Hit Point.',
      Exacting: 'When you roll a 1 on a damage die, you can treat it as the highest value on the die instead.',
      Honed: 'Spend a Focus before you make an attack roll to gain a +1 bonus to your Proficiency for that attack.',
      Isolating: 'Gain advantage on attack rolls when there are no other creatures within Very Close range of you or your target.',
    });
  });

  it('requires two tier-1 creation stances and one eligible new stance per level', () => {
    const data: RulesData = { classes: catalog.entries, ancestries: [{ id: 'human', name: 'Human' }], communities: [{ id: 'town', name: 'Town' }],
      weapons: JSON.parse(v1CatalogText('weapons')).entries,
      armor: [], consumables: [], items: JSON.parse(v1CatalogText('items')).entries, transformations: [], cards: [
        { id: 'one', name: 'One', level: 1, domain: 'Valor', cardType: 'Ability' },
        { id: 'two', name: 'Two', level: 1, domain: 'Bone', cardType: 'Ability' },
      ] };
    const choices = { ...emptyChoices(), className: 'Brawler', subclass: 'Brawler: Martial Artist', ancestry: 'Human', community: 'Town',
      experiences: ['Fighter', 'Wanderer'], stances: ['Reliable', 'Quick'], cards: ['One', 'Two'] };
    expect(creationProblems(data, { ...choices, stances: ['Exacting', 'Quick'] }).some(p => p.includes('stance'))).toBe(true);
    const c = buildCharacter(data, choices);
    expect(c.knownStances).toEqual(['Reliable', 'Quick']);
    const rec = { level: 2, advancements: [{ type: 'combo' as const }, { type: 'evasion' as const }], experience: 'Veteran', stances: ['Aggressive'] };
    expect(levelUpProblems(data, c, rec)).toEqual([]);
    applyLevelUp(data, c, rec);
    expect(c.knownStances).toEqual(['Reliable', 'Quick', 'Aggressive']);
    expect(comboDie(c)).toBe(6);
    expect(levelUpProblems(data, c, { level: 3, advancements: [], stances: ['Exacting'] }).some(p => p.includes('stance'))).toBe(true);
    expect(stanceProblems(martialStances(c), ['Quick', 'Quick'], 2, 1)).toHaveLength(1);
  });
});
