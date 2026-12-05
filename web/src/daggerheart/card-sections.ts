// The sections of a game card's description in a card picker: a subtitle, stat chips, tag pills and feature blocks.
import { el } from '../core/dom';

/** A stat chip: its label, then an optional value shown in the accent colour. */
export interface CardChip { label?: string; value?: string }

/** A feature of a card: its name, then its text (plain or rich). */
export interface CardFeature { name: string; text: string | Node }

/** A card's description: its sections in order, laid out by the `card-sections` styles. */
export function cardSections(...sections: Array<Node | null | undefined | false>): HTMLElement {
  return el('div', { class: 'card-sections' }, ...sections.filter((section): section is Node => !!section));
}

/** A card's examples or provenance line, in italic muted text. */
export function cardSubtitle(text: string): HTMLElement {
  return el('p', { class: 'card-subtitle' }, text);
}

/** A row of small stat chips. */
export function cardChips(chips: readonly CardChip[]): HTMLElement {
  return el('div', { class: 'card-chips' }, ...chips.map(chip => el('span', { class: 'card-chip' },
    ...chip.label !== undefined ? [chip.label] : [],
    ...chip.label !== undefined && chip.value !== undefined ? [' '] : [],
    ...chip.value !== undefined ? [el('b', { class: 'card-chip-value' }, chip.value)] : [])));
}

/** A small caps heading followed by a pill for each tag. */
export function cardTags(heading: string, tags: readonly string[]): HTMLElement {
  return el('div', { class: 'card-tags' }, el('span', { class: 'card-heading' }, heading),
    el('div', { class: 'card-pills' }, ...tags.map(tag => el('span', { class: 'card-pill' }, tag))));
}

/** A card's main text, without a heading. */
export function cardText(text: string | Node): HTMLElement {
  return el('div', { class: 'card-feature' }, el('div', { class: 'card-feature-text' }, text));
}

/** Each feature as its own block: the name in the feature colour, then its text; blocks are separated by a hairline. */
export function cardFeatures(features: readonly CardFeature[]): HTMLElement[] {
  return features.map(feature => el('div', { class: 'card-feature' }, el('b', { class: 'card-feature-name' }, feature.name),
    el('div', { class: 'card-feature-text' }, feature.text)));
}
