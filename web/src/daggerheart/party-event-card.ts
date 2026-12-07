// The chat card of a party inventory move (`ChatMessage.partyEvent`: a take, a put, To party, the DM's compendium add):
// a banner with the put/take tag, who -> where with the party chest, and the moved item with its artwork, without a
// rarity or tier mark (or the gold amount). Shown on the player chat and the DM chat page, read-only.
import { el } from '../core/dom';
import { icon } from '../icons';
import { INVENTORY_ITEM_ICONS, itemName } from '../item-artwork';
import type { PartyEvent } from '../protocol';
import { sharedText } from './text-catalog';

/** Fills the message `card` (its header already in place) with the party inventory move `event` spoken by `speaker`. */
export function partyEventCard(card: HTMLElement, event: PartyEvent, speaker: string): HTMLElement {
  const take = event.direction === 'take';
  const party = el('strong', { class: 'party-chest' }, icon('chest'), sharedText('party.event.party'));
  const who = el('strong', {}, speaker);
  const arrow = el('span', { class: 'party-arrow', ariaHidden: 'true' }, '→');
  card.append(
    el('div', { class: 'party-banner' }, el('strong', {}, sharedText('party.title')),
      el('span', {}, sharedText(take ? 'party.event.take' : 'party.event.put'))),
    el('div', { class: 'party-pair' }, ...(take ? [party, arrow, who] : [who, arrow, party])),
    el('div', { class: 'party-item' }, ...partyEventItem(event)));
  return card;
}

/** The moved units: the quantity and the item's name and artwork, or the gold amount. */
function partyEventItem(event: PartyEvent): Array<HTMLElement | string> {
  if (event.category === 'gold') return [el('b', {}, String(event.quantity)), ' ', el('span', {}, sharedText('party.event.gold'))];
  const name = itemName(event.item, event.category === 'item' ? INVENTORY_ITEM_ICONS[event.item.type] : undefined);
  return [el('b', {}, sharedText('party.event.quantity', { quantity: event.quantity })), ' ', name];
}
