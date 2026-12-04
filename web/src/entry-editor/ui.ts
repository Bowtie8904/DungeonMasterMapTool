// Task CE4: small DOM helpers of the entry editor screens (buttons, labelled rows, in-app dialogs). No framework: plain elements
// built with `el`, every control a real button, input or select so it is reachable by keyboard.

import { isKey } from '../chat';
import { el } from '../login';

export { el };

export function button(text: string, onClick: () => unknown, props: { class?: string; ariaLabel?: string; title?: string; disabled?: boolean } = {}): HTMLButtonElement {
  const item = el('button', { type: 'button', ...props.class && { class: props.class }, ...props.title && { title: props.title } }, text);
  if (props.ariaLabel) item.setAttribute('aria-label', props.ariaLabel);
  if (props.disabled) item.disabled = true;
  item.addEventListener('click', () => { void onClick(); });
  return item;
}

/**
 * An arrow key, also in JavaFX's WebView, which leaves `KeyboardEvent.key` empty (the key codes, as `isKey` in chat.ts does for
 * Enter and Escape).
 */
export function isArrow(event: KeyboardEvent, key: 'ArrowLeft' | 'ArrowRight'): boolean {
  return event.key === key || !event.key && event.keyCode === (key === 'ArrowLeft' ? 37 : 39);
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

/** An in-app question (never the browser's own confirm): resolves with the chosen answer, false when closed. */
export function ask(title: string, text: string, yes: string, no: string): Promise<boolean> {
  return new Promise(resolve => {
    const previous = document.activeElement;
    const dialog = el('dialog', { class: 'app-message-dialog ee-dialog' });
    dialog.setAttribute('aria-label', title);
    let answer = false;
    const accept = button(yes, () => { answer = true; dialog.close(); }, { class: 'primary' });
    const decline = button(no, () => dialog.close());
    dialog.append(el('h3', {}, title), el('p', {}, text), el('div', { class: 'acts' }, decline, accept));
    dialog.addEventListener('keydown', event => { if (isKey(event as KeyboardEvent, 'Escape')) dialog.close(); });
    dialog.addEventListener('close', () => {
      dialog.remove();
      if (previous instanceof HTMLElement && previous.isConnected) previous.focus();
      resolve(answer);
    }, { once: true });
    document.body.append(dialog);
    dialog.showModal();
    decline.focus();
  });
}
