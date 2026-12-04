// The generators' defaults for missing required texts are identical in the browser and the host (the host's
// RequiredTextDefaultsTest reads the same fixture), and a bound effect names its source by placeholder. A default taken from
// the shared texts is named in the fixture by its key and variables (`text`) and compared with the texts in use, never with
// the shipped wording.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { sharedText } from '../daggerheart/text-catalog';
import { defaultRuleText, defaultStepText, fillStepTexts } from './required-texts';
import type { Rule, Step } from './schema';

interface SharedTextSpec { key: string; vars: Record<string, string> }
interface StepCase { name: string; source: string; step: Step; field: string; expected: string; text?: SharedTextSpec }
interface RuleCase { name: string; source: string; field: 'doubled' | 'combo'; expected: string }
const fixture = JSON.parse(readFileSync(fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/required-text-defaults.json',
  import.meta.url)), 'utf8')) as { steps: StepCase[]; rules: RuleCase[] };

/** The default a case expects: its shared text filled from the texts in use, or its literal (a name, a pool ID). */
const expectedOf = (item: StepCase) => item.text ? sharedText(item.text.key, item.text.vars) : item.expected;

const option = (field: 'doubled' | 'combo'): Rule => ({ id: 'option', label: 'Option',
  trigger: { type: 'roll', phase: 'before', on: 'damage', activation: 'optional' },
  steps: [{ type: 'rollModifier', value: 0 }, field === 'doubled' ? { type: 'outgoingDamage', multiplier: 2 } : { type: 'outgoingDamage', combo: true }] });

describe('required text defaults (shared with the host)', () => {
  it.each(fixture.steps.map(item => [item.name, item] as const))('fills %s', (_name, item) => {
    const step = structuredClone(item.step);
    expect(defaultStepText(step, { source: item.source })).toBe(expectedOf(item));
    expect(fillStepTexts([step], { source: item.source })).toBe(1);
    expect((step as unknown as Record<string, unknown>)[item.field]).toBe(expectedOf(item));
  });

  it.each(fixture.rules.map(item => [item.name, item] as const))('fills %s', (_name, item) => {
    expect(defaultRuleText(option(item.field), item.field, { source: item.source })).toBe(item.expected);
  });

  it('names a bound source by its placeholder', () => {
    expect(defaultStepText({ type: 'damageRules', extraDice: 1 }, { source: 'Glow', bound: true })).toBe('{source}');
    expect(defaultStepText({ type: 'repostRoll', where: { expr: 'die.kept' }, count: 1, prompt: 'Remove' }, { source: 'Glow', bound: true }))
      .toBe(sharedText('blocked.noDiceToRemove', { source: '{source}' }));
  });
});
