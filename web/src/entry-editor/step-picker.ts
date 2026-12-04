// Task CE4: the "Add a step" picker (mockup AddStep.html): families on the left ("Most used" first), the steps of a family as cards,
// a step that does not fit this behaviour greyed out with the reason on its card, and a details pane with the step's help, what the
// GM sets and an example from the catalog. Which steps fit comes from the descriptors' placements (`stepUnavailable`, CE1), which
// mirror the validator's context rules.

import { isKey } from '../chat';
import { stepUnavailable, type StepPlace } from './contexts';
import { COMMON_STEPS, STEP_GROUPS, STEPS } from './descriptors';
import { EDITOR_WORDS, words } from './editor-words';
import type { StepGroup } from './types';
import { button, el } from '../core/dom';

export interface PickerStep { type: string; name: string; help: string; reason?: string }
export interface PickerFamily { id: 'common' | StepGroup; name: string; steps: PickerStep[] }

/** The picker's families with each step's availability at `where` ("Most used" first, then the descriptor groups). */
export function pickerFamilies(where: StepPlace): PickerFamily[] {
  const item = (type: string): PickerStep => {
    const descriptor = STEPS[type];
    const reason = stepUnavailable(type, where);
    return { type, name: descriptor.name, help: descriptor.help, ...reason && { reason } };
  };
  const families: PickerFamily[] = [{ id: 'common', name: EDITOR_WORDS.pickerCommon, steps: COMMON_STEPS.map(item) }];
  for (const group of Object.keys(STEP_GROUPS) as StepGroup[]) {
    const steps = Object.keys(STEPS).filter(type => STEPS[type].group === group).map(item);
    if (steps.length) families.push({ id: group, name: STEP_GROUPS[group].name, steps });
  }
  return families;
}

const titleOf = (stem: string) => stem.split('-').map(part => part.charAt(0).toUpperCase() + part.slice(1)).join(' ');

export interface PickerOptions {
  /** The behaviour's name for the title. */
  behaviour: string;
  where: StepPlace;
  /** The step the new one goes after (1-based), or undefined for the end. */
  after?: number;
  pick(type: string): void;
  /** What the catalog example does with the step, in words ("Dark Whispers: Spend 1 Stress."), when it can be looked up. */
  example?(type: string): Promise<string | undefined>;
}

/** Opens the picker as an in-app dialog. */
export function openStepPicker(options: PickerOptions): HTMLDialogElement {
  const previous = document.activeElement;
  const families = pickerFamilies(options.where);
  const dialog = el('dialog', { class: 'app-message-dialog ee-picker' });
  dialog.setAttribute('aria-label', words(EDITOR_WORDS.pickerTitle, { name: options.behaviour }));
  const nav = el('div', { class: 'ee-picker-families', role: 'tablist' });
  const cards = el('div', { class: 'ee-picker-cards' });
  const details = el('div', { class: 'ee-picker-details', role: 'region' });
  details.setAttribute('aria-live', 'polite');
  const find = el('input', { type: 'search', placeholder: EDITOR_WORDS.pickerFind });
  find.setAttribute('aria-label', EDITOR_WORDS.pickerFind);
  let family: PickerFamily = families[0];
  let chosen: PickerStep | undefined;

  const showDetails = (step: PickerStep | undefined) => {
    chosen = step;
    details.replaceChildren();
    if (!step) return;
    const descriptor = STEPS[step.type];
    details.append(el('h4', {}, step.name), el('p', {}, step.help));
    const fieldNames = Object.values(descriptor.fields).filter(field => !field.advanced).map(field => field.name);
    if (fieldNames.length) details.append(el('p', { class: 'ee-muted' }, `${EDITOR_WORDS.pickerFields} ${fieldNames.join(', ')}`));
    if (descriptor.example) {
      const line = el('p', { class: 'ee-muted ee-example' }, words(EDITOR_WORDS.pickerExample, { name: titleOf(descriptor.example.entry) }));
      details.append(line);
      void options.example?.(step.type).then(text => {
        if (text && chosen === step) line.textContent = words(EDITOR_WORDS.pickerExample, { name: text });
      }).catch(() => undefined);
    }
    if (step.reason) details.append(el('p', { class: 'ee-reason' }, step.reason));
    const add = button(EDITOR_WORDS.pickerAdd, () => { dialog.close(); options.pick(step.type); }, { class: 'primary', disabled: !!step.reason });
    details.append(add);
  };

  const drawCards = () => {
    cards.replaceChildren();
    const query = find.value.trim().toLowerCase();
    const steps = query
      ? [...new Map(families.flatMap(item => item.steps).map(step => [step.type, step])).values()]
        .filter(step => `${step.name} ${step.help}`.toLowerCase().includes(query))
      : family.steps;
    for (const step of steps) {
      const card = el('button', { type: 'button', class: `ee-picker-card${step.reason ? ' disabled' : ''}` },
        el('strong', {}, step.name), el('span', {}, step.help), ...step.reason ? [el('small', { class: 'ee-reason' }, step.reason)] : []);
      card.dataset.step = step.type;
      if (step.reason) card.setAttribute('aria-disabled', 'true');
      card.setAttribute('aria-label', step.reason ? `${step.name}. ${step.reason}` : `${step.name}. ${step.help}`);
      card.addEventListener('click', () => showDetails(step));
      card.addEventListener('dblclick', () => { if (!step.reason) { dialog.close(); options.pick(step.type); } });
      cards.append(card);
    }
    if (family.id === 'class' && !query) cards.append(el('p', { class: 'ee-muted' }, EDITOR_WORDS.pickerClassNote));
  };

  const drawNav = () => {
    nav.replaceChildren();
    for (const item of families) {
      const tab = el('button', { type: 'button', class: `ee-picker-family${item === family ? ' active' : ''}` },
        item.name, el('span', { class: 'ee-count' }, String(item.steps.filter(step => !step.reason).length)));
      tab.setAttribute('role', 'tab');
      tab.setAttribute('aria-selected', String(item === family));
      tab.dataset.family = item.id;
      tab.addEventListener('click', () => { family = item; find.value = ''; drawNav(); drawCards(); showDetails(undefined); });
      nav.append(tab);
    }
  };
  find.addEventListener('input', drawCards);

  const where = options.after === undefined ? EDITOR_WORDS.pickerWhere : words(EDITOR_WORDS.pickerWhereAfter, { n: options.after });
  const close = button(EDITOR_WORDS.close, () => dialog.close());
  dialog.append(
    el('div', { class: 'ee-picker-head' }, el('div', {}, el('h3', {}, words(EDITOR_WORDS.pickerTitle, { name: options.behaviour })),
      el('p', { class: 'ee-muted' }, where)), close),
    find,
    el('div', { class: 'ee-picker-body' }, nav, cards, details),
    el('p', { class: 'ee-muted' }, EDITOR_WORDS.pickerDisabled));
  dialog.addEventListener('keydown', event => { if (isKey(event as KeyboardEvent, 'Escape')) dialog.close(); });
  dialog.addEventListener('close', () => {
    dialog.remove();
    if (previous instanceof HTMLElement && previous.isConnected) previous.focus();
  }, { once: true });
  drawNav();
  drawCards();
  document.body.append(dialog);
  dialog.showModal();
  find.focus();
  void chosen;
  return dialog;
}
