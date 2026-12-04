import { v1CatalogText } from '../catalog-fixtures';
import { describe, expect, it } from 'vitest';
import type { CompendiumFile } from './compendium';
import { emptyCharacter } from './data';
import { criticalBonus, damageContributions, damageExpression, damageRollFormula, rollBonus, syncDerived } from './engine';

const catalog: CompendiumFile = JSON.parse(v1CatalogText('classes'));

function assassin(guild = 'executioners', stage = 'mastery') {
  const c = emptyCharacter('Assassin');
  c.className = 'Assassin';
  c.level = 8;
  const stages = ['foundation', 'specialization', 'mastery'];
  c.features = catalog.entries.filter((e) => e.id === 'assassin'
    || (e.id?.startsWith(`assassin-${guild}-guild-`) && stages.indexOf(e.stage ?? '') <= stages.indexOf(stage)))
    .flatMap((e) => (e.features ?? []).map((f) => ({ ...f, text: f.text ?? '', source: e.name })));
  c.activeWeapons = [{ name: 'Dagger', slot: 'Primary', damageType: 'phys', trait: 'Finesse', range: 'Melee', damage: 'd8+2', hands: 1, tier: 1 }];
  c.proficiency.on = 2;
  c.hope.on = 4;
  syncDerived(c);
  return c;
}

// The v1 Assassin automation tests (Marked For Death, Death Strike, True Strike, poisons) were retired in task M2.
describe('Assassin catalog automation', () => {
  it('doubles the final formula and every contribution without rolling extra dice', () => {
    const c = assassin();
    const bonus = rollBonus(c, ['damage']);
    const weapon = c.activeWeapons[0];
    const base = damageExpression(weapon.damage, 2, bonus);
    expect(base).toBe('2d8+2');
    const critical = criticalBonus(base);
    expect(critical).toBe(16);
    const parts = [...damageContributions(c, weapon, bonus), { label: 'Critical', expression: String(critical) }];
    const result = damageRollFormula(`${base}+${critical}`, parts, [{ label: 'First Strike', doubled: 'First Strike' }]);
    expect(result.expression).toBe('(2d8+2+16)*2');
    expect(result.contributions.map((p) => p.expression)).toEqual(parts.map((p) => `(${p.expression})*2`));
    expect(result.contributions[0].notes).toContainEqual({ label: 'First Strike', impact: 'Double the rolled damage total' });
    expect(damageRollFormula(base, parts, [])).toEqual({ expression: base, contributions: parts });
  });
});
