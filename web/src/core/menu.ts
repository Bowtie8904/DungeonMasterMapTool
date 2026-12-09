// A small popup menu anchored to a button: a list of choices, some of them unavailable with a reason.
import { isAnyKey, isKey } from '../keys';
import { el } from './dom';
import { cssRect, cssViewport } from '../ui-scale';

/** An entry of a {@link openMenu} menu. */
export interface MenuEntry {
  label: string;
  /** Unavailable entries stay in the list (focusable, marked `aria-disabled`) but cannot be chosen. */
  disabled?: boolean;
  /** Shown beside an unavailable entry's label: why it cannot be chosen. */
  reason?: string;
  /** Shown before the label (a portrait). */
  icon?: Node;
  /** Shown after the label in muted text (a "(you)" marker). */
  marker?: string;
  /** The entry is the current value: it is marked checked and focused when the menu opens. */
  current?: boolean;
  /** The entry destroys something (a delete): shown in the danger colour. */
  danger?: boolean;
  choose: () => void;
}

export interface MenuOptions {
  /** Class of the menu element, beside the shared `popup-menu` class. */
  class?: string;
  ariaLabel?: string;
  /** Runs once the menu closed, however it closed. */
  onClose?: () => void;
}

/**
 * Opens a menu of `entries` below `anchor` (above it when there is no room below). The menu is fixed to the viewport, so a
 * clipping or scrolling ancestor does not cut it off, and it is placed in the anchor's dialog when there is one, because a modal
 * dialog makes everything outside it inert.
 *
 * Arrow keys, Home and End move between the entries; Enter or Space chooses one (it is a button). Choosing an entry, Escape,
 * Tab, a pointer press outside the menu and the anchor, a scroll outside the menu or a resize closes it. Escape is consumed by
 * the menu, so a surrounding dialog stays open. Focus returns to the anchor when it was in the menu. Returns a function that
 * closes the menu.
 */
export function openMenu(anchor: HTMLElement, entries: readonly MenuEntry[], options: MenuOptions = {}): () => void {
  const owner = anchor.ownerDocument;
  const view = owner.defaultView;
  const menu = el('div', { class: `popup-menu${options.class ? ` ${options.class}` : ''}`, role: 'menu', tabIndex: -1 });
  if (options.ariaLabel) menu.setAttribute('aria-label', options.ariaLabel);
  let open = true;
  const close = (): void => {
    if (!open) return;
    open = false;
    const hadFocus = menu.contains(owner.activeElement);
    menu.remove();
    owner.removeEventListener('pointerdown', outside, true);
    owner.removeEventListener('scroll', scrolled, true);
    view?.removeEventListener('resize', close);
    if (hadFocus && anchor.isConnected) anchor.focus();
    options.onClose?.();
  };
  const outside = (event: Event): void => {
    const target = event.target as Node | null;
    if (!menu.contains(target) && !anchor.contains(target)) close();
  };
  const scrolled = (event: Event): void => { if (!menu.contains(event.target as Node | null)) close(); };
  const items = entries.map(entry => {
    const item = el('button', { type: 'button', role: entry.current === undefined ? 'menuitem' : 'menuitemradio', tabIndex: -1 },
      ...entry.icon ? [entry.icon] : [], el('span', { class: 'popup-menu-label' }, entry.label),
      ...entry.marker !== undefined ? [el('span', { class: 'popup-menu-marker' }, entry.marker)] : [],
      ...entry.disabled && entry.reason ? [el('span', { class: 'popup-menu-reason' }, entry.reason)] : []);
    if (entry.current !== undefined) item.setAttribute('aria-checked', String(entry.current));
    if (entry.disabled) item.setAttribute('aria-disabled', 'true');
    if (entry.danger) item.classList.add('danger');
    item.addEventListener('click', () => {
      if (entry.disabled) return;
      close();
      entry.choose();
    });
    return item;
  });
  menu.append(...items);
  menu.addEventListener('keydown', event => {
    if (isKey(event, 'Escape')) {
      event.preventDefault();
      event.stopPropagation();
      close();
      return;
    }
    if (isKey(event, 'Tab')) { close(); return; }
    if (!items.length || !isAnyKey(event, 'ArrowDown', 'ArrowUp', 'Home', 'End')) return;
    event.preventDefault();
    const current = items.indexOf(owner.activeElement as HTMLButtonElement);
    const next = isKey(event, 'Home') ? 0 : isKey(event, 'End') ? items.length - 1
      : (current + (isKey(event, 'ArrowDown') ? 1 : current < 0 ? 0 : -1) + items.length) % items.length;
    items[next].focus();
  });
  (anchor.closest('dialog') ?? owner.body).append(menu);
  // In CSS pixels of the zoomed page (ui-scale.ts), the unit of the menu's left and top.
  const place = cssRect(anchor);
  const { height, width } = cssRect(menu);
  const viewport = view ? cssViewport(view) : null;
  const below = !viewport || place.bottom + 2 + height <= viewport.height || place.top - 2 - height < 0;
  // Kept inside the viewport: an anchor near the right edge (the sidebar) opens the menu leftwards.
  const left = viewport ? Math.max(4, Math.min(place.left, viewport.width - width - 4)) : place.left;
  menu.style.left = `${Math.round(left)}px`;
  menu.style.top = `${Math.round(below ? place.bottom + 2 : place.top - 2 - height)}px`;
  owner.addEventListener('pointerdown', outside, true);
  owner.addEventListener('scroll', scrolled, true);
  view?.addEventListener('resize', close);
  (items.find((_, i) => entries[i].current && !entries[i].disabled) ?? items.find((_, i) => !entries[i].disabled) ?? items[0] ?? menu).focus();
  return close;
}
