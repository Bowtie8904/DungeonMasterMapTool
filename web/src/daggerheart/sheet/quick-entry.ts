// A Quick Access entry: its name (which expands its description), favorite star, meta line and controls.
import { el } from '../../core/dom';
import { favoriteKey, type FavoriteCategory } from '../quick-access';
import type { SheetCtx } from './context';
import { favoriteButton } from './sharing';

export function quickEntry(ctx: SheetCtx, category: FavoriteCategory, item: { name: string; source?: string }, meta: Node | string, description: Node[], controls: Node[]): HTMLElement {
  const key = favoriteKey(category, item);
  const { toggle, text } = quickDescription(ctx, key, item.name, description);
  const row = el('article', { class: 'quick-entry' },
    el('div', { class: 'quick-entry-heading' }, toggle, favoriteButton(ctx, category, item)),
    el('div', { class: 'quick-meta muted' }, meta), text, ...controls);
  row.dataset.quickKey = key;
  return row;
}

export function quickDescription(ctx: SheetCtx, key: string, name: string, description: Node[]): { toggle: HTMLButtonElement; text: HTMLElement } {
  const text = el('div', { class: 'quick-description' }, ...description);
  const toggle = el('button', { type: 'button', class: 'quick-description-toggle' }, name);
  if (!text.textContent?.trim()) {
    text.hidden = true;
    toggle.disabled = true;
    toggle.classList.add('no-description');
    return { toggle, text };
  }
  const paint = () => {
    text.hidden = !ctx.state.expandedQuickDescriptions.has(key);
    toggle.setAttribute('aria-expanded', String(!text.hidden));
    toggle.title = `${text.hidden ? 'Show' : 'Hide'} ${name}'s description`;
  };
  toggle.addEventListener('click', () => {
    if (ctx.state.expandedQuickDescriptions.has(key)) ctx.state.expandedQuickDescriptions.delete(key);
    else ctx.state.expandedQuickDescriptions.add(key);
    paint();
  });
  paint();
  return { toggle, text };
}
