// Small DOM helpers of the entry editor screens (labelled rows, selects, focus keys). No framework: plain elements
// built with `el`, every control a real button, input or select so it is reachable by keyboard.

import { isKey } from '../keys';
import { el } from '../core/dom';

/**
 * An arrow key, also in JavaFX's WebView, which leaves `KeyboardEvent.key` empty (the key codes, as `isKey` in chat.ts does for
 * Enter and Escape).
 */
export function isArrow(event: KeyboardEvent, key: 'ArrowLeft' | 'ArrowRight'): boolean {
  return isKey(event, key);
}

/** A labelled field row: the label, the control and a help line. */
export function row(label: string, control: HTMLElement, help?: string, extra: { class?: string } = {}): HTMLElement {
  const box = el('div', { class: `ee-field${extra.class ? ` ${extra.class}` : ''}` });
  const name = el('span', { class: 'ee-field-name' }, label);
  box.append(name, control);
  if (help) box.append(el('small', { class: 'ee-help' }, help));
  return box;
}

/** Marks a control with the key that restores focus to it after the screen is drawn again. */
export function focusKey<T extends HTMLElement>(control: T, key: string): T {
  control.dataset.focus = key;
  return control;
}

export function select(options: ReadonlyArray<{ value: string; label: string; disabled?: boolean; title?: string }>, value: string, ariaLabel: string): HTMLSelectElement {
  const item = el('select', {});
  item.setAttribute('aria-label', ariaLabel);
  for (const option of options) {
    const node = el('option', { value: option.value }, option.label);
    if (option.disabled) node.disabled = true;
    if (option.title) node.title = option.title;
    item.append(node);
  }
  item.value = value;
  return item;
}
