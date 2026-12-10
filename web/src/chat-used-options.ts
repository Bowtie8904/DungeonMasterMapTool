// The roll options used on a roll, listed on its chat card between the roll and its action buttons: one row per option with
// its name and its cost pills at the right (texts.json `chat.roll.used.*`), hovering a row shows its source.
import { el } from './core/dom';
import { asObject } from './core/util/json';
import type { RollMessage, RollSource, UsedRollOption, UsedRollOptionCost } from './protocol';
import { sharedPlural, sharedText } from './daggerheart/text-catalog';

/** A used option's cost pill text. */
export function usedOptionCostText(cost: UsedRollOptionCost): string {
  if (cost.kind === 'item') return cost.left > 0 ? sharedText('chat.roll.used.cost.item', { amount: cost.amount, left: cost.left })
    : sharedText('chat.roll.used.cost.itemLast', { amount: cost.amount });
  if (cost.kind === 'resource') return sharedText('chat.roll.used.cost.resource', { amount: cost.amount, resource: cost.label });
  return sharedPlural(`chat.roll.used.cost.${cost.kind}`, cost.amount, { amount: cost.amount });
}

function validCost(cost: unknown): cost is UsedRollOptionCost {
  const c = asObject(cost);
  if (!c || typeof c.amount !== 'number' || !Number.isFinite(c.amount)) return false;
  return c.kind === 'hope' || c.kind === 'stress' || c.kind === 'armor' || (c.kind === 'item' && typeof c.left === 'number')
    || (c.kind === 'resource' && typeof c.label === 'string');
}

/**
 * The used options of a roll card (`preview` adds the source preview to a row, chat.ts `sourcePreview`). None for a secret
 * roll or a roll without used options.
 */
export function usedOptionsView(m: RollMessage, preview: (row: HTMLElement, source: RollSource) => HTMLElement): HTMLElement | null {
  if (m.secret === true || !Array.isArray(m.usedOptions)) return null;
  const options = m.usedOptions.filter((o): o is UsedRollOption => !!asObject(o) && typeof o.name === 'string' && !!o.name.trim());
  if (!options.length) return null;
  const list = el('div', { class: 'roll-used' }, ...options.map(option => {
    const costs = (Array.isArray(option.costs) ? option.costs : []).filter(validCost);
    const row = el('div', { class: 'roll-used-option' }, el('span', { class: 'roll-used-name' }, option.name),
      ...costs.length ? [el('span', { class: 'roll-used-costs' },
        ...costs.map(cost => el('span', { class: `roll-used-cost ${cost.kind}` }, usedOptionCostText(cost))))] : []);
    if (option.rollSource) preview(row, option.rollSource);
    // Read as "name, cost, cost" (the preview's label would run the name and the pills together).
    const label = [option.name, ...costs.map(usedOptionCostText)].join(', ');
    row.setAttribute('aria-label', option.rollSource ? `${label}. Source: ${option.rollSource.name}` : label);
    return row;
  }));
  list.setAttribute('aria-label', sharedText('chat.roll.used.label'));
  return list;
}
