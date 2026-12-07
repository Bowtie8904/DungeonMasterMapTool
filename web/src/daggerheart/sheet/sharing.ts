// The tools on sheet entries: post to chat, offer for transfer, drag to another character, favorite and delete; the
// party inventory's rows reuse post, offer and delete (entryTools) with a take tool of their own.
import { CANCEL_LABEL, el, openDialog } from '../../core/dom';
import { quantityField } from '../../core/stepper';
import { confirmDialog } from '../../dialogs';
import { DomainCard } from '../data';
import { iconButton } from '../../icons';
import { INVENTORY_DRAG, prepareInventoryDrag, transferable, type SharedEntry } from '../../shared-cards';
import { favoriteKey, isFavorite, type FavoriteCategory } from '../quick-access';
import type { SheetCtx } from './context';
import type { InventoryCtx } from './inventory-rows';
import { sharedText } from '../text-catalog';

export function favoriteButton(ctx: SheetCtx, category: FavoriteCategory, item: { name: string; source?: string }): HTMLButtonElement {
  const { c, opts } = ctx;
  const selected = isFavorite(c, category, item);
  const button = el('button', { type: 'button', class: 'favorite-button share-icon', disabled: !!opts.readOnly?.(),
    title: `${selected ? 'Remove' : 'Add'} ${item.name} ${selected ? 'from' : 'to'} Quick Access`,
    ariaLabel: `Favorite ${item.name}` }, selected ? '\u2605' : '\u2606');
  button.setAttribute('aria-pressed', String(selected));
  button.addEventListener('click', event => {
    event.preventDefault();
    event.stopPropagation();
    if (opts.readOnly?.()) return;
    const key = favoriteKey(category, item);
    c.quickAccessFavorites = selected ? (c.quickAccessFavorites ?? []).filter(value => value !== key)
      : [...(c.quickAccessFavorites ?? []), key];
    ctx.render();
  });
  return button;
}

export function share(ctx: SheetCtx, node: HTMLElement, entry: SharedEntry, offer = false, canOffer = offer): HTMLElement {
  const { c, opts } = ctx;
  const header = (node.classList.contains('slot') ? node.querySelector('.top') : node.querySelector('.inventory-row-tools') ?? node.querySelector('.inventory-controls')) ?? (entry.category === 'feature'
    ? node.querySelector('.src') ?? node
    : node.querySelector('td, .ft, .top, .hd') ?? node);
  if (entry.category === 'domain' && ctx.canEdit()) header.append(deleteCardButton(ctx, entry.item));
  if (entry.category === 'weapon' && entry.item.generated !== 'companion' || entry.category === 'domain'
    || entry.category === 'feature' && (c.features.includes(entry.item) || c.heritage.includes(entry.item)) || entry.category === 'item')
    header.append(favoriteButton(ctx, entry.category, entry.item));
  entryTools(ctx, header, entry, { offer: canOffer, remove: offer ? () => {
    const quantity = entry.category === 'item' && entry.item.qty > 1 ? ` (all ${entry.item.qty})` : '';
    return { text: `Delete ${entry.item.name}${quantity} from this character's inventory?`, title: 'Delete item', button: 'Delete' };
  } : undefined });
  if (!opts.onShare) return node;
  if (transferable(entry) && opts.actorId && opts.onPrepareShare) {
    node.draggable = true;
    node.classList.add('inventory-draggable');
    node.addEventListener('dragstart', (e) => {
      if (!e.dataTransfer) return;
      const token = prepareInventoryDrag(opts.onPrepareShare!);
      e.dataTransfer.effectAllowed = 'copy';
      e.dataTransfer.setData(INVENTORY_DRAG, JSON.stringify({ actorId: opts.actorId, entry, token }));
    });
  }
  return node;
}

/** The texts of an entry's delete confirmation. */
export interface DeleteTexts { text: string; title: string; button: string }

/** The tools of an inventory entry besides the sheet's favorite star and drag (the party inventory uses these alone). */
export interface EntryTools {
  /** Shows the offer-for-transfer icon (with `opts.onShare`). */
  offer?: boolean;
  /** The take icon of a party inventory entry: its accessible name, whether it is disabled, and the action. */
  take?: { label: string; disabled: boolean; action: () => void };
  /** Shows the delete icon, confirmed with these texts (read when it is clicked). */
  remove?: () => DeleteTexts;
}

/** Appends post to chat (with `opts.onShare`), take, offer for transfer and delete, in that order. */
export function entryTools(ctx: InventoryCtx, header: Element, entry: SharedEntry, tools: EntryTools): void {
  const { opts } = ctx;
  const tool = (button: HTMLButtonElement) => { button.classList.add('share-icon'); header.append(button); return button; };
  if (opts.onShare) tool(iconButton('chat', `Post ${entry.item.name} to chat`, () => opts.onShare!(entry)));
  if (tools.take) {
    const take = tool(iconButton('take', tools.take.label, tools.take.action));
    take.classList.add('take-item');
    take.disabled = tools.take.disabled;
  }
  if (opts.onShare && tools.offer) tool(iconButton('transfer', `Offer ${entry.item.name} for transfer`, () => offerEntry(ctx, entry)));
  if (tools.remove) tool(deleteEntryButton(ctx, entry, tools.remove)).classList.add('delete-item');
}

/** Deletes an item, weapon or armor stack from its list after confirmation. */
function deleteEntryButton(ctx: InventoryCtx, entry: SharedEntry, texts: () => DeleteTexts): HTMLButtonElement {
  const { c, opts } = ctx;
  return iconButton('delete', `Delete ${entry.item.name}`, async () => {
    const { text, title, button } = texts();
    if (!await confirmDialog(text, title, button, { danger: true, owner: ctx.root.ownerDocument })) return;
    if (opts.readOnly?.() || !ctx.root.isConnected) return;
    const list = (entry.category === 'item' ? c.inventory : entry.category === 'weapon' ? c.carriedWeapons : c.carriedArmor) as unknown[];
    const index = list.indexOf(entry.item);
    if (index < 0) return;
    list.splice(index, 1);
    ctx.render();
  });
}

export function offerEntry(ctx: InventoryCtx, entry: SharedEntry): void {
  const { c, opts } = ctx;
  const identity = (item: SharedEntry['item']) => {
    const fields = Object.fromEntries(Object.entries(item).filter(([key]) => key !== 'qty' && key !== 'image' && key !== 'instanceId'));
    if ('catalog' in item && item.catalog?.values) {
      fields.catalog = { ...item.catalog, values: Object.fromEntries(
        Object.entries(item.catalog.values).filter(([key]) => key !== 'image'),
      ) };
    }
    return JSON.stringify(fields, (_key, value: unknown) => value && typeof value === 'object' && !Array.isArray(value)
      ? Object.fromEntries(Object.entries(value).sort(([a], [b]) => a.localeCompare(b))) : value);
  };
  const available = entry.category === 'gold' ? Math.max(0, Math.floor(c.gold))
    : (entry.category === 'item' ? c.inventory : entry.category === 'weapon' ? c.carriedWeapons : c.carriedArmor)
      .filter(item => identity(item) === identity(entry.item))
      .reduce((n, item) => n + ('qty' in item ? item.qty : 1), 0);
  if (available <= 0) return;
  if (available <= 1) { opts.onShare?.(entry, 1); return; }
  const field = quantityField(`Quantity (up to ${available})`, { value: available, min: 1, max: available, label: 'Quantity to offer' });
  const quantity = field.control;
  const cancel = el('button', { type: 'button' }, CANCEL_LABEL);
  const submit = el('button', { type: 'submit', class: 'primary' }, 'Offer transfer');
  const form = el('form', {}, el('h3', {}, `Offer ${entry.item.name}`),
    field.element, el('div', { class: 'acts' }, cancel, submit));
  cancel.addEventListener('click', () => dialog.close());
  form.addEventListener('submit', e => {
    e.preventDefault();
    if (!form.reportValidity()) return;
    opts.onShare?.(entry, quantity.value);
    dialog.close();
  });
  const dialog = openDialog({ class: 'inventory-picker', ariaLabel: `Offer ${entry.item.name}`, body: [form], cancel });
  quantity.focus();
  quantity.input.select();
}

export function deleteCardButton(ctx: SheetCtx, d: DomainCard): HTMLButtonElement {
  const { c } = ctx;
  const button = iconButton('delete', `Remove ${d.name} from this character`, async () => {
    if (!await confirmDialog(sharedText('sheet.cards.removeText', { card: d.name }), sharedText('sheet.cards.removeTitle', { card: d.name }),
      sharedText('sheet.cards.removeButton'), { danger: true, owner: ctx.root.ownerDocument })) return;
    if (!ctx.canEdit() || !ctx.root.isConnected) return;
    const list = c.loadout.includes(d) ? c.loadout : c.vault;
    const index = list.indexOf(d);
    if (index < 0) return;
    list.splice(index, 1);
    ctx.state.expandedCards.delete(favoriteKey('domain', d));
    ctx.render();
  });
  button.classList.add('share-icon', 'delete-domain-card');
  return button;
}
