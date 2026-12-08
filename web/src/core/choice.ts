// One picker for "choose one or several of these options". It shows segmented buttons, a card grid, a native select or a
// list of portrait rows (characters and other entities), depending on the options' shape (`choicePresentation`), and works
// alone in a dialog body or inline in a larger dialog.
import { isAnyKey, isKey } from '../keys';
import { el } from './dom';

/** An option of a {@link choice} picker. */
export interface ChoiceOption {
  id: string;
  label: string;
  /** Longer text shown on the option's card; any option with one makes the picker a card grid. */
  description?: string | Node;
  /** A short stat line shown under the label on the option's card. */
  meta?: string;
  /** Why the option cannot be chosen now: the option stays listed, greyed, with this reason as its tooltip. */
  disabled?: string;
  /** The ID of the group (`ChoiceConfig.groups`) the option belongs to. */
  group?: string;
  /** Further text the search box matches, beside the label, meta line and description. */
  keywords?: string;
  /** The round portrait of a character or entity; any option with one makes the picker a list of portrait rows. */
  portrait?: ChoicePortrait;
  /** A short muted marker after the label of a portrait row ("(you)"). */
  marker?: string;
}

/**
 * The portrait of a portrait row: the image, else a circle in `color` (a CSS colour, the owning player's) with the label's
 * initial or `icon`. A portrait row shows the identity only, never a stat of the character.
 */
export interface ChoicePortrait {
  image?: string;
  color?: string;
  /** Builds an icon shown instead of the initial when there is no image (an entity that is no character). */
  icon?: () => Node;
}

/** A group of options, offered as a filter above a searchable card grid. */
export interface ChoiceGroup { id: string; label: string }

export type ChoicePresentation = 'segmented' | 'cards' | 'select' | 'portraits';

export interface ChoiceConfig {
  /** The picker's accessible name. */
  label: string;
  options: readonly ChoiceOption[];
  /** The IDs chosen at the start. */
  value?: readonly string[];
  /** How many options may be chosen; default 1. */
  max?: number;
  /**
   * How many options must stay chosen: with 0 a click on the only chosen option of a single picker clears it. Default 1 for a
   * single picker, else 0.
   */
  min?: number;
  /** Runs with the chosen IDs (in option order) after the player changed them; setting `value` or `values` does not run it. */
  onChange?: (value: string[]) => void;
  /** The groups of the options, offered as a filter when the card grid has a search box. */
  groups?: readonly ChoiceGroup[];
  /** The text of a native select's blank first entry, which chooses nothing; no blank entry when unset. */
  placeholder?: string;
  /** The counter of a multi-select card grid ("2 of 3"); no counter when unset. */
  counter?: (count: number, max: number) => string;
  /** The presentation; picked from the options when unset. */
  presentation?: ChoicePresentation;
  /** For a single choice without `presentation`: segmented buttons for at most this many options, else a select. */
  toggleMax?: number;
  /** Whether a card grid or portrait list has a search box; by default when it lists more than {@link SEARCH_FROM} - 1 options. */
  search?: boolean;
  /** The search box's placeholder and accessible name. */
  searchLabel?: string;
  /** Shown when the search and group filter leave no option. */
  noMatch?: string;
  /** Class of the picker element, beside the shared `choice` class. */
  class?: string;
}

/** The most options segmented buttons show when several may be chosen. */
export const SEGMENTED_MAX = 6;
/** The most options segmented buttons show when one is chosen; a longer plain list is a native select. */
export const SINGLE_SEGMENTED_MAX = 2;
/** The longest label segmented buttons show. */
export const SEGMENT_LABEL_MAX = 20;
/** The number of options from which a card grid gets a search box. */
export const SEARCH_FROM = 9;
/** UI chrome of the picker: the search box and the group filter. */
const SEARCH_LABEL = 'Search';
const ALL_GROUPS = 'All';
const NO_MATCH = 'Nothing matches the search.';

/**
 * How a picker shows these options: portrait rows when any option has a portrait; a native select for more than
 * {@link SINGLE_SEGMENTED_MAX} plain labels of which one is chosen; segmented buttons for fewer short plain labels, or for at most
 * {@link SEGMENTED_MAX} short plain labels of which several are chosen; else a card grid (any option with a description or meta
 * line, long labels, or a longer list of which several are chosen).
 */
export function choicePresentation(options: readonly ChoiceOption[], max = 1): ChoicePresentation {
  if (options.some(option => option.portrait)) return 'portraits';
  const plain = options.every(option => option.description === undefined && option.meta === undefined);
  const short = options.every(option => option.label.length <= SEGMENT_LABEL_MAX);
  if (plain && max === 1 && options.length > SINGLE_SEGMENTED_MAX) return 'select';
  if (plain && options.length <= SEGMENTED_MAX && short) return 'segmented';
  return 'cards';
}

/** A picker made by {@link choice}. */
export interface ChoiceControl {
  readonly element: HTMLElement;
  readonly presentation: ChoicePresentation;
  /** The chosen IDs in option order. Setting them chooses those that are options, without running `onChange`. */
  values: string[];
  /** The first chosen ID, or ''; setting it chooses that one option ('' chooses none), like a select's value. */
  value: string;
  /** Whether the whole picker is disabled (while its dialog is busy). */
  disabled: boolean;
  /** Replaces the options; keeps the chosen IDs that are still options unless `value` is given. */
  setOptions(options: readonly ChoiceOption[], value?: readonly string[]): void;
  /** Focuses the chosen option, else the first one that can be chosen. */
  focus(): void;
}

interface Item { option: ChoiceOption; node: HTMLButtonElement; text: string }

/** A portrait circle: the image, else the label's initial on the portrait colour; hidden from assistive technology. */
export function choicePortrait(label: string, portrait?: ChoicePortrait): HTMLElement {
  const image = portrait?.image;
  const node = el('span', { class: 'choice-portrait', ariaHidden: 'true' },
    image ? el('img', { src: image, alt: '' }) : portrait?.icon?.() ?? label.trim().slice(0, 1).toUpperCase());
  if (portrait?.color) {
    node.style.setProperty('--choice-portrait-color', portrait.color);
    if (isLightColor(portrait.color)) node.classList.add('light');
  }
  return node;
}

/** Whether a `#rgb` or `#rrggbb` colour is light enough that white text on it is hard to read. */
export function isLightColor(color: string): boolean {
  const hex = /^#([0-9a-f]{3}|[0-9a-f]{6})$/i.exec(color.trim())?.[1];
  if (!hex) return false;
  const full = hex.length === 3 ? [...hex].map(c => c + c).join('') : hex;
  const [r, g, b] = [0, 2, 4].map(i => parseInt(full.slice(i, i + 2), 16) / 255);
  return 0.2126 * r + 0.7152 * g + 0.0722 * b > 0.6;
}

/** Whether the presentation lists its options as cards or rows with radio or checkbox roles, a search box and a counter. */
const listed = (presentation: ChoicePresentation) => presentation === 'cards' || presentation === 'portraits';

/** The searchable text of an option, in lower case. */
function searchText(option: ChoiceOption): string {
  const description = option.description === undefined ? '' : typeof option.description === 'string' ? option.description
    : option.description.textContent ?? '';
  return [option.label, option.meta ?? '', description, option.keywords ?? ''].join(' ').toLowerCase();
}

/** A labelled picker inside a dialog: the caption above the picker (a `div`, because a label would click its first button). */
export function choiceField(caption: string | Node, control: ChoiceControl, cls = ''): HTMLElement {
  return el('div', { class: `choice-field${cls ? ` ${cls}` : ''}` }, el('span', { class: 'choice-caption' }, caption), control.element);
}

/**
 * Builds a picker. Segmented buttons carry `aria-pressed`. A single-choice card grid or portrait list is a radio group (one Tab
 * stop; arrow keys, Home and End move and choose), a multi-choice one a group of checkboxes with an optional counter. A
 * multi-choice picker that holds `max` options refuses more until one is cleared.
 */
export function choice(config: ChoiceConfig): ChoiceControl {
  const max = Math.max(1, config.max ?? 1);
  const min = config.min ?? (max === 1 ? 1 : 0);
  const single = max === 1;
  let options: ChoiceOption[] = [...config.options];
  const known = (ids: readonly string[]) => options.filter(option => ids.includes(option.id)).map(option => option.id).slice(0, max);
  let chosen = known(config.value ?? []);
  let disabled = false;
  let presentation: ChoicePresentation = 'segmented';
  let query = '';
  let group = '';
  let items: Item[] = [];
  let select: HTMLSelectElement | undefined;
  let counter: HTMLElement | undefined;
  let none: HTMLElement | undefined;
  let tools: HTMLElement[] = [];
  const element = el('div', { class: `choice${config.class ? ` ${config.class}` : ''}` });

  const visible = (item: Item) => (!group || item.option.group === group)
    && query.split(/\s+/).filter(Boolean).every(term => item.text.includes(term));
  const blocked = (item: Item) => !chosen.includes(item.option.id)
    && (item.option.disabled !== undefined || !single && chosen.length >= max);

  const commit = (next: string[]) => {
    if (next.length === chosen.length && next.every((id, i) => id === chosen[i])) return;
    chosen = next;
    paint();
    config.onChange?.([...chosen]);
  };
  const pick = (option: ChoiceOption) => {
    if (disabled) return;
    const had = chosen.includes(option.id);
    if (!had && option.disabled !== undefined) return;
    if (single) commit(had ? min === 0 ? [] : chosen : [option.id]);
    else if (had) commit(chosen.filter(id => id !== option.id));
    else if (chosen.length < max) commit(known([...chosen, option.id]));
  };

  function paint(): void {
    if (select) {
      select.value = chosen[0] ?? '';
      select.disabled = disabled;
    }
    const cards = listed(presentation);
    const shown = items.filter(visible);
    // The single-choice grid is reached with one Tab stop: the chosen card, else the first that can be chosen.
    const stop = single && cards ? shown.find(item => chosen.includes(item.option.id)) ?? shown.find(item => !blocked(item)) ?? shown[0] : undefined;
    for (const item of items) {
      const on = chosen.includes(item.option.id);
      if (cards) item.node.setAttribute('aria-checked', String(on));
      else item.node.setAttribute('aria-pressed', String(on));
      item.node.classList.toggle('on', on);
      if (blocked(item)) item.node.setAttribute('aria-disabled', 'true');
      else item.node.removeAttribute('aria-disabled');
      item.node.title = item.option.disabled ?? '';
      item.node.disabled = disabled;
      item.node.hidden = !shown.includes(item);
      if (stop) item.node.tabIndex = item === stop ? 0 : -1;
    }
    if (none) none.hidden = !items.length || shown.length > 0;
    if (counter) counter.textContent = config.counter!(chosen.length, max);
    for (const tool of tools) (tool as HTMLInputElement).disabled = disabled;
  }

  /** Arrow keys, Home and End move between the shown options; in a single-choice card grid they also choose. */
  const onKey = (event: KeyboardEvent) => {
    if (!isAnyKey(event, 'ArrowLeft', 'ArrowRight', 'ArrowUp', 'ArrowDown', 'Home', 'End')) return;
    const shown = items.filter(item => !item.node.hidden);
    if (!shown.length) return;
    const at = shown.findIndex(item => item.node === event.target);
    const index = isKey(event, 'Home') ? 0 : isKey(event, 'End') ? shown.length - 1
      : (Math.max(at, 0) + (isAnyKey(event, 'ArrowLeft', 'ArrowUp') ? shown.length - 1 : 1)) % shown.length;
    event.preventDefault();
    const target = shown[index];
    target.node.focus();
    if (single && listed(presentation) && !blocked(target)) pick(target.option);
  };

  const card = (option: ChoiceOption): HTMLButtonElement => {
    const node = el('button', { type: 'button', class: 'choice-card' }, el('b', {}, option.label),
      ...option.meta !== undefined ? [el('span', { class: 'choice-meta' }, option.meta)] : [],
      ...option.description === undefined ? [] : [typeof option.description === 'string'
        ? el('span', { class: 'choice-desc' }, option.description) : el('div', { class: 'choice-desc' }, option.description)]);
    node.setAttribute('role', single ? 'radio' : 'checkbox');
    return node;
  };

  /** A portrait row: the portrait, the name, the optional marker and the check shown while it is chosen. */
  const person = (option: ChoiceOption): HTMLButtonElement => {
    const node = el('button', { type: 'button', class: 'choice-card choice-person' }, choicePortrait(option.label, option.portrait), el('b', {}, option.label),
      ...option.marker !== undefined ? [el('span', { class: 'choice-marker muted' }, option.marker)] : [],
      el('span', { class: 'choice-check', ariaHidden: 'true' }));
    node.setAttribute('role', single ? 'radio' : 'checkbox');
    return node;
  };

  function build(): void {
    presentation = config.presentation ?? (config.toggleMax !== undefined && single
      ? options.length <= config.toggleMax ? 'segmented' : 'select' : choicePresentation(options, max));
    if (presentation === 'select' && !single) presentation = 'cards';
    items = [];
    tools = [];
    select = counter = none = undefined;
    if (presentation === 'select') {
      const list = el('select', {},
        ...config.placeholder !== undefined ? [el('option', { value: '' }, config.placeholder)] : [],
        ...options.map(option => el('option', { value: option.id, disabled: option.disabled !== undefined,
          ...option.disabled !== undefined && { title: option.disabled } }, option.label)));
      list.setAttribute('aria-label', config.label);
      list.addEventListener('change', () => commit(list.value ? [list.value] : []));
      select = list;
      element.replaceChildren(list);
    } else {
      const cards = listed(presentation);
      items = options.map(option => {
        const node = presentation === 'portraits' ? person(option) : cards ? card(option) : el('button', { type: 'button' }, option.label);
        node.addEventListener('click', () => pick(option));
        return { option, node, text: searchText(option) };
      });
      const box = el('div', { class: presentation === 'portraits' ? 'choice-people' : cards ? 'choice-cards' : 'choice-seg' }, ...items.map(item => item.node));
      box.setAttribute('role', cards && single ? 'radiogroup' : 'group');
      box.setAttribute('aria-label', config.label);
      box.addEventListener('keydown', onKey);
      const parts: HTMLElement[] = [];
      if (cards && (config.search ?? options.length >= SEARCH_FROM)) parts.push(filters());
      parts.push(box);
      if (cards) {
        none = el('p', { class: 'muted choice-none', hidden: true, role: 'status' }, config.noMatch ?? NO_MATCH);
        parts.push(none);
      }
      if (cards && !single && config.counter) {
        counter = el('p', { class: 'muted choice-counter', ariaLive: 'polite' });
        parts.push(counter);
      }
      element.replaceChildren(...parts);
    }
    paint();
  }

  /** The search box and, with groups, the group filter above a card grid or portrait list. */
  function filters(): HTMLElement {
    const label = config.searchLabel ?? SEARCH_LABEL;
    const search = el('input', { type: 'search', placeholder: label, value: query });
    search.setAttribute('aria-label', label);
    search.addEventListener('input', () => { query = search.value.trim().toLowerCase(); paint(); });
    tools.push(search);
    const row = el('div', { class: 'choice-tools' }, search);
    const groups = config.groups?.filter(item => options.some(option => option.group === item.id)) ?? [];
    if (groups.length > 1) {
      const buttons = [{ id: '', label: ALL_GROUPS }, ...groups].map(item => {
        const button = el('button', { type: 'button' }, item.label);
        button.setAttribute('aria-pressed', String(group === item.id));
        button.addEventListener('click', () => {
          group = item.id;
          buttons.forEach((other, i) => other.setAttribute('aria-pressed', String(i === 0 ? !group : groups[i - 1].id === group)));
          paint();
        });
        tools.push(button);
        return button;
      });
      const filter = el('div', { class: 'choice-seg choice-groups' }, ...buttons);
      filter.setAttribute('role', 'group');
      filter.setAttribute('aria-label', config.label);
      row.append(filter);
    }
    return row;
  }

  build();
  return {
    element,
    get presentation() { return presentation; },
    get values() { return [...chosen]; },
    set values(ids: string[]) { chosen = known(ids); paint(); },
    get value() { return chosen[0] ?? ''; },
    set value(id: string) { chosen = id ? known([id]) : []; paint(); },
    get disabled() { return disabled; },
    set disabled(value: boolean) { disabled = value; paint(); },
    setOptions(next, value) {
      options = [...next];
      chosen = known(value ?? chosen);
      build();
    },
    focus() {
      if (select) { select.focus(); return; }
      const shown = items.filter(item => !item.node.hidden);
      (shown.find(item => chosen.includes(item.option.id)) ?? shown.find(item => !blocked(item)) ?? shown[0])?.node.focus();
    },
  };
}
