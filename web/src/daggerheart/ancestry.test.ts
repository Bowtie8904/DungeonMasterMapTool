import { v1CatalogText } from '../catalog-fixtures';
import { describe, expect, it } from 'vitest';
import type { CompendiumFile } from './compendium';
import { rollTargets } from './engine';
import type { Automation } from '../automation-v2/v1-types';

const catalog = (name: string): CompendiumFile => JSON.parse(v1CatalogText(name));
const ancestries = catalog('ancestries');
function rules(ancestry: string, name: string): Automation {
  const found = ancestries.entries.find((e) => e.id === ancestry)?.features?.find((f) => f.name === name)?.automation;
  if (!found) throw new Error(`Missing ancestry automation ${ancestry}/${name}`);
  return structuredClone(found);
}

// The v1 ancestry automation tests (roll options, triggers, uses, Retract, Ignition...) were retired in task M2; the archived v1
// catalog data checks remain.
describe('ancestry automation and matching catalog rules', () => {
  it('replaces action with reaction and keeps the mode ahead of bounded source descriptions', () => {
    const targets = ['spellcast', 'trait:Instinct', `card:${'Long spell name'.repeat(8)}`, 'action'];
    const reaction = rollTargets(targets, true);
    expect(reaction).not.toContain('action');
    expect(reaction).toContain('trait:Instinct');
    expect(reaction.join(',').slice(0, 80).split(',')).toContain('reaction');
    expect(rollTargets(reaction, false)).not.toContain('reaction');
    expect(rollTargets(reaction, false)[0]).toBe('action');
  });

  it('describes actual rolls, target effects and limited actions in the catalog', () => {
    expect(rules('clank', 'Purposeful Design').creation?.experienceBonus).toBe(1);
    expect(rules('fungril', 'Fungril Network').actions![0].actionRoll).toEqual({ trait: 'Instinct', difficulty: 12 });
    expect(rules('firbolg', 'Unshakable').actions![0].check).toEqual({ dice: '1d6', unless: 6, mark: 'stress' });
    expect(rules('katari', 'Retracting Claws').actions![0].actionRoll).toEqual({ trait: 'Agility', attack: true });
    for (const [ancestry, name, trait, dice] of [['drakona', 'Elemental Breath', 'Instinct', 'd8'], ['ribbet', 'Long Tongue', 'Finesse', 'd12']]) {
      const a = rules(ancestry, name);
      expect(a.actions![0].actionRoll).toEqual({ trait, attack: true });
      expect(a.actions![1].damage?.dice).toBe(dice);
    }
    for (const ancestry of ['firbolg', 'centaur']) {
      const a = rules(ancestry, 'Charge');
      expect(a.actions![0].damage).toMatchObject({ dice: '1d12', fixed: true, type: 'physical' });
      expect(a.rollTriggers![0]).toMatchObject({ on: 'trait:Agility', cost: { stress: 1 }, damage: { dice: '1d12', fixed: true } });
    }
    expect(rules('aetheris', 'Hallowed Aura').rollTriggers![0]).toMatchObject({ audience: 'ally', when: 'fear', outcome: 'hope' });
    expect(rules('faerie', 'Luckbender').rollTriggers![0]).toMatchObject({ audience: 'any', on: 'action', reroll: 'duality' });
    const storm = rules('skykin', 'Eye of the Storm').actions![0];
    expect(storm.target).toBe('actor');
    expect(storm.steps![0].effect).toMatchObject({ endOnSourceSevere: true, modifiers: [{ stat: 'evasion', value: 1 }] });
    expect(rules('tidekin', 'Lifespring').actions![0]).toMatchObject({ target: 'actor', steps: [{ op: 'clear', resource: 'hp', amount: 1 }] });
    expect(rules('halfling', 'Luckbringer').actions![0].target).toBe('party');
  });

  it('applies matching outcome, healing and advantage fixes outside ancestries', () => {
    const sources = (category: string) => catalog(category).entries.flatMap((e) => [e, ...(e.features ?? [])]);
    const find = (category: string, name: string) => sources(category).find((s) => s.name === name)!.automation!;
    expect(find('communities', 'Unbound').rollTriggers![0]).toMatchObject({ outcome: 'hope', when: 'fear' });
    expect(find('domain-cards', 'Stealth Expertise').rollTriggers![0]).toMatchObject({ audience: 'any', outcome: 'hope', cost: { stress: 1 } });
    expect(find('items', 'Red Nose of Hope').rollTriggers![0]).toMatchObject({ outcome: 'hope', uses: { max: 1, per: 'longRest' } });
    expect(find('classes', 'Life Support').actions![0]).toMatchObject({ target: 'actor', steps: [{ op: 'clear', resource: 'hp', amount: 1 }] });
    const healingStrike = find('domain-cards', 'Healing Strike');
    expect([...(healingStrike.rollTriggers ?? []), ...(healingStrike.conditionalRollTriggers ?? [])][0]).toMatchObject({
      on: 'damage', target: 'actor', cost: { hope: 2 }, steps: [{ op: 'clear', resource: 'hp', amount: 1 }],
    });
    expect(find('classes', 'Sparing Touch').actions!.map((a) => [a.target, a.steps![0].resource, a.steps![0].amount]))
      .toEqual([['actor', 'hp', 2], ['actor', 'stress', 2]]);
    for (const name of ['Privilege', 'Well-Read', 'Steady', 'Scoundrel', 'Low-Light Living', 'Lightfoot']) {
      expect(find('communities', name).rollOptions![0]).toMatchObject({ roll: 'action', advantage: 'advantage' });
      expect(find('communities', name).rollOptions![0].texts?.option).toBeTruthy();
    }
    for (const [category, name] of [['items', 'Skeleton Key'], ['items', 'Veilcloak'], ['armor', 'Deep-Forged Coral Armor']]) {
      expect(find(category, name).rollOptions![0].advantage).toBe('advantage');
    }
  });

});
