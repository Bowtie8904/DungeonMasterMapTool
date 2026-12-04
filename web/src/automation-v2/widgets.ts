// Generic automation v2 widgets (backlog task D1). They render surface read models from surfaces.ts with the
// same structure, classes and wording as the v1 sheet controls, and never look at feature names or IDs.

import { el } from '../login';
import type { ActionView, CounterView, EffectCounterView, EntityView, ModeView, ResourceView, RollRuleView, SourceView, StateFieldView } from './surfaces';
import { summonProblem, type SummonRequest } from './runtime';
import { signed } from '../daggerheart/data';
import { literalText } from './required-texts';
import { sharedPlural, sharedText } from '../daggerheart/text-catalog';

/** Task TX4: the hover text of a resource the page cannot adjust. */
export const resourceReadOnly = (): string => sharedText('widgets.resourceReadOnly');

/** Remaining uses of a limited source or action, as "left/max per rest". */
export function usageCounter(view: CounterView): HTMLElement {
  return el('span', { class: 'muted usage-counter', style: 'font-size:11.5px' }, view.text);
}

/** Sets a resource by hand to the entered value; resolves once the change settled (applied or not). */
export type ResourceAdjust = (resource: ResourceView, value: number) => Promise<void>;

/**
 * A declared source resource with its current value. With `adjust` the player can set it by hand, like a v1 resource input;
 * otherwise it is read-only.
 */
export function resourceField(view: ResourceView, adjust?: ResourceAdjust): HTMLElement {
  return el('label', { class: 'muted', style: 'font-size:12px;display:flex;gap:4px;align-items:center' }, view.label, resourceInput(view, adjust));
}

/**
 * Grouped resources (`resource.group`), shaped like v1's `resourceGroupControls`: one circular slot per resource (its label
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
 * first member is, as `resourceGroupField` (`wrapGroup` frames it, as v1's card row "group [circles]").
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

/** v1's card row of a resource group: the group name and its circles. */
const groupRow = (group: string, widget: HTMLElement) => el('div', { class: 'row' }, group, widget);

function resourceInput(view: ResourceView, adjust?: ResourceAdjust): HTMLInputElement {
  // A displayed value (the step's `display`) is a read-only presentation of the stored one.
  if (view.shown !== undefined) adjust = undefined;
  const input = el('input', { type: 'number', min: '0', step: '1', value: String(view.shown ?? view.value), ariaLabel: view.label,
    ...!adjust && { readOnly: true, title: resourceReadOnly() } });
  // Like the v1 input, the maximum is the room the resource's group leaves it.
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

/** Read-only active mode of a source's mode group (task F2): the group name and the active mode's name. */
export function modeField(view: ModeView): HTMLElement {
  const group = view.group.replace(/[-_]+/g, ' ');
  const label = group[0].toUpperCase() + group.slice(1);
  return el('span', { class: 'muted mode-field', style: 'font-size:12px;display:flex;gap:4px;align-items:center' }, label,
    el('output', { ariaLabel: label }, view.label));
}

/** Task J0: a read-only entity the source holds, beside its modes: its name and its stats ("hp 3, stress 1"). */
export function entityField(view: EntityView): HTMLElement {
  const stats = Object.entries(view.stats).map(([key, value]) => `${key} ${value}`).join(', ');
  return el('span', { class: 'muted entity-field', style: 'font-size:12px;display:flex;gap:4px;align-items:center' }, view.name,
    el('output', { ariaLabel: view.name }, stats));
}

/**
 * An editable number state (task N2), shaped like v1's card number fields: the label and a whole-number input. A blank
 * value clears an optional state; anything else that is not a whole number shows an error and changes nothing.
 * `edit` commits the change and returns an error message when it failed.
 */
export function stateField(view: StateFieldView, edit: (view: StateFieldView, value: number | string | undefined) => Promise<string | undefined>): HTMLElement[] {
  // Task I3: a set-once field that holds a value shows it read-only, as v1's "Element: Fire" line.
  if (view.once && view.value !== undefined) return [el('p', { class: 'muted state-field' }, sharedText('widgets.stateField.once', { label: view.label, value: view.value }))];
  if (view.options) {
    // Task I3: a choice field (an enum state), shaped like v1's element select: a blank prompt, then the values.
    const select = el('select', { class: 'state-field-input', ariaLabel: view.label },
      el('option', { value: '' }, sharedText('widgets.stateField.choose', { label: view.label.toLowerCase() })), ...view.options.map(option => el('option', { value: option }, option)));
    select.value = typeof view.value === 'string' ? view.value : '';
    const error = el('span', { class: 'error', role: 'alert' });
    select.addEventListener('change', async () => {
      // The blank prompt changes nothing, as v1's select.
      if (!select.value) return;
      error.textContent = '';
      error.textContent = await edit(view, select.value) ?? '';
    });
    return [el('label', { class: 'row state-field' }, view.label, select), error];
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

/** Sheet action button. It is disabled with the blocker as tooltip, and while its run is in progress. */
export function actionButton(view: ActionView, run: (view: ActionView) => Promise<void>): HTMLButtonElement {
  const button = el('button', { type: 'button', class: 'small primary', disabled: !!view.blocker, title: view.title ?? '' }, view.text);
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
 * Fills `row` (by default a new `div.row.actions`) with one v2 source: resources, free actions, limited-action
 * groups and trailing counters, in v1 order. Returns null when the source has nothing to show on the sheet.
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
    ...layout.loose.map(action => actionButton(action, run)));
  for (const group of layout.groups)
    row.append(el('span', { class: 'row actions', ariaLabel: sharedText('widgets.limitedActionsAria', { label }) },
      ...group.actions.map(action => actionButton(action, run)), usageCounter(group.counter)));
  row.append(...layout.trailing.map(usageCounter));
  // Editable state fields follow the actions, where v1 places its card number fields (task N2).
  for (const field of fields) row.append(...stateField(field, editState!));
  return row;
}

/** Roll-dialog option row text after the bold name: " - text (+value) +1d6 (cost)". */
export function optionRowText(view: RollRuleView): string {
  // An option text of its own (not the rule's label repeated, which is what a rule without its own wording sets since task TX3a)
  // may already name the value and dice; then they are not repeated after it.
  const own = view.rule.texts?.option;
  const custom = own !== undefined && own !== '{label}' && own !== literalText(view.rule.label ?? '');
  return ` - ${view.text}${view.value && !(custom && !view.amount?.bonusSuffix && view.text.includes(signed(view.value)))
    ? ` (${signed(view.value)}${view.amount?.bonusSuffix ?? ''})` : ''}${view.dice.filter(dice =>
    !(custom && view.text.includes(dice.replace(/^[+-]1?/, '')))).map(dice => ` ${dice}`).join('')}`
    + `${view.costText ? ` (${view.costText}${view.amount?.costSuffix ?? ''})` : ''}`;
}

/** Roll-dialog option row with a checkbox; returns the row and its input. */
export function rollOptionRow(view: RollRuleView, onChange?: (checked: boolean, controlChanged: boolean) => void):
  { row: HTMLElement; input: HTMLInputElement; amount?: HTMLInputElement; choices: Map<string, HTMLSelectElement> } {
  const input = el('input', { type: 'checkbox', checked: view.checked, disabled: view.disabled });
  input.addEventListener('change', () => onChange?.(input.checked, false));
  const choice = el('label', { class: 'dh-roll-option' }, input,
    el('span', {}, el('b', {}, view.name), optionRowText(view),
      ...(view.detail ? [el('small', { class: 'muted' }, view.detail)] : []),
      ...(view.blocker ? [el('small', { class: 'error' }, view.blocker)] : [])));
  const amount = view.amount && el('input', { type: 'number', step: '1', min: String(view.amount.min), max: String(view.amount.max),
    value: String(view.amount.value), ariaLabel: view.amount.label });
  amount?.addEventListener('input', () => onChange?.(input.checked, true));
  const choices = new Map<string, HTMLSelectElement>();
  const controls = (view.choices ?? []).map(control => {
    const select = el('select', { ariaLabel: control.ariaLabel },
      ...control.options.map(option => el('option', { value: option.id },
        `${option.label}${option.detail === undefined ? '' : ` (${signed(option.detail)})`}`)));
    select.value = control.value;
    select.addEventListener('change', () => onChange?.(input.checked, true));
    choices.set(control.binding, select);
    return el('label', { class: 'dh-roll-option-control' }, el('span', {}, control.label), select);
  });
  return { row: el('div', { class: 'dh-roll-option-row' }, choice,
    ...amount ? [el('label', { class: 'dh-roll-option-control' }, el('span', {}, view.amount!.label), amount)] : [], ...controls), input,
    choices, ...amount && { amount } };
}

const SECTION_CLASS: Record<RollRuleView['section'], string> = { result: 'small primary', feature: 'small', other: 'small related' };

/** After-roll trigger button, styled by its presentation section. */
export function rollTriggerButton(view: RollRuleView, run: (view: RollRuleView) => Promise<void>): HTMLButtonElement {
  const button = el('button', { type: 'button', class: SECTION_CLASS[view.section], disabled: !!view.blocker, title: view.title ?? '' }, view.button);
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

export interface SelectionItem { id: string; label: string; detail?: string }
export interface SelectionRequest { title: string; prompt: string; items: readonly SelectionItem[]; min: number; max: number }

function countText(min: number, max: number): string {
  return min === max ? sharedText('widgets.count.exactly', { min }) : max >= 2147483647 ? sharedText('widgets.count.atLeast', { min })
    : sharedText('widgets.count.range', { min, max });
}

function modal(title: string, ...children: Array<Node | string>): HTMLDialogElement {
  const dialog = el('dialog', { class: 'dh dh-rolldlg', ariaLabel: title }, el('h4', {}, title), ...children);
  document.body.append(dialog);
  return dialog;
}

/**
 * Themed selection dialog for choices, targets and entities. Single answers use radio buttons, others checkboxes.
 * Resolves the selected IDs, or undefined when cancelled.
 */
export function selectionDialog(request: SelectionRequest): Promise<string[] | undefined> {
  const previous = document.activeElement;
  const single = request.min === 1 && request.max === 1;
  const name = `v2-select-${Math.random().toString(36).slice(2)}`;
  const inputs = request.items.map(item => ({ item, input: el('input', { type: single ? 'radio' : 'checkbox', name, value: item.id }) }));
  const list = el('fieldset', { class: 'v2-selection' }, el('legend', {}, request.prompt),
    ...inputs.map(({ item, input }) => el('label', { class: 'dh-roll-option' }, input,
      el('span', {}, item.label, ...(item.detail ? [el('small', { class: 'muted' }, item.detail)] : [])))));
  if (!inputs.length) list.append(el('p', { class: 'muted' }, sharedText('widgets.select.nothing')));
  if (single && inputs.length) inputs[0].input.checked = true;
  const error = el('div', { class: 'error', role: 'alert' });
  const cancel = el('button', { type: 'button' }, sharedText('dialog.cancel'));
  const go = el('button', { type: 'button', class: 'primary', disabled: inputs.length < request.min }, sharedText('dialog.continue'));
  const dialog = modal(request.title, list, error, el('div', { class: 'acts' }, cancel, go));
  return new Promise(resolve => {
    let selected: string[] | undefined;
    cancel.addEventListener('click', () => dialog.close());
    go.addEventListener('click', () => {
      const ids = inputs.filter(({ input }) => input.checked).map(({ item }) => item.id);
      if (ids.length < request.min || ids.length > request.max) {
        error.textContent = sharedText('widgets.select.count', { count: countText(request.min, request.max) });
        return;
      }
      selected = ids;
      dialog.close();
    });
    dialog.addEventListener('close', () => {
      dialog.remove();
      if (previous instanceof HTMLElement && previous.isConnected) previous.focus();
      resolve(selected);
    }, { once: true });
    dialog.showModal();
    (inputs[0]?.input ?? cancel).focus();
  });
}

export interface DiceSelectionRequest { title: string; prompt: string;
  dice: readonly { index: number; sides: number; face: number; kept: boolean; source: string }[]; min: number; max: number }

/**
 * Themed dice picker (task I4b, `selectDice`), laid out like v1's roll-modification dialog: each die is a toggle button showing its
 * size and face, a discarded die is marked, and picking a die beyond `max` drops the earlier pick when only one may be picked.
 * Resolves the picked die indexes in ascending order, or undefined when cancelled.
 */
export function diceSelectionDialog(request: DiceSelectionRequest): Promise<number[] | undefined> {
  const previous = document.activeElement;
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
  const dialog = modal(request.title, el('p', { class: 'muted' }, request.prompt), el('div', { class: 'dh-roll-options' },
    el('div', { class: 'roll-dice' }, ...buttons)), error, el('div', { class: 'acts' }, cancel, go));
  dialog.classList.add('dh-sorcerer-dialog', 'dh-option-rolldlg');
  return new Promise(resolve => {
    let picked: number[] | undefined;
    cancel.addEventListener('click', () => dialog.close());
    go.addEventListener('click', () => {
      if (selected.size < request.min || selected.size > request.max) {
        error.textContent = sharedPlural('widgets.selectDice.count', request.max, { count: countText(request.min, request.max) });
        return;
      }
      picked = [...selected].sort((a, b) => a - b);
      dialog.close();
    });
    dialog.addEventListener('close', () => {
      dialog.remove();
      if (previous instanceof HTMLElement && previous.isConnected) previous.focus();
      resolve(picked);
    }, { once: true });
    dialog.showModal();
    (buttons[0] ?? cancel).focus();
  });
}

/**
 * Task J0: v1's summon dialog for a `summonEntities` step: one whole-number input per entity pool ("<entity> - <pool> (N held)"),
 * the running total against the per-summon and group limits, and v1's problems. Resolves the entities per pool ID, or undefined
 * when cancelled.
 */
export function summonDialog(request: SummonRequest): Promise<Record<string, number> | undefined> {
  const previous = document.activeElement;
  const dialog = el('dialog', { class: 'dh dh-rolldlg dh-summon', ariaLabel: request.prompt });
  const error = el('div', { class: 'error', role: 'alert' });
  const status = el('p', { class: 'muted' });
  const inputs = new Map<string, HTMLInputElement>();
  const rows = request.pools.map(pool => {
    const input = el('input', { type: 'number', min: '0', max: String(pool.space), step: '1', value: '0', ariaLabel: `${pool.label} - ${pool.name}` });
    inputs.set(pool.id, input as HTMLInputElement);
    return el('label', { class: 'dh-summon-row' }, el('span', {}, `${pool.name} - ${pool.label} (${pool.held} held)`), input);
  });
  const cancel = el('button', { type: 'button' }, sharedText('dialog.cancel'));
  const go = el('button', { type: 'button', class: 'primary' }, sharedText('widgets.summon.go'));
  const chosen = () => Object.fromEntries(request.pools.map(pool => [pool.id, inputs.get(pool.id)!.valueAsNumber || 0]));
  const refresh = () => {
    const additions = chosen();
    const sum = Object.values(additions).reduce((n, v) => n + v, 0);
    const problem = summonProblem(request, additions);
    status.textContent = sharedText('widgets.summon.status', { sum, perAction: request.perAction, held: request.held, total: request.total ?? Infinity });
    error.textContent = problem ?? '';
    go.disabled = sum === 0 || problem !== null;
  };
  for (const input of inputs.values()) input.addEventListener('input', refresh);
  dialog.append(el('h4', {}, request.prompt), status, ...rows, error, el('div', { class: 'acts' }, cancel, go));
  document.body.append(dialog);
  return new Promise(resolve => {
    let selected: Record<string, number> | undefined;
    cancel.addEventListener('click', () => dialog.close());
    go.addEventListener('click', () => {
      const additions = chosen();
      const problem = summonProblem(request, additions);
      if (problem) { error.textContent = problem; return; }
      if (!Object.values(additions).some(n => n !== 0)) { error.textContent = sharedText('widgets.summon.none'); return; }
      selected = additions;
      dialog.close();
    });
    dialog.addEventListener('close', () => {
      dialog.remove();
      if (previous instanceof HTMLElement && previous.isConnected) previous.focus();
      resolve(selected);
    }, { once: true });
    dialog.showModal();
    refresh();
  });
}

export interface AmountRequestView { title: string; prompt: string; min: number; max: number; submit?: string }

/** Themed whole-number dialog with the v1 amount wording. Resolves the amount, or undefined when cancelled. */
export function amountDialog(request: AmountRequestView): Promise<number | undefined> {
  const previous = document.activeElement;
  const input = el('input', { type: 'number', min: String(request.min), max: String(request.max), step: '1',
    value: String(request.min), ariaLabel: request.prompt });
  const error = el('div', { class: 'error', role: 'alert' });
  const cancel = el('button', { type: 'button' }, sharedText('dialog.cancel'));
  const go = el('button', { type: 'button', class: 'primary', disabled: request.max < request.min }, request.submit ?? sharedText('dialog.continue'));
  const dialog = modal(request.title, el('label', {}, request.prompt, input), error, el('div', { class: 'acts' }, cancel, go));
  return new Promise(resolve => {
    let selected: number | undefined;
    cancel.addEventListener('click', () => dialog.close());
    go.addEventListener('click', () => {
      const n = input.valueAsNumber;
      if (!Number.isInteger(n) || n < request.min || n > request.max) {
        error.textContent = sharedText('widgets.amount.range', { min: request.min, max: request.max });
        return;
      }
      selected = n;
      dialog.close();
    });
    dialog.addEventListener('close', () => {
      dialog.remove();
      if (previous instanceof HTMLElement && previous.isConnected) previous.focus();
      resolve(selected);
    }, { once: true });
    dialog.showModal();
    input.focus();
    input.select();
  });
}
