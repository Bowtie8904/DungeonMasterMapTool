// Generic automation widgets. They render surface read models from surfaces.ts with the
// same structure, classes and wording as the other sheet controls, and never look at feature names or IDs.

import { el, openDialog, setDisabledReason, type DialogOptions } from '../../core/dom';
import { openMenu } from '../../core/menu';
import { chatButtonClass, isActionMenu, sectionButtonClass, type ActionItem, type ActionMenuView, type ActionView, type CounterView, type EffectCounterView, type EntityView, type ModeView, type ResourceView, type RollRuleView, type SourceView, type StateFieldView } from './surfaces';
import { summonProblem, type SummonRequest } from '../../automation/runtime';
import { signed } from '../../core/util/format';
import { literalText } from '../../automation/required-texts';
import { sharedPlural, sharedText } from '../text-catalog';
import { choiceField, SEGMENT_LABEL_MAX, type ChoiceControl } from '../../core/choice';
import { stepper, stepperField, type StepperControl } from '../../core/stepper';
import { characterChoice, characterOption, gameChoice, type CharacterIdentity } from '../game-choice';

/** The hover text of a resource the page cannot adjust. */
export const resourceReadOnly = (): string => sharedText('widgets.resourceReadOnly');

/** Remaining uses of a limited source or action, as "left/max per rest". */
export function usageCounter(view: CounterView): HTMLElement {
  return el('span', { class: 'muted usage-counter', style: 'font-size:11.5px' }, view.text);
}

/** Sets a resource by hand to the entered value; resolves once the change settled (applied or not). */
export type ResourceAdjust = (resource: ResourceView, value: number) => Promise<void>;

/**
 * A declared source resource with its current value. With `adjust` the player can set it by hand, like a resource input;
 * otherwise it is read-only.
 */
export function resourceField(view: ResourceView, adjust?: ResourceAdjust): HTMLElement {
  // A displayed value (the step's `display`) is a read-only presentation of the stored one.
  if (!adjust || view.shown !== undefined)
    return el('label', { class: 'muted', style: 'font-size:12px;display:flex;gap:4px;align-items:center' }, view.label, resourceInput(view));
  const control = stepper({ value: view.value, min: 0, max: view.room ?? view.max ?? Infinity, label: view.label, onChange: async value => {
    control.disabled = true;
    try { await adjust(view, value); } finally { control.disabled = false; }
  } });
  return el('div', { class: 'muted resource-field', style: 'font-size:12px;display:flex;gap:4px;align-items:center' }, view.label, control.element);
}

/**
 * Grouped resources (`resource.group`), shaped like `resourceGroupControls`: one circular slot per resource (its label
 * visually hidden, read by assistive technology) in a `dh-resource-group` whose tooltip is "group: total / groupMax".
 */
export function resourceGroupField(views: readonly ResourceView[], adjust?: ResourceAdjust): HTMLElement {
  const group = views[0].group ?? views[0].label;
  const limit = views.find(view => view.groupMax !== undefined)?.groupMax;
  const total = views.reduce((n, view) => n + view.value, 0);
  const title = limit === undefined ? group : `${group}: ${total} / ${Math.max(0, limit)}`;
  return el('div', { class: 'dh-resource-group', role: 'group', ariaLabel: group, title },
    ...views.map(view => el('label', { class: 'dh-resource-slot' }, el('span', { class: 'dh-resource-slot-label' }, view.label),
      resourceInput(view, adjust))));
}

/**
 * The fields of a source's resources in declaration order: an ungrouped one as `resourceField`, each group once, where its
 * first member is, as `resourceGroupField` (`wrapGroup` frames it, as the card row "group [circles]").
 */
export function resourceFields(views: readonly ResourceView[], adjust?: ResourceAdjust,
  wrapGroup: (group: string, widget: HTMLElement) => HTMLElement = (_group, widget) => widget): HTMLElement[] {
  const seen = new Set<string>();
  return views.flatMap(view => {
    if (view.group === undefined) return [resourceField(view, adjust)];
    if (seen.has(view.group)) return [];
    seen.add(view.group);
    return [wrapGroup(view.group, resourceGroupField(views.filter(other => other.group === view.group), adjust))];
  });
}

/** The card row of a resource group: the group name and its circles. */
const groupRow = (group: string, widget: HTMLElement) => el('div', { class: 'row' }, group, widget);

/** The input of a resource: a circle slot of a group, or the read-only value of a resource the page cannot adjust. */
function resourceInput(view: ResourceView, adjust?: ResourceAdjust): HTMLInputElement {
  // A displayed value (the step's `display`) is a read-only presentation of the stored one.
  if (view.shown !== undefined) adjust = undefined;
  const input = el('input', { type: 'number', min: '0', step: '1', value: String(view.shown ?? view.value), ariaLabel: view.label,
    ...!adjust && { readOnly: true, title: resourceReadOnly() } });
  // The maximum is the room the resource's group leaves it.
  const max = view.room ?? view.max;
  if (max !== undefined) input.max = String(max);
  if (adjust) input.addEventListener('change', async () => {
    if (!Number.isFinite(input.valueAsNumber)) { input.value = String(view.value); return; }
    input.disabled = true;
    try { await adjust(view, input.valueAsNumber); } finally { input.disabled = false; }
  });
  return input as HTMLInputElement;
}

/** Read-only counter of an active effect: its label and "value / dMax" (or "Inactive"). */
export function effectCounterField(view: EffectCounterView): HTMLElement {
  return el('span', { class: 'muted', style: 'font-size:12px;display:flex;gap:4px;align-items:center' }, view.label,
    el('output', { ariaLabel: view.label }, view.text));
}

/** Read-only active mode of a source's mode group: the group name and the active mode's name. */
export function modeField(view: ModeView): HTMLElement {
  const group = view.group.replace(/[-_]+/g, ' ');
  const label = group[0].toUpperCase() + group.slice(1);
  return el('span', { class: 'muted mode-field', style: 'font-size:12px;display:flex;gap:4px;align-items:center' }, label,
    el('output', { ariaLabel: label }, view.label));
}

/** A read-only entity the source holds, beside its modes: its name and its stats ("hp 3, stress 1"). */
export function entityField(view: EntityView): HTMLElement {
  const stats = Object.entries(view.stats).map(([key, value]) => `${key} ${value}`).join(', ');
  return el('span', { class: 'muted entity-field', style: 'font-size:12px;display:flex;gap:4px;align-items:center' }, view.name,
    el('output', { ariaLabel: view.name }, stats));
}

/**
 * An editable number state, shaped like the card number fields: the label and a whole-number input. A blank
 * value clears an optional state; anything else that is not a whole number shows an error and changes nothing.
 * `edit` commits the change and returns an error message when it failed.
 */
export function stateField(view: StateFieldView, edit: (view: StateFieldView, value: number | string | undefined) => Promise<string | undefined>): HTMLElement[] {
  // A set-once field that holds a value shows it read-only, as the "Element: Fire" line.
  if (view.once && view.value !== undefined) return [el('p', { class: 'muted state-field' }, sharedText('widgets.stateField.once', { label: view.label, value: view.value }))];
  if (view.options) {
    // A choice field (an enum state): the values as a picker; a long list starts with a blank prompt.
    const error = el('span', { class: 'error', role: 'alert' });
    const picker = gameChoice({ label: view.label, options: view.options.map(option => ({ id: option, label: option })),
      value: typeof view.value === 'string' ? [view.value] : [], placeholder: sharedText('widgets.stateField.choose', { label: view.label.toLowerCase() }),
      class: 'state-field-input', onChange: async ([value]) => {
        // The blank prompt changes nothing.
        if (!value) return;
        error.textContent = '';
        error.textContent = await edit(view, value) ?? '';
      } });
    return [choiceField(view.label, picker, 'state-field'), error];
  }
  const input = el('input', { type: 'number', class: 'state-field-input', step: '1', value: view.value === undefined ? '' : String(view.value),
    ariaLabel: view.label });
  const error = el('span', { class: 'error', role: 'alert' });
  input.addEventListener('change', async () => {
    let value: number | undefined;
    if (input.value.trim() === '' && view.optional) value = undefined;
    else if (Number.isSafeInteger(input.valueAsNumber)) value = input.valueAsNumber;
    else {
      error.textContent = view.optional ? sharedText('widgets.stateField.wholeOrBlank', { label: view.label.toLowerCase() }) : sharedText('widgets.stateField.whole');
      return;
    }
    error.textContent = '';
    error.textContent = await edit(view, value) ?? '';
  });
  return [el('label', { class: 'state-field' }, view.label, input), error];
}

/**
 * Sheet action button, styled by its rule's `presentation.sheetButton` (primary without it). It keeps its text and is disabled
 * with the blocker as tooltip, and while its run is in progress.
 */
export function actionButton(view: ActionView, run: (view: ActionView) => Promise<void>): HTMLButtonElement {
  const button = el('button', { type: 'button', class: chatButtonClass(view.rule.presentation?.sheetButton, 'primary') }, view.text);
  setDisabledReason(button, view.blocker && (view.title || view.blocker));
  let busy = false;
  button.addEventListener('click', async () => {
    if (busy || view.blocker) return;
    busy = true;
    button.disabled = true;
    try { await run(view); } finally {
      busy = false;
      button.disabled = !!view.blocker;
    }
  });
  return button;
}

/**
 * Sheet button menu: its label and a menu marker, styled by the menu's `style` (primary without it). A click opens the menu of
 * its actions, each with its own text; a blocked one stays in the menu, disabled, with its blocker. The button is disabled while
 * a chosen action runs, and when every action is blocked for the same reason.
 */
export function actionMenuButton(view: ActionMenuView, run: (view: ActionView) => Promise<void>): HTMLButtonElement {
  const button = el('button', { type: 'button', class: `${chatButtonClass(view.menu.style, 'primary')} action-menu-button` },
    view.text, el('span', { class: 'action-menu-marker', ariaHidden: 'true' }, '\u25BE'));
  button.setAttribute('aria-haspopup', 'menu');
  setDisabledReason(button, view.blocker && (view.title || view.blocker));
  let busy = false;
  button.addEventListener('click', () => {
    if (busy || view.blocker) return;
    openMenu(button, view.actions.map(action => ({ label: action.text, disabled: !!action.blocker,
      ...action.blocker && { reason: action.title || action.blocker },
      choose: async () => {
        busy = true;
        button.disabled = true;
        try { await run(action); } finally {
          busy = false;
          button.disabled = !!view.blocker;
        }
      } })), { ariaLabel: view.text });
  });
  return button;
}

/** The control of one row item: an action button or a button menu. */
const actionControl = (item: ActionItem, run: (view: ActionView) => Promise<void>): HTMLButtonElement =>
  isActionMenu(item) ? actionMenuButton(item, run) : actionButton(item, run);

/**
 * Fills `row` (by default a new `div.row.actions`) with one source: resources, free actions, limited-action
 * groups and trailing counters, in that order. Returns null when the source has nothing to show on the sheet.
 * `part` `actions` omits the resources (a `resourceLayout: 'card'` source) and `resources` shows only them.
 */
export function sourceRow(view: SourceView, label: string, run: (view: ActionView) => Promise<void>,
  row: HTMLElement = el('div', { class: 'row actions' }), part: 'all' | 'actions' | 'resources' = 'all',
  editState?: (view: StateFieldView, value: number | string | undefined) => Promise<string | undefined>, adjust?: ResourceAdjust): HTMLElement | null {
  const { layout } = view;
  const resources = part === 'actions' ? [] : view.resources;
  if (part === 'resources') {
    if (!resources.length) return null;
    row.replaceChildren(...resourceFields(resources, adjust, groupRow));
    return row;
  }
  const fields = editState ? view.stateFields : [];
  if (!resources.length && !view.modes.length && !view.entities.length && !view.effectCounters.length && !layout.loose.length
    && !layout.groups.length && !layout.trailing.length && !fields.length) return null;
  row.replaceChildren(...resourceFields(resources, adjust, groupRow), ...view.modes.map(modeField), ...view.entities.map(entityField),
    ...view.effectCounters.map(effectCounterField),
    ...layout.loose.map(item => actionControl(item, run)));
  for (const group of layout.groups)
    row.append(el('span', { class: 'row actions', ariaLabel: sharedText('widgets.limitedActionsAria', { label }) },
      ...group.actions.map(item => actionControl(item, run)), usageCounter(group.counter)));
  row.append(...layout.trailing.map(usageCounter));
  // Editable state fields follow the actions, where the card number fields sit.
  for (const field of fields) row.append(...stateField(field, editState!));
  return row;
}

/**
 * Roll-dialog option row text after the bold name: " - text (+value) +1d6 (cost)"; the text is left out when it only repeats
 * the name (a DM effect's option is named and labelled by the effect).
 */
export function optionRowText(view: RollRuleView): string {
  // An option text of its own (not the rule's label repeated, which is what a rule without its own wording sets)
  // may already name the value and dice; then they are not repeated after it.
  const own = view.rule.texts?.option;
  const custom = own !== undefined && own !== '{label}' && own !== literalText(view.rule.label ?? '');
  return `${view.text === view.name ? '' : ` - ${view.text}`}${view.value && !(custom && !view.amount?.bonusSuffix && view.text.includes(signed(view.value)))
    ? ` (${signed(view.value)}${view.amount?.bonusSuffix ?? ''})` : ''}${view.dice.filter(dice =>
    !(custom && view.text.includes(dice.replace(/^[+-]1?/, '')))).map(dice => ` ${dice}`).join('')}`
    + `${view.costText ? ` (${view.costText}${view.amount?.costSuffix ?? ''})` : ''}`;
}

/**
 * The most options a roll option's inline choice shows as a pill toggle; more, or any label longer than
 * {@link SEGMENT_LABEL_MAX}, become a compact select.
 */
export const ROLL_TOGGLE_MAX = 3;

/** Roll-dialog option row with a checkbox; returns the row and its input. */

export function rollOptionRow(view: RollRuleView, onChange?: (checked: boolean, controlChanged: boolean) => void):
  { row: HTMLElement; input: HTMLInputElement; amount?: HTMLInputElement; choices: Map<string, ChoiceControl> } {
  const input = el('input', { type: 'checkbox', checked: view.checked, disabled: view.disabled });
  input.addEventListener('change', () => onChange?.(input.checked, false));
  const choice = el('label', { class: 'dh-roll-option' }, input,
    el('span', {}, el('b', {}, view.name), optionRowText(view),
      ...(view.detail ? [el('small', { class: 'muted' }, view.detail)] : []),
      ...(view.blocker ? [el('small', { class: 'error' }, view.blocker)] : [])));
  const amount = view.amount && stepper({ value: view.amount.value, min: view.amount.min, max: view.amount.max, label: view.amount.label,
    onChange: () => onChange?.(input.checked, true) });
  const choices = new Map<string, ChoiceControl>();
  // An inline choice sits in the control column without a caption (its prompt is the accessible name): up to
  // ROLL_TOGGLE_MAX short options as a small pill toggle, more or longer ones as a compact select (long pills
  // never wrap, so they would squeeze the option text beside them to nothing).
  const controls = (view.choices ?? []).map(control => {
    const options = control.options.map(option => ({ id: option.id, label: `${option.label}${option.detail === undefined ? '' : ` ${signed(option.detail)}`}` }));
    const pills = options.length <= ROLL_TOGGLE_MAX && options.every(option => option.label.length <= SEGMENT_LABEL_MAX);
    const picker = gameChoice({ label: control.ariaLabel, value: [control.value], onChange: () => onChange?.(input.checked, true),
      presentation: pills ? 'segmented' : 'select', class: 'choice-compact', options });
    choices.set(control.binding, picker);
    return el('div', { class: 'dh-roll-option-control' }, picker.element);
  });
  return { row: el('div', { class: 'dh-roll-option-row' }, choice,
    ...amount ? [el('div', { class: 'dh-roll-option-control' }, el('span', {}, view.amount!.label), amount.element)] : [], ...controls), input,
    choices, ...amount && { amount: amount.input } };
}

/** After-roll trigger button, styled by its presentation section; a blocked one keeps its text, the blocker is its tooltip. */
export function rollTriggerButton(view: RollRuleView, run: (view: RollRuleView) => Promise<void>): HTMLButtonElement {
  const button = el('button', { type: 'button', class: sectionButtonClass(view.section) }, view.button);
  setDisabledReason(button, view.blocker && (view.title || view.blocker));
  let busy = false;
  button.addEventListener('click', async () => {
    if (busy || view.blocker) return;
    busy = true;
    button.disabled = true;
    try { await run(view); } finally {
      busy = false;
      button.disabled = !!view.blocker;
    }
  });
  return button;
}

/** Inline error or status message, announced to assistive technology. */
export function inlineMessage(text: string): HTMLElement {
  return el('div', { class: 'error', role: 'alert' }, text);
}

/** "ACTION USED"-style report body: title and one item per line. */
export function reportView(report: { title: string; lines: readonly string[] }): HTMLElement {
  return el('div', { class: 'v2-report' }, el('p', {}, el('b', {}, report.title)),
    ...(report.lines.length ? [el('ul', {}, ...report.lines.map(line => el('li', {}, line)))] : []));
}

/** An option of a selection dialog; `identity` shows it as a character or entity row (`selectionDialog`). */
export interface SelectionItem { id: string; label: string; detail?: string; identity?: CharacterIdentity }
export interface SelectionRequest { title: string; prompt: string; items: readonly SelectionItem[]; min: number; max: number }

function countText(min: number, max: number): string {
  return min === max ? sharedText('widgets.count.exactly', { min }) : max >= 2147483647 ? sharedText('widgets.count.atLeast', { min })
    : sharedText('widgets.count.range', { min, max });
}

/** A themed dialog titled `title` (also its accessible name), which returns focus where it was once closed. */
function modal(title: string, options: Omit<DialogOptions, 'title' | 'class'> & { class?: string }): HTMLDialogElement {
  return openDialog({ ...options, title, class: options.class ?? 'dh dh-rolldlg', ariaLabel: title, heading: 'h4', restoreFocus: true });
}

/**
 * Themed selection dialog for targets and entities: the prompt and the candidates as a character picker (portrait and name only,
 * `detail` is searchable but not shown). A single answer starts on the first candidate; Continue checks the number chosen.
 * Resolves the selected IDs, or undefined when cancelled.
 */
export function selectionDialog(request: SelectionRequest): Promise<string[] | undefined> {
  const single = request.min === 1 && request.max === 1;
  const picker = characterChoice({ label: request.prompt, max: Math.max(1, request.max), min: 0,
    options: request.items.map(item => ({ ...characterOption({ id: item.id, name: item.label }, item.identity), ...item.detail && { keywords: item.detail } })),
    value: single && request.items.length ? [request.items[0].id] : [], onChange: () => { error.textContent = ''; } });
  const error = el('div', { class: 'error', role: 'alert' });
  const cancel = el('button', { type: 'button' }, sharedText('dialog.cancel'));
  const go = el('button', { type: 'button', class: 'primary', disabled: request.items.length < request.min }, sharedText('dialog.continue'));
  const body = request.items.length ? [choiceField(request.prompt, picker, 'v2-selection'), error]
    : [el('p', {}, request.prompt), el('p', { class: 'muted' }, sharedText('widgets.select.nothing')), error];
  return new Promise(resolve => {
    let selected: string[] | undefined;
    const dialog = modal(request.title, { body, actions: [cancel, go], cancel, primary: go, onClose: () => resolve(selected) });
    cancel.addEventListener('click', () => dialog.close());
    go.addEventListener('click', () => {
      const ids = picker.values;
      if (ids.length < request.min || ids.length > request.max) {
        error.textContent = sharedText('widgets.select.count', { count: countText(request.min, request.max) });
        return;
      }
      selected = ids;
      dialog.close();
    });
    if (request.items.length) picker.focus(); else cancel.focus();
  });
}

/**
 * Themed dialog of a `choose` step: the prompt and the options as a choice picker (`gameChoice`). When exactly one answer is
 * asked it starts on the first option. Continue is enabled while the number of chosen options is within `min` and `max`.
 * Resolves the chosen IDs, or undefined when cancelled.
 */
export function choiceDialog(request: SelectionRequest): Promise<string[] | undefined> {
  const single = request.min === 1 && request.max === 1;
  const error = el('div', { class: 'error', role: 'alert' });
  const cancel = el('button', { type: 'button' }, sharedText('dialog.cancel'));
  const go = el('button', { type: 'button', class: 'primary' }, sharedText('dialog.continue'));
  const valid = (count: number) => count >= request.min && count <= request.max;
  const picker = gameChoice({ label: request.prompt, max: Math.max(1, request.max), min: Math.min(request.min, 1),
    options: request.items.map(item => ({ id: item.id, label: item.label, ...item.detail && { meta: item.detail } })),
    value: single && request.items.length ? [request.items[0].id] : [],
    onChange: ids => { go.disabled = !valid(ids.length); error.textContent = ''; } });
  go.disabled = !valid(picker.values.length);
  const body = request.items.length ? [choiceField(request.prompt, picker, 'v2-selection'), error]
    : [el('p', {}, request.prompt), el('p', { class: 'muted' }, sharedText('widgets.select.nothing')), error];
  return new Promise(resolve => {
    let selected: string[] | undefined;
    const dialog = modal(request.title, { body, actions: [cancel, go], cancel, primary: go, onClose: () => resolve(selected),
      wide: request.items.length > 0 && picker.presentation === 'cards' });
    cancel.addEventListener('click', () => dialog.close());
    go.addEventListener('click', () => {
      const ids = picker.values;
      if (!valid(ids.length)) {
        error.textContent = sharedText('widgets.select.count', { count: countText(request.min, request.max) });
        return;
      }
      selected = ids;
      dialog.close();
    });
    if (request.items.length) picker.focus(); else cancel.focus();
  });
}

export interface DiceSelectionRequest { title: string; prompt: string;
  dice: readonly { index: number; sides: number; face: number; kept: boolean; source: string }[]; min: number; max: number }

/**
 * Themed dice picker (`selectDice`), laid out like the roll-modification dialog: each die is a toggle button showing its
 * size and face, a discarded die is marked, and picking a die beyond `max` drops the earlier pick when only one may be picked.
 * Resolves the picked die indexes in ascending order, or undefined when cancelled.
 */
export function diceSelectionDialog(request: DiceSelectionRequest): Promise<number[] | undefined> {
  const selected = new Set<number>();
  const error = el('div', { class: 'error', role: 'alert' });
  const cancel = el('button', { type: 'button' }, sharedText('dialog.cancel'));
  const go = el('button', { type: 'button', class: 'primary', disabled: true }, sharedText('dialog.apply'));
  const buttons = request.dice.map(die => {
    const button = el('button', { type: 'button', class: `roll-die${die.kept ? '' : ' discarded'}`, ariaPressed: 'false',
      ariaLabel: `${die.source}, die ${die.index + 1}: d${die.sides}, rolled ${die.face}${die.kept ? '' : ', discarded'}` },
    el('span', { class: 'roll-die-name' }, `d${die.sides}`), el('strong', {}, String(die.face)));
    button.dataset.index = String(die.index);
    button.addEventListener('click', () => {
      const had = selected.has(die.index);
      if (request.max === 1) selected.clear();
      if (had) selected.delete(die.index);
      else if (selected.size < request.max) selected.add(die.index);
      buttons.forEach(item => item.setAttribute('aria-pressed', String(selected.has(Number(item.dataset.index)))));
      go.disabled = selected.size < Math.max(1, request.min);
      error.textContent = '';
    });
    return button;
  });
  return new Promise(resolve => {
    let picked: number[] | undefined;
    const dialog = modal(request.title, { class: 'dh dh-rolldlg dh-sorcerer-dialog dh-option-rolldlg',
      body: [el('p', { class: 'muted' }, request.prompt), el('div', { class: 'dh-roll-options' }, el('div', { class: 'roll-dice' }, ...buttons)), error],
      actions: [cancel, go], cancel, primary: go, onClose: () => resolve(picked) });
    cancel.addEventListener('click', () => dialog.close());
    go.addEventListener('click', () => {
      if (selected.size < request.min || selected.size > request.max) {
        error.textContent = sharedPlural('widgets.selectDice.count', request.max, { count: countText(request.min, request.max) });
        return;
      }
      picked = [...selected].sort((a, b) => a - b);
      dialog.close();
    });
    (buttons[0] ?? cancel).focus();
  });
}

/**
 * The summon dialog for a `summonEntities` step: one whole-number input per entity pool ("<entity> - <pool> (N held)"),
 * the running total against the per-summon and group limits, and the problems. Resolves the entities per pool ID, or undefined
 * when cancelled.
 */
export function summonDialog(request: SummonRequest): Promise<Record<string, number> | undefined> {
  const error = el('div', { class: 'error', role: 'alert' });
  const status = el('p', { class: 'muted' });
  const inputs = new Map<string, StepperControl>();
  const rows = request.pools.map(pool => {
    const input = stepper({ value: 0, min: 0, max: pool.space, label: `${pool.label} - ${pool.name}`, onChange: () => refresh() });
    inputs.set(pool.id, input);
    return stepperField(`${pool.name} - ${pool.label} (${pool.held} held)`, input, 'dh-summon-row');
  });
  const cancel = el('button', { type: 'button' }, sharedText('dialog.cancel'));
  const go = el('button', { type: 'button', class: 'primary' }, sharedText('widgets.summon.go'));
  const chosen = () => Object.fromEntries(request.pools.map(pool => [pool.id, inputs.get(pool.id)!.value]));
  const refresh = () => {
    const additions = chosen();
    const sum = Object.values(additions).reduce((n, v) => n + v, 0);
    const problem = summonProblem(request, additions);
    status.textContent = sharedText('widgets.summon.status', { sum, perAction: request.perAction, held: request.held, total: request.total ?? Infinity });
    error.textContent = problem ?? '';
    go.disabled = sum === 0 || problem !== null;
  };
  return new Promise(resolve => {
    let selected: Record<string, number> | undefined;
    const dialog = modal(request.prompt, { class: 'dh dh-rolldlg dh-summon', body: [status, ...rows, error], actions: [cancel, go], cancel, primary: go,
      onClose: () => resolve(selected) });
    cancel.addEventListener('click', () => dialog.close());
    go.addEventListener('click', () => {
      const additions = chosen();
      const problem = summonProblem(request, additions);
      if (problem) { error.textContent = problem; return; }
      if (!Object.values(additions).some(n => n !== 0)) { error.textContent = sharedText('widgets.summon.none'); return; }
      selected = additions;
      dialog.close();
    });
    refresh();
  });
}

export interface AmountRequestView { title: string; prompt: string; min: number; max: number; submit?: string }

/** Themed whole-number dialog with the amount wording. Resolves the amount, or undefined when cancelled. */
export function amountDialog(request: AmountRequestView): Promise<number | undefined> {
  const amount = stepper({ value: request.min, min: request.min, max: request.max, label: request.prompt });
  const error = el('div', { class: 'error', role: 'alert' });
  const cancel = el('button', { type: 'button' }, sharedText('dialog.cancel'));
  const go = el('button', { type: 'button', class: 'primary', disabled: request.max < request.min }, request.submit ?? sharedText('dialog.continue'));
  return new Promise(resolve => {
    let selected: number | undefined;
    const dialog = modal(request.title, { body: [stepperField(request.prompt, amount), error], actions: [cancel, go], cancel, primary: go,
      onClose: () => resolve(selected) });
    cancel.addEventListener('click', () => dialog.close());
    go.addEventListener('click', () => {
      const n = amount.value;
      if (!Number.isInteger(n) || n < request.min || n > request.max) {
        error.textContent = sharedText('widgets.amount.range', { min: request.min, max: request.max });
        return;
      }
      selected = n;
      dialog.close();
    });
    amount.focus();
    amount.input.select();
  });
}
