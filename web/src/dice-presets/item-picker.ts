// The item search dialog of the preset editor: a search field over the compendium's weapons, armor, items and consumables
// (`GET /api/dice-presets/items`), a list of the matches to choose one from, and Cancel and Add. Double-clicking a match or
// Enter adds the chosen one.
import { CANCEL_LABEL, button, el, openDialog } from '../core/dom';

/** An item a side may name, with its compendium category (`weapons`, `armor`, `items`, `consumables`). */
export interface PresetItemChoice { name: string; category: string }

const CATEGORY_LABELS: Readonly<Record<string, string>> = { weapons: 'Weapon', armor: 'Armor', items: 'Item', consumables: 'Consumable' };
/** The most matches listed at once; typing narrows them. */
const MAX_SHOWN = 200;

/** Asks for an item, starting with `current` searched and chosen; resolves with its name, or null when cancelled. */
export function pickItem(items: readonly PresetItemChoice[], current = ''): Promise<string | null> {
  return new Promise(resolve => {
    let chosen: string | null = items.find(item => item.name.toLowerCase() === current.trim().toLowerCase())?.name ?? null;
    let result: string | null = null;
    const search = el('input', { type: 'search', placeholder: 'Search weapons, armor, items and consumables', value: chosen ?? '',
      ariaLabel: 'Search items' });
    const list = el('div', { class: 'preset-item-results', role: 'listbox', ariaLabel: 'Items' });
    const cancel = button(CANCEL_LABEL, () => dialog.close());
    const add = button('Add', () => { result = chosen; dialog.close(); }, { class: 'primary' });
    const render = () => {
      const query = search.value.trim().toLowerCase();
      const matches = items.filter(item => !query || item.name.toLowerCase().includes(query));
      if (!matches.some(item => item.name === chosen)) chosen = matches[0]?.name ?? null;
      add.disabled = !chosen;
      list.replaceChildren(...matches.slice(0, MAX_SHOWN).map(item => {
        const row = el('button', { type: 'button', class: `preset-item-result${item.name === chosen ? ' selected' : ''}`, role: 'option' },
          el('span', {}, item.name), el('small', {}, CATEGORY_LABELS[item.category] ?? item.category));
        row.setAttribute('aria-selected', String(item.name === chosen));
        row.addEventListener('click', () => { chosen = item.name; render(); });
        row.addEventListener('dblclick', () => { chosen = item.name; add.click(); });
        return row;
      }), ...matches.length ? [] : [el('p', { class: 'tool-hint' }, 'No item matches.')]);
      list.querySelector('.selected')?.scrollIntoView({ block: 'nearest' });
    };
    search.addEventListener('input', render);
    const dialog = openDialog({ class: 'inventory-picker preset-item-picker', title: 'Choose an item', body: [search, list],
      actions: [cancel, add], cancel, primary: add, restoreFocus: true, onClose: () => resolve(result) });
    render();
    search.focus();
    search.select();
  });
}
