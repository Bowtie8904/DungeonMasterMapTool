// Drives core/choice.ts pickers in the fake DOM (test-support/fake-dom.ts). Not imported by production code.
import type { FakeElement } from './fake-dom';

/** The option buttons of a segmented or card picker, in order. */
export function choiceButtons(picker: FakeElement): FakeElement[] {
  return picker.querySelectorAll('button').filter(button => button.classList.contains('choice-card') || button.parent?.classList.contains('choice-seg')
    && !button.parent.classList.contains('choice-groups'));
}

/** The label of an option button: a card's or portrait row's bold name, or a segment's text. */
export function choiceLabel(button: FakeElement): string {
  return button.classList.contains('choice-card') ? button.querySelector('b')!.text() : button.text();
}

/** The picker with this accessible name under `root` (its button group or its select). */
export function findChoice(root: FakeElement, label: string): FakeElement | undefined {
  return root.querySelectorAll('.choice').find(picker => picker.all().some(node => node.getAttribute('aria-label') === label));
}

/** The chosen option labels of a picker. */
export function chosenLabels(picker: FakeElement): string[] {
  const select = picker.querySelector('select');
  if (select) return select.children.filter(option => typeof option !== 'string' && option.value === select.value && option.value !== '')
    .map(option => (option as FakeElement).text());
  return choiceButtons(picker).filter(button => button.getAttribute('aria-checked') === 'true' || button.getAttribute('aria-pressed') === 'true')
    .map(choiceLabel);
}

/** The option labels of a picker. */
export function optionLabels(picker: FakeElement): string[] {
  const select = picker.querySelector('select');
  if (select) return select.children.filter(option => typeof option !== 'string' && option.value !== '').map(option => (option as FakeElement).text());
  return choiceButtons(picker).map(choiceLabel);
}

/** Chooses (or, in a multi-choice picker, toggles) the option with this label, like a click or a select change. */
export async function pickChoice(picker: FakeElement, label: string): Promise<void> {
  const select = picker.querySelector('select');
  if (select) {
    const option = select.children.find(item => typeof item !== 'string' && item.text() === label) as FakeElement | undefined;
    if (!option) throw new Error(`No option ${label}`);
    select.value = option.value;
    await select.dispatch('change');
    return;
  }
  const button = choiceButtons(picker).find(item => choiceLabel(item) === label);
  if (!button) throw new Error(`No option ${label} in ${optionLabels(picker).join(', ')}`);
  await button.click();
}
