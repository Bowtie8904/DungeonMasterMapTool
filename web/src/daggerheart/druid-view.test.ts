// The form dialog of a `transform` step over the test class's form family ("Test Shapechange Class", group `test-shape`).
import { afterEach, describe, expect, it, vi } from 'vitest';
import { testCatalog } from '../test-support/test-catalogs';
import { chooseForm } from './druid-view';
import { emptyCharacter, tierOf } from './data';
import { catalogFormSteps } from './druid';
import { sharedPlural, sharedText } from './text-catalog';
import { installFakeDom, openDialog, type FakeElement } from '../test-support/fake-dom';
import { choiceButtons, choiceLabel, chosenLabels, findChoice, optionLabels, pickChoice } from '../test-support/choice';

afterEach(() => vi.unstubAllGlobals());

const LABEL = 'Test Shape';
const forms = catalogFormSteps(testCatalog('classes'), 'test-shape');
const byName = (name: string) => forms.find(form => form.name === name)!;
const ordinary = (maxTier: number) => forms.filter(form => form.tier <= maxTier && !form.evolved && !form.hybrid).map(form => form.name);

describe('transformation form picker', () => {
  const setup = (level: number, evolution = false) => {
    const c = emptyCharacter('Shapechanger');
    c.level = level;
    const { body } = installFakeDom();
    const submit = vi.fn();
    chooseForm({ forms, tier: tierOf(level), evolution, label: LABEL }, submit);
    return { c, submit, dialog: openDialog(body)! };
  };
  const categories = (dialog: FakeElement) => findChoice(dialog, sharedText('formDialog.categoryAria', { label: LABEL }))!;

  it('only offers forms of the character tier as cards with their tier, stats and features, and cancellation does not spend anything', () => {
    const { c, submit, dialog } = setup(1);
    const picker = categories(dialog);
    const tierOne = forms.filter(form => form.tier <= 1);
    expect(optionLabels(picker)).toEqual(tierOne.map(form => form.name));
    expect(chosenLabels(picker)).toEqual([tierOne[0].name]);
    const ordinary = tierOne.find(form => form.trait && form.features?.length)!;
    const card = choiceButtons(picker).find(button => choiceLabel(button) === ordinary.name)!;
    expect(card.querySelectorAll('.card-chip').map(chip => chip.text())).toEqual([sharedText('formDialog.tier', { tier: ordinary.tier }),
      `${ordinary.trait} ${sharedText('formDialog.chip.bonus', { bonus: ordinary.bonus })}`,
      `${sharedText('formDialog.chip.evasion')} ${sharedText('formDialog.chip.bonus', { bonus: ordinary.evasion })}`,
      sharedText('formDialog.chip.attack', { range: ordinary.range ?? sharedText('formDialog.meleeRange'), damage: ordinary.damage })]);
    expect(card.querySelectorAll('.card-chip-value').map(value => value.text())).toEqual([sharedText('formDialog.chip.bonus', { bonus: ordinary.bonus }),
      sharedText('formDialog.chip.bonus', { bonus: ordinary.evasion })]);
    const features = card.querySelectorAll('.card-feature');
    expect(features.map(feature => feature.querySelector('.card-feature-name')!.text())).toEqual(ordinary.features!.map(feature => feature.name));
    expect(features[0].querySelector('.card-feature-text')!.text()).toBe(ordinary.features![0].text);
    if (ordinary.examples) expect(card.querySelector('.card-subtitle')!.text()).toBe(ordinary.examples);
    if (ordinary.advantages?.length) {
      expect(card.querySelector('.card-heading')!.text()).toBe(sharedText('formDialog.advantagesHeading'));
      expect(card.querySelectorAll('.card-pill').map(pill => pill.text())).toEqual(ordinary.advantages);
    }
    expect(dialog.classList.contains('wide')).toBe(true);
    const before = JSON.stringify(c);
    dialog.close();
    expect(submit).not.toHaveBeenCalled();
    expect(JSON.stringify(c)).toBe(before);
  });

  it('collects an explicit Evolution trait and the evolved form base', async () => {
    const { submit, dialog } = setup(8, true);
    await pickChoice(categories(dialog), 'Test Greater Evolved Form');
    const base = findChoice(dialog, sharedText('formDialog.baseCategory'))!;
    expect(optionLabels(base)).toEqual(ordinary(byName('Test Greater Evolved Form').evolved!.maxTier));
    await pickChoice(base, 'Test Winged Form');
    const trait = findChoice(dialog, sharedText('formDialog.traitAria'))!;
    // Six traits, one chosen: a dropdown.
    expect(trait.querySelector('select')).not.toBeNull();
    await pickChoice(trait, 'Knowledge');
    await dialog.buttons(sharedText('formDialog.transform'))[0].click();
    expect(submit).toHaveBeenCalledWith({ form: 'Test Greater Evolved Form', base: 'Test Winged Form', trait: 'Knowledge' });
  });

  it('offers a hybrid only ordinary forms up to its maxTier as parts', async () => {
    const { submit, dialog } = setup(8);
    await pickChoice(categories(dialog), 'Test Greater Hybrid Form');
    const hybrid = byName('Test Greater Hybrid Form').hybrid!;
    const parts = findChoice(dialog, sharedPlural('formDialog.chooseCategories', hybrid.count, { count: hybrid.count, stress: hybrid.stress }))!;
    expect(optionLabels(parts)).toEqual(ordinary(hybrid.maxTier));
    expect(optionLabels(parts)).not.toContain('Test Evolved Form');
    expect(optionLabels(parts)).not.toContain('Test Hybrid Form');
    const [first, second] = ordinary(hybrid.maxTier);
    await pickChoice(parts, first);
    await pickChoice(parts, second);
    const features = findChoice(dialog, sharedPlural('formDialog.chooseFeatures', hybrid.features, { count: hybrid.features }))!;
    const offered = optionLabels(features);
    expect(offered.length).toBeGreaterThan(0);
    await pickChoice(features, offered[0]);
    await dialog.buttons(sharedText('formDialog.transform'))[0].click();
    expect(submit).toHaveBeenCalledWith(expect.objectContaining({ form: 'Test Greater Hybrid Form', categories: [first, second], features: [offered[0]] }));
  });
});
