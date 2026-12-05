// The roll dialog's Experiences row: the character may spend 1 Hope for each Experience it adds to a roll. The row starts with
// an Add button; the chosen Experiences show as removable chips, followed by a compact Add button while others remain, and the
// row's end shows what they cost.
import { signed } from '../../core/util/format';
import { button, el } from '../../core/dom';
import { openMenu } from '../../core/menu';
import type { Experience } from '../data';
import { experienceSpend, type ExperienceCost } from '../engine';
import { sharedJoin, sharedPlural, sharedText } from '../text-catalog';

export interface ExperiencePickerOptions {
  experiences: readonly Experience[];
  /** A companion's Experiences: the row is labelled for the companion. */
  companion: boolean;
  /** Whether a selected option of the roll offers an Experience cost replacement (Adept), for the cost hint. */
  offersReplacement(): boolean;
  /** The Experience cost replacements of the selected options. */
  replacements(): readonly ExperienceCost[];
  /** The character's Hope minus the Hope the roll's other costs already take. */
  hopeAvailable(): number;
  /** Runs after the chosen Experiences changed. */
  onChange(): void;
}

export interface ExperiencePicker {
  /** The row; empty and hidden when there is no Experience to choose. */
  element: HTMLElement;
  /** The chosen Experiences, in the order they were added. */
  chosen(): Experience[];
  /** Redraws the row: the cost hint, the total and whether another Experience is affordable. */
  refresh(): void;
  setDisabled(disabled: boolean): void;
}

const formatted = (experience: Experience) =>
  sharedText('rollDialog.experienceOption', { name: experience.name, modifier: signed(experience.mod) });

/** The Experiences row of a roll dialog. */
export function experiencePicker(options: ExperiencePickerOptions): ExperiencePicker {
  const { experiences, companion } = options;
  const picked: number[] = [];
  let disabled = false;
  let closeMenu: (() => void) | undefined;
  const costText = () => sharedText(options.offersReplacement() ? 'rollDialog.experienceCostAdept' : 'rollDialog.experienceCost');
  /** Whether the character can pay for one more Experience. */
  const affordable = () => experienceSpend(picked.length + 1, options.replacements()).hope <= options.hopeAvailable();
  const chips = el('span', { class: 'dh-exp-chips' });
  const total = el('span', { class: 'dh-exp-total' });
  const add = button('', () => toggleMenu(), { class: 'dh-exp-add' });
  add.setAttribute('aria-haspopup', 'menu');
  const element = el('div', { class: 'dh-exp-row' },
    el('span', { class: 'dh-exp-label' }, sharedText(companion ? 'rollDialog.companionExperiences' : 'rollDialog.experiences')), chips, total);
  element.hidden = experiences.length === 0;
  const choose = (index: number) => {
    picked.push(index);
    render();
    options.onChange();
    // With every Experience chosen the Add button is gone; focus goes to the last chip's remove button instead.
    if (add.hidden) [...chips.querySelectorAll<HTMLButtonElement>('.dh-exp-chip button')].at(-1)?.focus();
  };
  const remove = (index: number) => {
    picked.splice(picked.indexOf(index), 1);
    render();
    options.onChange();
    add.focus();
  };
  function toggleMenu(): void {
    if (closeMenu) { closeMenu(); return; }
    const canPay = affordable();
    closeMenu = openMenu(add, experiences.flatMap((experience, index) => picked.includes(index) ? [] : [{
      label: formatted(experience), disabled: !canPay, reason: sharedText('rollDialog.experienceUnaffordable'), choose: () => choose(index),
    }]), { class: 'dh-exp-menu', ariaLabel: sharedText('rollDialog.experienceMenu'), onClose: () => { closeMenu = undefined; } });
    add.setAttribute('aria-expanded', 'true');
  }
  /** Redraws the chips (only when the choice or the disabled state changed, so a focused control keeps its focus) and the rest. */
  const render = () => {
    chips.replaceChildren(...picked.map(index => {
      const experience = experiences[index];
      return el('span', { class: 'dh-exp-chip' }, formatted(experience),
        button('×', () => remove(index), { ariaLabel: sharedText('rollDialog.experienceRemove', { name: experience.name }), disabled }));
    }), add);
    refresh();
  };
  const refresh = () => {
    const compact = picked.length > 0;
    add.textContent = compact ? '+' : sharedText('rollDialog.experienceAdd', { cost: costText() });
    add.classList.toggle('compact', compact);
    // The compact button is a bare "+": its accessible name and tooltip say what it adds.
    const addMore = compact ? sharedText('rollDialog.experienceAddMore', { cost: costText() }) : '';
    add.setAttribute('aria-label', addMore || add.textContent);
    add.title = addMore;
    add.hidden = picked.length === experiences.length;
    add.disabled = disabled;
    if (!closeMenu) add.setAttribute('aria-expanded', 'false');
    const spend = experienceSpend(picked.length, options.replacements());
    total.textContent = [...spend.hope ? [sharedPlural('rollDialog.experienceHope', spend.hope, { count: spend.hope })] : [],
      ...spend.stress ? [sharedPlural('rollDialog.experienceStress', spend.stress, { count: spend.stress })] : []]
      .join(sharedJoin('rollDialog.experienceSpendJoin'));
    total.hidden = picked.length === 0;
  };
  render();
  return {
    element,
    chosen: () => picked.map(index => experiences[index]),
    refresh,
    setDisabled: value => {
      disabled = value;
      if (value) closeMenu?.();
      render();
    },
  };
}
