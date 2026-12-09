import { cardRequest } from './api';
import type { Armor, DomainCard, Feature, InventoryItem, Weapon } from './daggerheart/data';
import { rich } from './daggerheart/rich';
import { CANCEL_LABEL, el, openDialog } from './core/dom';
import { quantityField } from './core/stepper';
import { icon } from './icons';
import { INVENTORY_ITEM_ICONS, itemName } from './item-artwork';
import { drawingId } from './tools';
import { sharedText } from './daggerheart/text-catalog';

/** The reserved actor ID of the campaign's party inventory (cards it posts, the DM compendium's add target). */
export const PARTY_ACTOR_ID = 'party-inventory';

export type SharedEntry =
  | { category: 'feature'; item: Feature }
  | { category: 'domain'; item: DomainCard }
  | { category: 'weapon'; item: Weapon }
  | { category: 'armor'; item: Armor }
  | { category: 'item'; item: InventoryItem }
  | { category: 'gold'; item: { name: string } };
export type SharedCard = SharedEntry & { cardId: string; actorId: string; actorName: string; available: number; offerQuantity?: number; fromDm?: boolean; claimed?: number; cancelled?: boolean; takes?: OfferTake[]; badges?: string[]; sections?: Array<{ name?: string; text: string }> };
/** A row of a transfer offer's taken list: a receiving character (or the party inventory) and every unit it took, merged. */
export interface OfferTake { id: string; name: string; quantity: number }
export const INVENTORY_DRAG = 'application/x-dmmt-inventory';
/** What a dragged sheet row carries: its character, the entry, the token of the source sheet's save, and the units it can offer. */
export interface InventoryDrop { actorId: string; entry: SharedEntry; token: string; available?: number }

export function transferable(entry: SharedEntry): boolean {
  return (entry.category === 'weapon' && !entry.item.generated) || entry.category === 'armor' || entry.category === 'item' || entry.category === 'gold';
}

export async function postCard(actorId: string, entry: SharedEntry, toId?: string, offerQuantity?: number): Promise<void> {
  await cardRequest('', { actorId, ...entry, toId, offerQuantity });
}

/** Posts a party inventory entry as a card; `offerQuantity` (DM only) offers it for transfer. */
export async function postPartyCard(entry: SharedEntry, toId?: string, offerQuantity?: number): Promise<void> {
  await cardRequest('', { party: true, ...entry, toId, offerQuantity });
}

export async function postCompendiumCard(category: string, entryId: string, toId?: string): Promise<void> {
  await cardRequest('', { compendium: { category, entryId }, toId });
}

// Drag data is fixed synchronously; the receiver waits for the source window's save before posting.
const preparations = new Map<string, Promise<string | null>>();
const waiters = new Map<string, (error: string | null) => void>();
let channel: BroadcastChannel | undefined;
function dragChannel(): BroadcastChannel {
  if (channel) return channel;
  channel = new BroadcastChannel('dmmt-inventory-drag');
  channel.onmessage = (e: MessageEvent<{ type: string; token: string; error?: string | null }>) => {
    const { type, token, error } = e.data;
    if (type === 'wait') {
      const pending = preparations.get(token);
      if (pending) void pending.then(error => channel!.postMessage({ type: 'ready', token, error }));
    } else if (type === 'ready') waiters.get(token)?.(error ?? null);
  };
  return channel;
}

export function prepareInventoryDrag(save: () => Promise<void>): string {
  dragChannel();
  const token = drawingId();
  preparations.set(token, save().then(() => null, (e: Error) => e.message));
  window.setTimeout(() => preparations.delete(token), 60_000);
  return token;
}

export async function waitForInventoryDrag(token: string): Promise<void> {
  let error: string | null;
  const pending = preparations.get(token);
  if (pending) error = await pending;
  else error = await new Promise<string | null>((resolve) => {
    const timer = window.setTimeout(() => {
      waiters.delete(token);
      resolve('The source sheet did not finish saving. Try dragging again.');
    }, 10_000);
    waiters.set(token, error => { window.clearTimeout(timer); waiters.delete(token); resolve(error); });
    dragChannel().postMessage({ type: 'wait', token });
  });
  if (error) throw new Error(error);
}

export type GrabQuantity = number | 'all';

/** The texts and limits of a {@link pickQuantity} dialog. */
export interface QuantityDialog {
  /** The most units that can be chosen; at most 1 resolves 1 without asking. */
  max: number;
  /** The value the stepper starts on (clamped to 1..max). */
  start: number;
  title: string;
  /** The stepper's caption and accessible name. */
  label: string;
  /** The primary button. */
  confirm: string;
  /** The stepper's accessible name when it differs from the caption. */
  stepperLabel?: string;
  /** Extra dialog classes after `inventory-picker`. */
  extraClass?: string;
}

/** Asks how many units to move, from 1 to `max`; resolves null when cancelled. */
export function pickQuantity(options: QuantityDialog): Promise<number | null> {
  if (options.max <= 1) return Promise.resolve(1);
  return new Promise(resolve => {
    const field = quantityField(options.label, { value: Math.min(options.max, Math.max(1, options.start)), min: 1, max: options.max,
      label: options.stepperLabel ?? options.label });
    const quantity = field.control;
    const cancel = el('button', { type: 'button' }, CANCEL_LABEL);
    const submit = el('button', { type: 'submit', class: 'primary' }, options.confirm);
    const form = el('form', {}, el('h3', {}, options.title),
      field.element, el('div', { class: 'acts' }, cancel, submit));
    let result: number | null = null;
    cancel.addEventListener('click', () => dialog.close());
    form.addEventListener('submit', e => {
      e.preventDefault();
      if (!form.reportValidity()) return;
      result = quantity.value;
      dialog.close();
    });
    const dialog = openDialog({ class: `inventory-picker${options.extraClass ? ` ${options.extraClass}` : ''}`, ariaLabel: options.title,
      body: [form], cancel, onClose: () => resolve(result) });
    quantity.focus();
    quantity.input.select();
  });
}

/** Asks how many units of an entry to offer for transfer (all by default; one is offered without asking); null when cancelled. */
export function pickOfferQuantity(entry: SharedEntry, available: number): Promise<number | null> {
  if (available <= 0) return Promise.resolve(null);
  return pickQuantity({ max: available, start: available, title: `Offer ${entry.item.name}`, label: `Quantity (up to ${available})`,
    confirm: 'Offer transfer', stepperLabel: 'Quantity to offer' });
}

/** Asks how many units to grab; resolves null when cancelled. */
export function pickGrabQuantity(card: SharedCard): Promise<number | null> {
  return pickQuantity({ max: card.available, start: 1, title: `Grab ${card.item.name}`, label: `Quantity (up to ${card.available})`,
    confirm: 'Grab', stepperLabel: 'Quantity to grab', extraClass: 'grab-picker' });
}

/** Moves units of a transfer offer into the party inventory (the "To party" button). */
export type ToPartyHandler = (card: SharedCard, quantity: number) => Promise<void>;
/** Cancels the viewer's own transfer offer (the offerer's "Cancel offer" button). */
export type CancelOfferHandler = (card: SharedCard) => Promise<void>;

/** What the chat message places into a transfer offer: its whisper line (under the banner) and the entry's source hover. */
export interface OfferParts {
  recipient?: HTMLElement | null;
  wrapEntry?: (entry: HTMLElement) => HTMLElement;
}

/**
 * A shared card: a boxed card of the entry, or for a transfer offer (`offerQuantity`) the contents of its own chat message
 * (`.transfer-offer`, placed straight in the message as the other special messages): banner, entry, stock with its buttons
 * and the list of who took how many. `onCancel` marks the viewer as the offerer: their offer shows "Cancel offer" in place
 * of Grab and Grab all (they cannot grab into the character that offers it anyway).
 */
export function renderSharedCard(card: SharedCard, onGrab?: (card: SharedCard, quantity: GrabQuantity) => Promise<void>,
                                 onError?: (message: string) => void, onToParty?: ToPartyHandler, onCancel?: CancelOfferHandler,
                                 parts: OfferParts = {}): HTMLElement {
  const body = el('div', { class: 'shared-description' });
  const featureBlock = (name: string, text: string) => el('div', { class: 'shared-feature-block' },
    el('div', { class: 'shared-feature-name' }, name), rich(text));
  const badges: string[] = [];
  switch (card.category) {
    case 'feature':
      badges.push(card.item.source);
      body.append(rich(card.item.text));
      break;
    case 'domain':
      badges.push(card.item.domain, `Level ${card.item.level}`, card.item.type, `Recall ${card.item.recall}`);
      body.append(rich(card.item.text));
      break;
    case 'weapon':
      badges.push(card.item.slot, card.item.damageType, card.item.trait, card.item.range,
        card.item.damage, `${card.item.hands}H`, `Tier ${card.item.tier}`);
      if (card.item.feature) body.append(featureBlock(card.item.feature.name, card.item.feature.text));
      break;
    case 'armor':
      badges.push(`Armor score ${card.item.score}`, `Tier ${card.item.tier}`);
      if (card.item.major !== undefined && card.item.severe !== undefined) badges.push(`${card.item.major} / ${card.item.severe}`);
      if (card.item.feature) body.append(featureBlock(card.item.feature.name, card.item.feature.text));
      break;
    case 'item':
      badges.push(card.item.type);
      if (card.item.note) body.append(rich(card.item.note));
      break;
    case 'gold':
      badges.push('coins');
      break;
  }
  if (card.sections) {
    body.replaceChildren(...card.sections.map(section =>
      section.name ? featureBlock(section.name, section.text) : rich(section.text)));
  }
  const displayBadges = card.badges ?? badges;
  const entry = [el('h3', {}, itemName(card.item, card.category === 'item' ? INVENTORY_ITEM_ICONS[card.item.type] : undefined)),
    el('div', { class: 'shared-badges' }, ...displayBadges.map(text => el('span', {}, text))), body];
  if (!isTransferOffer(card)) {
    return el('section', { class: `shared-card shared-${card.category}` }, el('div', { class: 'shared-source' }, card.actorName), ...entry);
  }
  const item = el('div', { class: 'transfer-item' }, ...entry);
  const root = el('div', { class: 'transfer-offer' },
    el('div', { class: 'transfer-banner' }, el('strong', {}, sharedText('offer.title'))),
    ...(parts.recipient ? [parts.recipient] : []), parts.wrapEntry ? parts.wrapEntry(item) : item);
  appendOfferStock(root, card, onCancel ? undefined : onGrab, onError, onToParty, onCancel);
  return root;
}

/** Whether a shared card is a transfer offer (rendered as a message of its own, `.transfer-offer`). */
export function isTransferOffer(card: SharedCard): boolean {
  return transferable(card) && (card.offerQuantity ?? 0) > 0;
}

/** The selector of a rendered shared card that listens for `refresh-stock` (a boxed card or a transfer offer). */
export const STOCK_CARD_SELECTOR = '.shared-card, .transfer-offer';

/** Fills an offer's taken list: one row per receiving character (the party with its chest), hidden while nothing was taken. */
function paintTakes(list: HTMLElement, takes: OfferTake[] | undefined): void {
  const rows = (takes ?? []).filter(take => take.quantity > 0);
  list.classList.toggle('hidden', !rows.length);
  list.replaceChildren(el('div', { class: 'transfer-takes-title' }, sharedText('offer.taken')), ...rows.map(take => {
    const party = take.id === PARTY_ACTOR_ID;
    return el('div', { class: 'transfer-take' },
      el('span', { class: `transfer-take-name${party ? ' party-chest' : ''}` }, ...(party ? [icon('chest'), sharedText('party.title')] : [take.name])),
      el('b', {}, sharedText('offer.takenQuantity', { quantity: take.quantity })));
  }));
}

/**
 * The stock of a transfer offer with its buttons: Grab and Grab all with a grab handler, then "To party" with a to-party
 * handler for an offer that does not come from the party inventory itself, then "Cancel offer" with a cancel handler.
 * Without handlers (the DM chat page without a to-party handler) only the stock is shown. A cancelled offer keeps its
 * buttons disabled and says so.
 */
function appendOfferStock(root: HTMLElement, card: SharedCard, onGrab: ((card: SharedCard, quantity: GrabQuantity) => Promise<void>) | undefined,
                          onError: ((message: string) => void) | undefined, onToParty: ToPartyHandler | undefined,
                          onCancel: CancelOfferHandler | undefined): void {
  const takes = el('div', { class: 'transfer-takes' });
  paintTakes(takes, card.takes);
  const amount = el('b', { class: 'shared-qty-n' }, String(card.available));
  const remainingText = () => card.cancelled ? ` ${sharedText('offer.cancelled')}` : ' remaining';
  const label = el('span', { class: 'shared-qty-label' }, remainingText());
  const count = el('div', { class: 'shared-qty', title: `${card.offerQuantity} offered in total` }, amount,
    el('span', { class: 'shared-qty-text' }, label, el('span', { class: 'shared-qty-offered' }, ` of ${card.offerQuantity} offered`)));
  const paintCount = () => {
    count.classList.toggle('empty', card.available <= 0 || !!card.cancelled);
    count.classList.toggle('cancelled', !!card.cancelled);
  };
  paintCount();
  let busy = false;
  let known = true;
  const buttons: HTMLButtonElement[] = [];
  // The cancel button stays usable while nothing is left (the source may get the item back); every button is off once cancelled.
  const paint = () => {
    buttons.forEach(b => { b.disabled = busy || !known || !!card.cancelled || (b !== cancelButton && card.available <= 0); });
  };
  let cancelButton: HTMLButtonElement | undefined;
  const action = (text: string, title: string, run: () => Promise<void>) => {
    const button = el('button', { type: 'button', class: 'inventory-action', title }, text);
    button.addEventListener('click', () => {
      if (busy) return;
      busy = true;
      paint();
      void run().catch(e => onError?.((e as Error).message)).finally(async () => {
        await refresh();
        busy = false;
        paint();
      });
    });
    buttons.push(button);
    return button;
  };
  if (onGrab) {
    for (const all of [false, true]) {
      action(all ? 'Grab all' : 'Grab', all ? 'Transfer all remaining units into your inventory' : 'Choose how many units to transfer into your inventory', async () => {
        const quantity = all ? 'all' : await pickGrabQuantity(card);
        if (quantity !== null) await onGrab(card, quantity);
      });
    }
  }
  if (onToParty && card.actorId !== PARTY_ACTOR_ID) {
    action(sharedText('party.toParty'), sharedText('party.toPartyHint'), async () => {
      const quantity = await pickQuantity({ max: card.available, start: 1, title: sharedText('party.toPartyTitle', { item: card.item.name }),
        label: sharedText('party.quantity', { max: card.available }), confirm: sharedText('party.toParty') });
      if (quantity !== null) await onToParty(card, quantity);
    });
  }
  if (onCancel) {
    cancelButton = action(sharedText('offer.cancel'), sharedText('offer.cancelHint'), () => onCancel(card));
  }
  paint();
  root.append(el('div', { class: 'transfer-stock' }, count, ...(buttons.length ? [el('div', { class: 'shared-stock' }, ...buttons)] : [])), takes);
  let request = 0;
  const refresh = async () => {
    const current = ++request;
    known = false;
    paint();
    try {
      const stock = await cardRequest<{ available: number; cancelled?: boolean; takes?: OfferTake[] }>(`/${encodeURIComponent(card.cardId)}`);
      if (request !== current) return;
      card.available = stock.available;
      card.cancelled = stock.cancelled === true;
      card.takes = Array.isArray(stock.takes) ? stock.takes : card.takes;
      paintTakes(takes, card.takes);
      known = true;
      amount.textContent = String(card.available);
      label.textContent = remainingText();
      paintCount();
      paint();
    } catch (e) {
      if (request !== current) return;
      paint();
      amount.textContent = '?';
      label.textContent = ' availability unavailable';
      count.title = (e as Error).message;
    }
  };
  root.addEventListener('refresh-stock', () => { void refresh(); });
}
