// A new behaviour shows its required texts and its steps' filled in, prefilled by the generators' own
// rules, and a catalog behaviour (every one of the test catalogs) shows its own texts.
import { describe, expect, it } from 'vitest';
import type { Rule, Step } from '../automation/schema';
import { missingRuleTexts, missingStepTexts, requiredRuleTexts } from '../automation/validate';
import { sharedText } from '../daggerheart/text-catalog';
import { newRule, newStep, prefillRequiredTexts, requiredStepTextFields, requiredTextFields } from './player-texts';
import { rulesOf } from '../test-support/catalog-rules';
import { testCatalogFiles } from '../test-support/test-catalogs';

const names = { source: 'Blazing Shield' };

describe('required texts for new behaviours', () => {
  it('prefills an action\'s label, button and report title from its name', () => {
    const rule = newRule('action', names, [newStep('spend', names)]);
    expect(rule.id).toMatch(/^[A-Za-z0-9_-]+$/);
    expect(missingRuleTexts(rule)).toEqual([]);
    expect(requiredTextFields(rule, names).map(({ pointer, value, prefilled }) => ({ pointer, value, prefilled }))).toEqual([
      { pointer: '/label', value: 'Blazing Shield', prefilled: false },
      { pointer: '/texts/button', value: 'Blazing Shield', prefilled: false },
      { pointer: '/texts/reportTitle', value: 'Blazing Shield', prefilled: false },
    ]);
  });

  it('lists the missing texts of a skeleton as prefilled, with plain names, without changing the rule', () => {
    const skeleton: Rule = { id: 'r', trigger: { type: 'roll', phase: 'before', on: 'attack', activation: 'optional' },
      steps: [{ type: 'rollModifier', value: 1 }, { type: 'outgoingDamage', multiplier: 2 }] };
    const fields = requiredTextFields(skeleton, names);
    expect(skeleton).toEqual({ id: 'r', trigger: { type: 'roll', phase: 'before', on: 'attack', activation: 'optional' },
      steps: [{ type: 'rollModifier', value: 1 }, { type: 'outgoingDamage', multiplier: 2 }] });
    expect(fields.map(field => field.field)).toEqual(requiredRuleTexts(prefillRequiredTexts(skeleton, names)));
    expect(fields.every(field => field.prefilled && field.value.trim() && field.name.trim() && field.help.trim())).toBe(true);
    expect(fields.find(field => field.field === 'option')).toMatchObject({ name: 'Option text', value: 'Blazing Shield' });
    expect(fields.find(field => field.field === 'doubled')?.value).toBe('Blazing Shield');
  });

  it('prefills required step texts, nested steps too, with pointers inside the rule', () => {
    const skeleton: Rule = { id: 'r', label: 'Mine', trigger: { type: 'roll', phase: 'after', on: 'damage', activation: 'optional' },
      texts: { chatButton: 'Go', reportTitle: 'Gone', roll: 'Again' },
      steps: [{ type: 'branch', condition: true, then: [{ type: 'repostRoll', where: true, count: 1, prompt: 'Remove a die' }] }] };
    const fields = requiredTextFields(skeleton, names);
    expect(fields.filter(field => field.step)).toEqual([expect.objectContaining({ pointer: '/steps/0/then/0/unavailable', step: 'repostRoll',
      name: 'Why it is unavailable', prefilled: true, value: sharedText('blocked.noDiceToRemove', { source: 'Blazing Shield' }) })]);
    expect(fields.filter(field => !field.step).every(field => !field.prefilled)).toBe(true);
    expect(missingStepTexts((prefillRequiredTexts(skeleton, names).steps[0] as { then: Step[] }).then[0])).toEqual([]);
  });

  it('gives every new step from the picker its required texts', () => {
    const step = newStep('requestAmount', names);
    expect(missingStepTexts(step)).toEqual([]);
    expect(requiredStepTextFields({ type: 'summonEntities', count: 1 }, names)).toEqual([expect.objectContaining({ pointer: '/unavailable',
      field: 'unavailable', prefilled: true })]);
    expect(requiredStepTextFields(step, names)).toEqual([expect.objectContaining({ pointer: '/unavailable', prefilled: false })]);
  });

  it('shows the catalog texts of every test catalog behaviour unchanged', () => {
    const problems: string[] = [];
    for (const file of testCatalogFiles())
      for (const { rule } of rulesOf(file))
        for (const field of requiredTextFields(rule as unknown as Rule, { source: String(file.entry.name) }))
          if (field.prefilled || !field.value.trim()) problems.push(`${file.category}/${file.stem} ${String(rule.id)} ${field.pointer}`);
    expect(problems).toEqual([]);
  });
});
