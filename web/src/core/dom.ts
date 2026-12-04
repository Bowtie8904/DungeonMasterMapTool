/** Creates an element with properties (`class` and `style` as text) and children. */
export function el<K extends keyof HTMLElementTagNameMap>(
  tag: K,
  props: Omit<Partial<HTMLElementTagNameMap[K]>, 'style'> & { class?: string; style?: string } = {} as never,
  ...children: Array<Node | string>
): HTMLElementTagNameMap[K] {
  const e = document.createElement(tag);
  const { class: cls, style, ...rest } = props as Record<string, unknown>;
  if (cls) e.className = String(cls);
  if (style) e.style.cssText = String(style);
  Object.assign(e, rest);
  for (const c of children) e.append(c);
  return e;
}

/** A `type="button"` button running `onClick` (its result ignored) when clicked. */
export function button(text: string, onClick: () => unknown,
  props: { class?: string; ariaLabel?: string; title?: string; disabled?: boolean } = {}): HTMLButtonElement {
  const item = el('button', { type: 'button', ...props.class && { class: props.class }, ...props.title && { title: props.title } }, text);
  if (props.ariaLabel) item.setAttribute('aria-label', props.ariaLabel);
  if (props.disabled) item.disabled = true;
  item.addEventListener('click', () => { void onClick(); });
  return item;
}

export interface DialogOptions {
  /** The heading text; no heading when unset (a form that brings its own). */
  title?: string;
  /** Content between the heading and the actions row. */
  body?: ReadonlyArray<Node | string>;
  /** Controls of the actions row, in order; no row without them. */
  actions?: readonly Node[];
  /** Class of the dialog element. */
  class: string;
  /** The dialog's accessible name; none when unset. */
  ariaLabel?: string;
  /** Heading element; default `h3`. */
  heading?: 'h3' | 'h4';
  /** Class of the actions row; default `acts`. */
  actionsClass?: string;
  /** The document the dialog opens in (a popout window's); default the main document. */
  owner?: Document;
  /** Returns focus to the element focused before the dialog opened, once it closed. */
  restoreFocus?: boolean;
  /** Runs once the dialog closed and was removed. */
  onClose?: () => void;
}

/**
 * Opens a modal `<dialog>` in the owner document's body: the heading, the body and the actions row. Closing it removes it,
 * restores focus if asked and runs `onClose`. Returns the open dialog, which the actions close.
 */
export function openDialog(options: DialogOptions): HTMLDialogElement {
  const owner = options.owner ?? document;
  const previous = owner.activeElement;
  const dialog = el('dialog', { class: options.class, ...options.ariaLabel !== undefined && { ariaLabel: options.ariaLabel } },
    ...options.title !== undefined ? [el(options.heading ?? 'h3', {}, options.title)] : [], ...options.body ?? []);
  if (options.actions) dialog.append(el('div', { class: options.actionsClass ?? 'acts' }, ...options.actions));
  dialog.addEventListener('close', () => {
    dialog.remove();
    if (options.restoreFocus && previous instanceof HTMLElement && previous.isConnected) previous.focus();
    options.onClose?.();
  }, { once: true });
  owner.body.append(dialog);
  dialog.showModal();
  return dialog;
}
