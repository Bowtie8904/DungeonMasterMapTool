// Word search of the sheet's lists, and the search box of the inventory tables.
import { el } from '../../core/dom';
import type { SheetCtx } from './context';

export function inventorySearch(ctx: SheetCtx, key: 'equipment' | 'loot', rows: Array<{ node: HTMLElement; text: string }>): { input: HTMLInputElement; none: HTMLElement } {
  const input = el('input', { type: 'search', class: 'inventory-search', placeholder: 'Search name, description', value: ctx.state.inventoryQuery[key], ariaLabel: key === 'loot' ? 'Search inventory' : 'Search carried equipment' });
  const none = el('p', { class: 'muted' }, 'No items match the search.');
  const apply = () => {
    ctx.state.inventoryQuery[key] = input.value;
    rows.forEach(({ node, text }) => { node.hidden = !textMatches(text, input.value); });
    none.hidden = !input.value.trim() || rows.some(({ node }) => !node.hidden);
  };
  input.addEventListener('input', apply);
  apply();
  return { input, none };
}

export function textMatches(text: string, q: string): boolean {
  const words = q.toLowerCase().split(/\s+/).filter(Boolean);
  const hay = text.toLowerCase();
  return words.every((w) => hay.includes(w));
}
