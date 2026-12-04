import { liveCatalogText } from '../test-support/catalog-fixtures';
import { describe, expect, it } from 'vitest';
import type { CompendiumFile } from './compendium';
import { emptyCharacter, handsUsed, ignoresWeaponBurden, type Weapon } from './data';
import { syncDerived } from './engine';
import { creationIgnoresWeaponBurden, emptyChoices, type RulesData } from './rules';

const catalog: CompendiumFile = JSON.parse(liveCatalogText('classes'));
const primary: Weapon = { name: 'Greatsword', slot: 'Primary', damage: 'd10+3', damageType: 'phys', trait: 'Strength', range: 'Melee', hands: 2, tier: 1 };
const secondary: Weapon = { ...primary, name: 'Dagger', slot: 'Secondary', damage: 'd8+2', hands: 1 };

function warrior(subclass = 'slayer') {
  const c = emptyCharacter('Warrior');
  c.className = 'Warrior';
  c.level = 5;
  c.proficiency.on = 3;
  c.hope.on = 4;
  c.activeWeapons = [structuredClone(primary), structuredClone(secondary)];
  c.features = catalog.entries.filter(e => e.id === 'warrior' || e.id.startsWith(`warrior-call-of-the-${subclass}-`))
    .flatMap(e => (e.features ?? []).map(f => ({ ...structuredClone(f), source: `Warrior - ${e.stage ?? 'class'}` })));
  syncDerived(c);
  return c;
}

// The v1 Warrior roll options, triggers, dice resources and downtime grants were retired (task M2).
describe('Warrior automation', () => {
  it('ignores burden in equipment and creation, but not for other classes', () => {
    const c = warrior();
    expect(ignoresWeaponBurden(c)).toBe(true);
    expect(handsUsed(c)).toBe(0);
    c.features = [];
    expect(handsUsed(c)).toBe(3);
    const data = { classes: catalog.entries } as RulesData;
    const choices = { ...emptyChoices(), className: 'Warrior' };
    expect(creationIgnoresWeaponBurden(data, choices)).toBe(true);
    expect(creationIgnoresWeaponBurden(data, { ...choices, className: 'Rogue' })).toBe(false);
  });
});
