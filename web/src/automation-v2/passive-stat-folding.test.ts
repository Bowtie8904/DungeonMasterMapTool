// Passive v2 stat modifiers folded into the sheet's derived stats: modifiers inside branches and loops, a modifier that depends on
// its own total, and a source whose modifiers fail to evaluate.
import { describe, expect, it } from 'vitest';
import { AUTOMATION_STATE_VERSION, syncAutomationState } from '../daggerheart/automation-state';
import { emptyCharacter, type CharacterSheet } from '../daggerheart/data';
import { derivedStats, statBreakdown } from '../daggerheart/engine';
import type { Automation, Step } from './schema';
import { withTexts } from '../test-support/automation-texts';

function sheet(...features: { name: string; steps: Step[] }[]): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.level = 3;
  c.evasion = 10;
  c.features = features.map(({ name, steps }) => ({ source: 'Class', name, text: '',
    automation: withTexts({ rules: steps.map((step, i) => ({ id: `passive-${i}`, trigger: { type: 'passive' }, steps: [step] })) }, name, 'Class') as Automation }));
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

const evasionRows = (c: CharacterSheet) => statBreakdown(c).evasion.filter(row => row.label.includes('Footwork') || row.label.includes('Loop'));

describe('passive stat modifiers in control flow', () => {
  it('applies the branch the condition selects', () => {
    const branch = (min: number): Step => ({ type: 'branch', condition: { expr: `actor.level >= ${min}` },
      then: [{ type: 'modify', stat: 'evasion', value: 2 }], else: [{ type: 'modify', stat: 'evasion', value: -1 }] });
    expect(derivedStats(sheet({ name: 'Footwork', steps: [branch(2)] })).evasion).toBe(12);
    expect(derivedStats(sheet({ name: 'Footwork', steps: [branch(5)] })).evasion).toBe(9);
    // Without an else branch a false condition changes nothing.
    expect(derivedStats(sheet({ name: 'Footwork', steps: [{ type: 'branch', condition: { expr: 'false' },
      then: [{ type: 'modify', stat: 'evasion', value: 2 }] }] })).evasion).toBe(10);
  });

  it('applies a modifier once per loop item, reading the item and its index', () => {
    // The loop walks a list state of the source: its initial value, then the saved one.
    const c = sheet({ name: 'Loop', steps: [{ type: 'state', id: 'marks', valueType: { array: 'number', maxItems: 5 }, initial: [1, 2, 3] },
      { type: 'forEach', collection: { expr: 'state.marks' }, item: 'mark', index: 'i', maxIterations: 10,
        steps: [{ type: 'modify', stat: 'evasion', value: { expr: 'locals.mark + locals.i' } }], collect: { expr: 'locals.i' }, as: 'indexes' }] });
    // (1 + 0) + (2 + 1) + (3 + 2)
    expect(derivedStats(c).evasion).toBe(19);
    expect(evasionRows(c).map(row => [row.value, row.problem])).toEqual([[9, undefined]]);
    const key = c.features[0].instanceId!;
    c.automationState = { version: AUTOMATION_STATE_VERSION, sources: { [key]: { source: { kind: 'feature', name: 'Loop' }, state: { marks: [4] } } } };
    expect(derivedStats(c).evasion).toBe(14);
  });
});

describe('passive stat modifiers that cannot apply', () => {
  it('reports a modifier that depends on its own total and contributes nothing', () => {
    const c = sheet({ name: 'Footwork', steps: [{ type: 'modify', stat: 'evasion', value: { expr: 'actor.stats.evasion + 1' } }] });
    expect(derivedStats(c).evasion).toBe(10);
    const [row] = evasionRows(c);
    expect(row.value).toBe(0);
    expect(row.problem).toMatch(/^A v2 passive modifier depends on its own total: /);
  });

  it('names the first evaluation failure of a source and how many more there were', () => {
    const broken: Step = { type: 'modify', stat: 'evasion', value: { expr: 'floor(actor.level / (actor.level - 3))' } };
    const c = sheet({ name: 'Footwork', steps: [broken, broken] });
    expect(derivedStats(c).evasion).toBe(10);
    const [row] = evasionRows(c);
    expect(row.problem).toMatch(/^Passive modifier at \/rules\/0\/.* could not be evaluated: .* \(and 1 more\)$/);
  });
});
