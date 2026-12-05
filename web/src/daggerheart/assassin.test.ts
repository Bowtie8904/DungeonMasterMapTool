// A damage roll option that doubles the damage (`outgoingDamage multiplier: 2`, the Assassin's First Strike): the test subclass
// "Test Double Damage Class: First Strike Path" declares one. The doubled roll doubles the final formula and every contribution
// without rolling extra dice.
import { describe, expect, it } from 'vitest';
import { testEntry } from '../test-support/test-catalogs';
import type { Rule } from '../automation/schema';
import type { CompendiumEntry } from './compendium';
import { outgoingDamageSettings } from './automation/surfaces';
import { emptyCharacter } from './data';
import { criticalBonus, damageContributions, damageExpression, damageRollFormula, rollBonus, syncDerived } from './engine';
import { sharedText } from './text-catalog';

const entries = ['test-double-damage-class', 'test-double-damage-class-first-strike-path-foundation']
  .map(id => testEntry<CompendiumEntry>('classes', id));
const doublingRule = () => (entries[1].features![0].automation as unknown as { rules: Rule[] }).rules[0];

function striker() {
  const c = emptyCharacter('Striker');
  c.className = 'Test Double Damage Class';
  c.level = 8;
  c.features = entries.flatMap(e => (e.features ?? []).map(f => ({ ...structuredClone(f), text: f.text ?? '', source: e.name })));
  c.activeWeapons = [{ name: 'Dagger', slot: 'Primary', damageType: 'phys', trait: 'Finesse', range: 'Melee', damage: 'd8+2', hands: 1, tier: 1 }];
  c.proficiency.on = 2;
  c.hope.on = 4;
  syncDerived(c);
  return c;
}

describe('a doubling damage roll option', () => {
  it('reads the doubling and its breakdown label from the rule', () => {
    const rule = doublingRule();
    const setting = outgoingDamageSettings(rule, rule.texts!.applied!)!;
    expect(setting).toMatchObject({ multiplier: 2, label: rule.texts!.applied, doubled: rule.texts!.doubled });
  });

  it('doubles the final formula and every contribution without rolling extra dice', () => {
    const c = striker();
    const rule = doublingRule();
    const setting = outgoingDamageSettings(rule, rule.texts!.applied!)!;
    const bonus = rollBonus(c, ['damage']);
    const weapon = c.activeWeapons[0];
    const base = damageExpression(weapon.damage, 2, bonus);
    expect(base).toBe('2d8+2');
    const critical = criticalBonus(base);
    expect(critical).toBe(16);
    const parts = [...damageContributions(c, weapon, bonus), { label: 'Critical', expression: String(critical) }];
    const result = damageRollFormula(`${base}+${critical}`, parts, [{ label: setting.label, doubled: setting.doubled! }]);
    expect(result.expression).toBe('(2d8+2+16)*2');
    expect(result.contributions.map((p) => p.expression)).toEqual(parts.map((p) => `(${p.expression})*2`));
    expect(result.contributions[0].notes).toContainEqual({ label: setting.label, impact: sharedText('damage.note.doubleRolled') });
    expect(result.contributions[0].doublingOption).toEqual({ label: setting.doubled, options: [setting.label] });
    expect(damageRollFormula(base, parts, [])).toEqual({ expression: base, contributions: parts });
  });
});
