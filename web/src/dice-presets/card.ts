// A dice preset roll's chat card, a special message like the party and transfer cards: the preset's name as its headline,
// then either its report sentence or each die row's result. Items the dice came up with are links the player who rolled
// clicks once to claim the item into a character (item-links.ts). A preset of numbers alone without a report is drawn as an ordinary roll
// titled with the preset's name (chat.ts `rollBody`).
import { el } from '../core/dom';
import { itemLinkElement } from '../item-links';
import type { PresetCard } from './model';

/** Claims item `index` of a preset roll's card (only for the player who rolled it). */
export type PresetItemClaim = (index: number, name: string) => void;

/** Whether a card has only rows of numbers and no report: it is drawn as an ordinary roll. */
export function presetNumbersOnly(card: PresetCard): boolean {
  return card.report === undefined && !card.reportParts && card.rows.every(row => !Array.isArray(row.labels));
}

/** An item the dice came up with, as a link (item-links.ts). */
function itemLink(card: PresetCard, index: number, claim?: PresetItemClaim): HTMLElement {
  const item = card.items?.[index];
  const name = item?.name ?? '';
  return itemLinkElement(name, item?.claimedBy, claim && item ? () => claim(index, name) : undefined);
}

/** The report sentence with its item links. */
function report(card: PresetCard, claim?: PresetItemClaim): HTMLElement {
  const parts = Array.isArray(card.reportParts) ? card.reportParts : [card.report ?? ''];
  return el('p', { class: 'preset-sentence' },
    ...parts.map(part => typeof part === 'string' ? part : itemLink(card, part.item, claim)));
}

/** Each row's result: its side texts (items as links), or the total of its numbers with the single dice beside. */
function rows(card: PresetCard, claim?: PresetItemClaim): HTMLElement {
  return el('div', { class: 'preset-results' }, ...card.rows.map(row => {
    const name = el('small', {}, row.name);
    if (Array.isArray(row.labels)) {
      const faces = row.labels.map((label, i) => {
        const index = row.items?.[i] ?? -1;
        return index >= 0 ? itemLink(card, index, claim) : el('span', { class: 'preset-face' }, label);
      });
      return el('div', { class: 'preset-result' }, el('span', { class: 'preset-result-faces' }, ...faces), name);
    }
    const total = row.total ?? row.values.reduce((sum, value) => sum + value, 0);
    const dice = row.values.length > 1 ? el('small', { class: 'preset-dice' }, row.values.join(' + ')) : null;
    return el('div', { class: 'preset-result' }, el('span', { class: 'preset-face number' }, String(total)),
      el('small', {}, row.name, ...dice ? [' ', dice] : []));
  }));
}

/** The body of a preset roll's special message: its name as the headline, then the report or the rows. */
export function presetCardBody(card: PresetCard, claim?: PresetItemClaim): HTMLElement {
  return el('div', { class: 'roll-body preset-body' }, el('div', { class: 'preset-banner' }, el('strong', {}, card.name)),
    card.report !== undefined || card.reportParts ? report(card, claim) : rows(card, claim));
}
