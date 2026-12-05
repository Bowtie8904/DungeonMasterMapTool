import { describe, expect, it } from 'vitest';
import { derivedStats } from './engine';
import { mockCharacter, type CharacterSheet } from './data';
import { applyDamage, availableMitigations, computeDamage, severityOf, type DamageInput } from './damage';
import { formatDamageReport, parseDamageReport } from './damage-summary';
import { sharedPlural, sharedText } from './text-catalog';

// Automation mitigation is covered by the mitigation-*.test.ts and effect-mitigation.test.ts suites.

const fixed = (...faces: number[]) => { let i = 0; return () => faces[i++ % faces.length]; };

function setup(mutate?: (c: CharacterSheet) => void) {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.loadout = []; c.inventory = []; c.activeWeapons = [];
  if (c.activeArmor) c.activeArmor = { ...c.activeArmor, automation: { rules: [] } };
  c.hp.on = 0; c.stress.on = 0; c.hope.on = 3; c.armorTrack.on = 0; c.usage = {};
  mutate?.(c);
  const d = derivedStats(c);
  return { c, major: d.major, severe: d.severe };
}
const run = (c: CharacterSheet, input: Partial<DamageInput>, roll = fixed(1)) =>
  computeDamage(c, availableMitigations(c), { damage: 0, type: 'physical', armor: false, selected: new Set(), ...input }, roll);

describe('damage calculation', () => {
  it('round-trips the chat damage report, including reduced and negated damage', () => {
    const report = { name: 'Ari · the Bold', input: 14, damage: 7, type: 'magic', severity: 'Negated', hp: 0, lines: ['Used Rune Ward', 'Paid 1 Hope'] };
    expect(parseDamageReport(formatDamageReport(report))).toEqual(report);
  });
  it('maps damage onto thresholds including the massive-damage rule', () => {
    expect(severityOf(0, 5, 10)).toBe(0);
    expect(severityOf(4, 5, 10)).toBe(1);
    expect(severityOf(5, 5, 10)).toBe(2);
    expect(severityOf(10, 5, 10)).toBe(3);
    expect(severityOf(20, 5, 10)).toBe(4);
    const { c, severe } = setup();
    expect(run(c, { damage: severe * 2 }).hp).toBe(4);
  });

  it('an Armor Slot lowers Major damage to 1 HP and is marked on apply', () => {
    const { c, major } = setup();
    expect(run(c, { damage: major }).hp).toBe(2);
    const r = run(c, { damage: major, armor: true });
    expect(r.hp).toBe(1);
    expect(r.armorMarked).toBe(1);
    const text = applyDamage(c, r, 'physical')!;
    const report = parseDamageReport(text);
    expect(report).toMatchObject({ name: c.name, input: major, damage: major, type: 'physical',
      severity: sharedText('damage.severityChange', { from: sharedText('damage.severity.major'), to: sharedText('damage.severity.minor') }),
      hp: 1 });
    expect(report!.lines).toEqual([sharedText('damage.used',
      { text: sharedText('cost.part', { amount: 1, resource: sharedPlural('track.armor', 1) }) })]);
    expect(parseDamageReport('hello there')).toBeNull();
    expect(c.hp.on).toBe(1);
    expect(c.armorTrack.on).toBe(1);
  });
});
