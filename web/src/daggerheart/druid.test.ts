// A class catalog's transformation forms (`form` steps of one group, read by `catalogFormSteps`) compose through `composeForm`. The
// test class "Test Shapechange Class" declares a family of forms of the group `test-shape`: ordinary forms, an evolved and a hybrid
// form of tier 3 and of tier 4.
import { describe, expect, it } from 'vitest';
import { testCatalog, testEntry } from '../test-support/test-catalogs';
import type { CompendiumEntry } from './compendium';
import { catalogFormSteps } from './druid';
import { composeForm, type TransformChoice } from '../automation/transform';
import type { FormStep } from '../automation/schema';

const GROUP = 'test-shape';
const forms = catalogFormSteps(testCatalog('classes'), GROUP);
/** The form steps the test class declares, as written in its entry. */
const declared = (testEntry<CompendiumEntry>('classes', 'test-shapechange-class').features ?? [])
  .flatMap(feature => ((feature.automation as { rules?: Array<{ steps: Array<{ type: string }> }> } | undefined)?.rules ?? []))
  .flatMap(rule => rule.steps).filter(step => step.type === 'form') as unknown as FormStep[];
const form = (name: string) => declared.find(step => step.name === name)!;
const build = (choice: TransformChoice) => composeForm(forms, choice, { group: GROUP, label: 'Test Shape', tier: 4 });

describe('transformation forms', () => {
  it('reads every form of the group the class catalog declares', () => {
    expect(forms.map(step => step.name)).toEqual(declared.map(step => step.name));
    expect(catalogFormSteps(testCatalog('classes'), 'no-such-group')).toEqual([]);
  });

  it('builds evolved forms on an ordinary base, with its features and the declared upgrades', () => {
    const evolved = build({ form: 'Test Evolved Form', base: 'Test Hunter Form' });
    expect(evolved.effect.weapon?.damage).toBe(form('Test Hunter Form').damage);
    expect(evolved.effect.features?.map(feature => feature.name)).toEqual(expect.arrayContaining(
      form('Test Hunter Form').features!.map(feature => feature.name)));
    // The evolved damage bonus is a damage roll modifier.
    const bonus = evolved.effect.automation?.rules.flatMap(rule => rule.trigger.type === 'roll' && rule.trigger.on === 'damage' ? rule.steps : []);
    expect(bonus).toEqual([{ type: 'rollModifier', value: form('Test Evolved Form').evolved!.damage }]);
    // `increaseDie` raises the base's damage die one size.
    const greater = build({ form: 'Test Greater Evolved Form', base: 'Test Hunter Form' }).effect;
    expect(form('Test Greater Evolved Form').evolved!.increaseDie).toBe(true);
    expect(form('Test Hunter Form').damage).toBe('d6+1');
    expect(greater.weapon?.damage).toBe('d8+1');
    // A base above the evolved form's maxTier, or an evolved or hybrid base, is refused.
    expect(form('Test Winged Form').tier).toBeGreaterThan(form('Test Evolved Form').evolved!.maxTier);
    expect(() => build({ form: 'Test Evolved Form', base: 'Test Winged Form' })).toThrow();
    expect(() => build({ form: 'Test Greater Evolved Form', base: 'Test Evolved Form' })).toThrow();
  });

  it('validates hybrid counts, ordinary categories and distinct selections', () => {
    const hybrid = form('Test Hybrid Form').hybrid!;
    expect(hybrid.count).toBe(2);
    const choice = { form: 'Test Hybrid Form', categories: ['Test Swift Form', 'Test Hunter Form'],
      advantages: ['leap', 'locate', 'sneak', 'attack'], features: ['Test Swift Step', 'Test Pack Tactics'] };
    const built = build(choice);
    expect(built.stress).toBe(hybrid.stress);
    expect(built.effect.features?.map(feature => feature.name)).toEqual(expect.arrayContaining(choice.features));
    expect(() => build({ ...choice, features: ['Test Swift Step', 'Test Swift Step'] })).toThrow();
    expect(() => build({ ...choice, categories: ['Test Swift Form', 'Test Swift Form'] })).toThrow();
    expect(() => build({ ...choice, categories: ['Test Evolved Form', 'Test Hunter Form'] })).toThrow();
  });
});
