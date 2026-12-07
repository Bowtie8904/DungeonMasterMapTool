// The rows and tables of the inventory lists, shared by the sheet's Loot and Equipment pages and the party inventory:
// the Loot table's item rows (graded name, collapsible description, quantity stepper) and the carried equipment rows.
import { el } from '../../core/dom';
import { stepper } from '../../core/stepper';
import { INVENTORY_ITEM_ICONS } from '../../item-artwork';
import { cachedInventoryRarity } from '../compendium';
import type { Armor, InventoryItem, Weapon } from '../data';
import { gradedItemName, rarityGrade, tierGrade } from '../inventory-grade';
import { inline } from '../rich';
import { sharedText } from '../text-catalog';
import type { SheetViewOptions } from './options';
import { armorBadges, weaponBadges } from './widgets';

/** The gold and the stacks an inventory table edits in place: a character sheet, or the party inventory. */
export interface InventoryHolder {
  gold: number;
  inventory: InventoryItem[];
  carriedWeapons: Weapon[];
  carriedArmor: Armor[];
}

/** View state of an inventory that survives its rebuilds. */
export interface InventoryViewState {
  inventoryQuery: { equipment: string; loot: string };
  /** Loot rows whose description is expanded (`<name>\n<note>`). */
  expandedDescriptions: Set<string>;
}

/**
 * What the inventory rows, their tools and the custom item dialog work with. A sheet's `SheetCtx` satisfies it; the
 * party inventory builds its own.
 */
export interface InventoryCtx {
  readonly c: InventoryHolder;
  readonly opts: Pick<SheetViewOptions, 'onChange' | 'onShare' | 'readOnly'>;
  readonly state: InventoryViewState;
  /** The element dialogs opened from the rows attach to; a deletion confirmed after it left the page does nothing. */
  readonly root: HTMLElement;
  /** Rebuilds the view; `save` (default true) also reports a change. */
  render(save?: boolean): void;
}

/** An item's quantity stepper: 0 to `max` (by default 5 for a consumable, else 99, or the quantity held when it is more). */
export function qty(ctx: InventoryCtx, item: InventoryItem, max = item.type === 'consumable' ? 5 : 99): HTMLElement {
  const limit = Math.max(max, item.qty);
  return stepper({ value: item.qty, min: 0, max: limit, label: sharedText('sheet.loot.quantityAria', { item: item.name }),
    onChange: value => { item.qty = value; ctx.render(); } }).element;
}

/** The gold bar: coin, the Gold label, a stepper editing `holder.gold`, the hint, and an optional tool on the right. */
export function goldBar(holder: InventoryHolder, hint: string, onChange: () => void, tool?: HTMLElement): HTMLElement {
  const coins = stepper({ value: holder.gold, min: 0, max: Infinity, label: sharedText('sheet.loot.goldAria'), onChange: value => {
    holder.gold = value;
    onChange();
  } });
  return el('div', { class: 'card goldbar' },
    el('span', { class: 'coin' }), el('span', { class: 'cat' }, sharedText('sheet.loot.gold')),
    coins.element,
    el('span', { class: 'muted', style: 'font-size:11.5px' }, hint),
    ...(tool ? [tool] : []));
}

/** How a Loot table row is built: the optional Usage cell's content, the quantity limit, and the row's tools. */
export interface LootRowOptions {
  /** The Usage column's controls; without it the row has no Usage cell. */
  usage?: HTMLElement;
  /** The quantity stepper's upper limit (see {@link qty}). */
  max?: number;
  /** Adds the tools (post, offer, delete...) to the row (`row`) or its tools box (`.inventory-row-tools`), after its cells exist. */
  tools: (row: HTMLElement, box: HTMLElement) => void;
}

/**
 * A Loot table row: the graded name (a toggle that shows the description, collapsed by default, when there is one), the
 * quantity, the optional Usage cell and the tools. A click anywhere on an expandable row outside its controls toggles it.
 */
export function lootItemRow(ctx: InventoryCtx, i: InventoryItem, options: LootRowOptions): HTMLElement {
  const grade = rarityGrade(cachedInventoryRarity(i));
  const name = el('div', { class: 'loot-name' }, el('b', {}, gradedItemName(i, grade, INVENTORY_ITEM_ICONS[i.type])));
  const description = i.note ? el('div', { class: 'loot-description muted' }, i.note) : null;
  const box = el('div', { class: 'inventory-controls inventory-row-tools', role: 'group', ariaLabel: `${i.name} tools` });
  const row = el('tr', {},
    el('td', {}, name, ...(description ? [description] : [])),
    el('td', {}, qty(ctx, i, options.max)),
    ...(options.usage ? [el('td', { class: 'usage-cell' }, options.usage)] : []),
    el('td', { class: 'tools-cell' }, box),
  );
  options.tools(row, box);
  if (description) {
    const key = `${i.name}\n${i.note}`;
    const toggle = el('button', { type: 'button', class: 'loot-description-toggle' }, gradedItemName(i, grade, INVENTORY_ITEM_ICONS[i.type]));
    name.replaceChildren(toggle);
    row.classList.add('loot-expandable');
    const paint = () => {
      const expanded = ctx.state.expandedDescriptions.has(key);
      description.hidden = !expanded;
      toggle.setAttribute('aria-expanded', String(expanded));
      toggle.setAttribute('aria-label', `${expanded ? 'Hide' : 'Show'} ${i.name}'s description (${grade.label})`);
    };
    const expand = () => {
      if (ctx.state.expandedDescriptions.has(key)) ctx.state.expandedDescriptions.delete(key);
      else ctx.state.expandedDescriptions.add(key);
      paint();
    };
    toggle.addEventListener('click', expand);
    row.addEventListener('click', event => {
      if ((event.target as Element).closest('button, input, select, textarea, a, [role="button"]')) return;
      expand();
    });
    paint();
  }
  return row;
}

/** The Loot table around its rows: Item, Quantity, the optional Usage column and Tools. */
export function lootTable(rows: HTMLElement[], usage: boolean): HTMLElement {
  return el('table', { class: 't inventory-table loot-table' },
    el('thead', {}, el('tr', {}, el('th', {}, sharedText('sheet.loot.column.item')), el('th', {}, sharedText('sheet.loot.column.quantity')),
      ...(usage ? [el('th', { class: 'usage-cell' }, sharedText('sheet.loot.column.usage'))] : []),
      el('th', { class: 'tools-cell' }, sharedText('sheet.loot.column.tools')))),
    el('tbody', {}, ...rows));
}

/** A carried weapon or armor piece. */
export type CarriedGear = { category: 'weapon'; item: Weapon } | { category: 'armor'; item: Armor };

/**
 * A carried equipment row: the tier-graded name with its badges and `extra` content below them (attachments), the
 * feature, and the last cell's controls; `tools` adds the tools to that cell's `.inventory-controls` box.
 */
export function carriedGearRow(gear: CarriedGear, extra: HTMLElement[], controls: HTMLElement[], tools?: (box: HTMLElement) => void): HTMLElement {
  const { item } = gear;
  const box = el('div', { class: 'inventory-controls' }, ...controls);
  const row = el('tr', {},
    el('td', {}, el('b', {}, gradedItemName(item, tierGrade(item.tier))), gear.category === 'weapon' ? weaponBadges(gear.item) : armorBadges(gear.item), ...extra),
    featureCell(item.feature),
    el('td', { class: 'controls-cell' }, box));
  tools?.(box);
  return row;
}

/** The carried equipment table around its rows: Name, Feature and the last column (`last`: its heading). */
export function gearTable(rows: HTMLElement[], last: string): HTMLElement {
  return el('table', { class: 't inventory-table equipment-table' },
    el('thead', {}, el('tr', {}, el('th', {}, sharedText('sheet.equip.column.name')), el('th', {}, sharedText('sheet.equip.column.feature')),
      el('th', { class: 'controls-cell' }, last))),
    el('tbody', {}, ...rows));
}

export function featureCell(f?: { name: string; text: string }): HTMLElement {
  return f ? el('td', {}, el('b', {}, f.name), ' ', el('span', { class: 'muted' }, ...inline(f.text))) : el('td', { class: 'muted' }, '-');
}
