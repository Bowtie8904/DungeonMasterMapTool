// Item links in chat: an item a dice preset roll or a report (a downtime table's `{item}` outcome) came up with is drawn as a
// link the player who made the roll or the report clicks once to claim the item into one of their characters
// (`POST /api/item-links/claim`, item-links-api.ts); everyone else sees its name, marked once it is claimed. docs/ONLINE_PLAY.md, "Item links".
import { el } from './core/dom';
import { sharedText } from './daggerheart/text-catalog';

/** Who claimed an item link. */
export interface ItemLinkClaim { actorId: string; name: string }

/** A report message's item link (`itemLinks` on a chat message): the item's name on line `line` of the message text. */
export interface ReportItemLink { line: number; name: string; claimedBy?: ItemLinkClaim }

/** The message (roll or report) an item link belongs to. */
export interface ItemLinkMessage { id: number | string; ts: number }

/** Claims item `index` of a message's links; set by the player chat (the DM chat shows the links without it). */
export type ItemLinkClaimer = (message: ItemLinkMessage, index: number, name: string) => void;

let claimer: ItemLinkClaimer | undefined;

export function setItemLinkClaimer(claim: ItemLinkClaimer | undefined): void {
  claimer = claim;
}

/**
 * The claim of item `index` of `message` for the viewer, or undefined when the viewer may not claim it: only the player
 * who made the roll or report (`fromId`) claims its items.
 */
export function itemLinkClaim(message: ItemLinkMessage & { fromId: string }, viewer: string):
  ((index: number, name: string) => void) | undefined {
  const claim = claimer;
  return claim && message.fromId === viewer ? (index, name) => claim(message, index, name) : undefined;
}

/** An item link: a button while the viewer can claim it, else its name (marked with who claimed it). */
export function itemLinkElement(name: string, claimedBy: ItemLinkClaim | undefined, claim?: () => void): HTMLElement {
  if (claimedBy) return el('span', { class: 'item-link claimed', title: sharedText('itemLinks.claimedBy', { name: claimedBy.name }) }, name);
  if (!claim) return el('span', { class: 'item-link' }, name);
  const link = el('button', { type: 'button', class: 'item-link claimable', title: sharedText('itemLinks.claim', { item: name }) }, name);
  link.addEventListener('click', () => claim());
  return link;
}

/**
 * Line `line` of a report message with its item links: each link replaces the last occurrence of its name on the line not yet
 * taken by another link. A name the line does not show (an edited line) stays text.
 */
export function linkedLine(text: string, line: number, links: readonly ReportItemLink[] | undefined,
  claim?: (index: number, name: string) => void): Array<string | HTMLElement> {
  const own = (links ?? []).map((link, index) => ({ link, index })).filter(entry => entry.link.line === line);
  if (!own.length) return [text];
  let rest = text;
  const tail: Array<string | HTMLElement> = [];
  for (const { link, index } of own.reverse()) {
    const at = rest.lastIndexOf(link.name);
    if (at < 0 || !link.name) continue;
    tail.unshift(itemLinkElement(link.name, link.claimedBy, claim && (() => claim(index, link.name))), rest.slice(at + link.name.length));
    rest = rest.slice(0, at);
  }
  return [rest, ...tail].filter(part => part !== '');
}
