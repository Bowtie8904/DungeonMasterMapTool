// Task TX3b: the generators' defaults for missing required texts are identical in the browser and the host (the host's
// RequiredTextDefaultsTest reads the same fixture), and a bound effect names its source by placeholder.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { defaultRuleText, defaultStepText, fillStepTexts } from './required-texts';
import type { Rule, Step } from './schema';

interface StepCase { name: string; source: string; step: Step; field: string; expected: string }
interface RuleCase { name: string; source: string; field: 'doubled' | 'combo'; expected: string }
const fixture = JSON.parse(readFileSync(fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/required-text-defaults.json',
  import.meta.url)), 'utf8')) as { steps: StepCase[]; rules: RuleCase[] };

const option = (field: 'doubled' | 'combo'): Rule => ({ id: 'option', label: 'Option',
  trigger: { type: 'roll', phase: 'before', on: 'damage', activation: 'optional' },
  steps: [{ type: 'rollModifier', value: 0 }, field === 'doubled' ? { type: 'outgoingDamage', multiplier: 2 } : { type: 'outgoingDamage', combo: true }] });

describe('TX3b required text defaults (shared with the host)', () => {
  it.each(fixture.steps.map(item => [item.name, item] as const))('fills %s', (_name, item) => {
    const step = structuredClone(item.step);
    expect(defaultStepText(step, { source: item.source })).toBe(item.expected);
    expect(fillStepTexts([step], { source: item.source })).toBe(1);
    expect((step as unknown as Record<string, unknown>)[item.field]).toBe(item.expected);
  });

  it.each(fixture.rules.map(item => [item.name, item] as const))('fills %s', (_name, item) => {
    expect(defaultRuleText(option(item.field), item.field, { source: item.source })).toBe(item.expected);
  });

  it('names a bound source by its placeholder', () => {
    expect(defaultStepText({ type: 'damageRules', extraDice: 1 }, { source: 'Glow', bound: true })).toBe('{source}');
    expect(defaultStepText({ type: 'repostRoll', where: { expr: 'die.kept' }, count: 1, prompt: 'Remove' }, { source: 'Glow', bound: true }))
      .toBe('{source}: no dice are left to remove');
  });
});
