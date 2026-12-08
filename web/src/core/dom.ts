import { isKey } from '../keys';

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

/** A rotating ring showing that something loads (`.spinner` in base.css); `small` for inline use in text and buttons. */
export function spinner(small = false): HTMLElement {
  const ring = el('span', { class: small ? 'spinner small' : 'spinner' });
  ring.setAttribute('aria-hidden', 'true');
  return ring;
}

/**
 * A spinner with `text` in place of content that is still loading, announced politely. `delayed` shows it only after a short
 * wait (CSS), so a load that ends at once never flashes it; `centered` for a window or dialog body.
 */
export function loadingNote(text: string, options: { delayed?: boolean; centered?: boolean } = {}): HTMLElement {
  const note = el('p', { class: `loading-note${options.delayed ? ' delayed' : ''}${options.centered ? ' centered' : ''}`, role: 'status' },
    spinner(true), text);
  return note;
}

/**
 * Marks `control` busy until `work` settles: disabled, `aria-busy`, and a small spinner in place of its icon (`button.busy`).
 * Afterwards it is enabled again unless it was disabled before. Returns the result of `work`.
 */
export async function whileBusy<T>(control: HTMLButtonElement, work: () => Promise<T>): Promise<T> {
  const wasDisabled = control.disabled;
  const ring = spinner(true);
  control.disabled = true;
  control.classList.add('busy');
  control.setAttribute('aria-busy', 'true');
  control.prepend(ring);
  try {
    return await work();
  } finally {
    ring.remove();
    control.classList.remove('busy');
    control.removeAttribute('aria-busy');
    control.disabled = wasDisabled;
  }
}

/**
 * Enables a control, or disables it for a reason. The control keeps its label: the reason becomes its tooltip and its
 * accessible description, so the label never turns into the explanation. An enabled control shows `title`, its normal tooltip.
 */
export function setDisabledReason(control: HTMLButtonElement, reason: string | null | undefined, title = ''): void {
  control.disabled = !!reason;
  control.title = reason || title;
  if (reason) control.setAttribute('aria-description', reason);
  else control.removeAttribute('aria-description');
}

/** The label of the Cancel button of the app's generic dialogs (UI chrome; game dialogs use the shared `dialog.cancel` text). */
export const CANCEL_LABEL = 'Cancel';

/** A dialog's main action: a button, or a function returning the current one (for a dialog that redraws its buttons). */
export type DialogPrimary = HTMLButtonElement | (() => HTMLButtonElement | null | undefined);

export interface DialogOptions {
  /** The heading text; no heading when unset (a form that brings its own). Also the accessible name when `ariaLabel` is unset. */
  title?: string;
  /** Content between the heading and the actions row. */
  body?: ReadonlyArray<Node | string>;
  /** Controls of the actions row, in order (Cancel before the main action); no row without them. */
  actions?: readonly Node[];
  /** Class of the dialog element, beside the shared `modal` class. */
  class: string;
  /** A dialog whose main content is a card picker: the wide size (`wide` class), with two card columns while it has room. */
  wide?: boolean;
  /** The dialog's accessible name; the title when unset. Set it for a dialog without a title. */
  ariaLabel?: string;
  /** Heading element; default `h3`. */
  heading?: 'h3' | 'h4';
  /** Class of the actions row; default `acts`. */
  actionsClass?: string;
  /** The document the dialog opens in (a popout window's); default the main document. */
  owner?: Document;
  /** Returns focus to the element focused before the dialog opened, once it closed. */
  restoreFocus?: boolean;
  /**
   * The main action. Enter clicks it while it is enabled, unless focus is in a textarea, a select, a button, a link, a
   * contenteditable element or a form (a form submits on Enter itself).
   */
  primary?: DialogPrimary;
  /**
   * The Cancel button. Escape clicks it while it is enabled and does nothing while it is disabled (the dialog is busy).
   * Without it Escape closes the dialog.
   */
  cancel?: HTMLButtonElement;
  /** Runs once the dialog closed and was removed, whether by an action, Cancel or Escape. */
  onClose?: () => void;
}

/** How each open dialog is removed (`openDialog`), and the dialogs hidden while their action finishes (`hideDialog`). */
const removals = new WeakMap<HTMLDialogElement, () => void>();
const hiddenDialogs = new WeakSet<HTMLDialogElement>();

/**
 * Hides an open dialog while the action it started finishes (dice rolling, a host round trip), so the player sees the table
 * at once. The dialog keeps its state: `showDialog` brings it back (to show a failure), `closeDialog` removes it.
 */
export function hideDialog(dialog: HTMLDialogElement | undefined): void {
  if (!dialog || hiddenDialogs.has(dialog) || !removals.has(dialog)) return;
  hiddenDialogs.add(dialog);
  dialog.close();
}

/** Shows a dialog hidden by `hideDialog` again. */
export function showDialog(dialog: HTMLDialogElement | undefined): void {
  if (!dialog || !hiddenDialogs.delete(dialog) || !dialog.isConnected) return;
  dialog.showModal();
}

/** Closes and removes a dialog opened by `openDialog`, also while it is hidden. */
export function closeDialog(dialog: HTMLDialogElement | undefined): void {
  if (!dialog) return;
  if (hiddenDialogs.delete(dialog)) removals.get(dialog)?.();
  else dialog.close();
}

/** Whether Enter on this element belongs to the element itself rather than to the dialog's main action. */
function ownsEnter(target: EventTarget | null): boolean {
  if (!target || typeof (target as Element).closest !== 'function') return false;
  const element = target as HTMLElement;
  return element.isContentEditable === true
    || !!element.closest('textarea, select, button, a[href], form, [contenteditable]:not([contenteditable="false"])');
}

/**
 * Opens a modal `<dialog>` in the owner document's body: the heading, the body and the actions row. Escape cancels (it clicks
 * `cancel`, or closes the dialog), Enter runs `primary`, and a click on the backdrop does nothing. Closing it removes it,
 * restores focus if asked and runs `onClose`. Returns the open dialog, which the actions close.
 */
export function openDialog(options: DialogOptions): HTMLDialogElement {
  const owner = options.owner ?? document;
  const previous = owner.activeElement;
  const name = options.ariaLabel ?? options.title;
  const dialog = el('dialog', { class: `modal ${options.class}${options.wide ? ' wide' : ''}`, ...name !== undefined && { ariaLabel: name } },
    ...options.title !== undefined ? [el(options.heading ?? 'h3', {}, options.title)] : [], ...options.body ?? []);
  if (options.actions) dialog.append(el('div', { class: options.actionsClass ?? 'acts' }, ...options.actions));
  const escape = () => {
    if (!options.cancel) dialog.close();
    else if (!options.cancel.disabled) options.cancel.click();
  };
  dialog.addEventListener('cancel', event => { event.preventDefault(); escape(); });
  dialog.addEventListener('keydown', event => {
    if (event.defaultPrevented || event.isComposing) return;
    if (isKey(event, 'Escape')) { event.preventDefault(); escape(); return; }
    if (!isKey(event, 'Enter') || event.shiftKey || event.ctrlKey || event.altKey || event.metaKey || ownsEnter(event.target)) return;
    const main = typeof options.primary === 'function' ? options.primary() : options.primary;
    if (!main || main.disabled || !dialog.contains(main)) return;
    event.preventDefault();
    main.click();
  });
  let removed = false;
  const remove = () => {
    if (removed) return;
    removed = true;
    removals.delete(dialog);
    dialog.remove();
    if (options.restoreFocus && previous instanceof HTMLElement && previous.isConnected) previous.focus();
    options.onClose?.();
  };
  removals.set(dialog, remove);
  // The event comes after `close()` returned: a dialog hidden (`hideDialog`) or shown again since then stays.
  dialog.addEventListener('close', () => { if (!hiddenDialogs.has(dialog) && !dialog.open) remove(); });
  owner.body.append(dialog);
  dialog.showModal();
  return dialog;
}
