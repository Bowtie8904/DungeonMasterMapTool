// The Quick Access panel: the player's favorite weapons, domain cards, features and items, with their controls.
import { el } from '../../core/dom';
import { sharedText } from '../text-catalog';
import { withDerivedValues } from '../engine';
import { quickAccessEntries } from '../quick-access';
import type { SheetCtx } from './context';
import { quickEntry } from './quick-entry';
import { weaponSlot } from './pages/equipment';
import { itemActions } from './pages/loot';
import { dcard } from './pages/cards';
import { characterFeatureCard } from './pages/character';

export function quickAccess(ctx: SheetCtx): HTMLElement {
  const { c } = ctx;
  return withDerivedValues(c, () => buildQuickAccess(ctx));
}

export function buildQuickAccess(ctx: SheetCtx): HTMLElement {
  const { c, opts } = ctx;
  const entries = quickAccessEntries(c);
  const sections: HTMLElement[] = [];
  const section = (name: string, rows: HTMLElement[]) => {
    if (rows.length) sections.push(el('section', { class: 'quick-section', ariaLabel: name }, el('h3', {}, name), ...rows));
  };
  section(sharedText('sheet.quick.weapons'), entries.weapons.map(w => weaponSlot(ctx, w, true)));
  section(sharedText('sheet.quick.cards'), entries.cards.map(d => dcard(ctx, d, true, false, true)));
  section(sharedText('sheet.quick.features'), entries.features.map(({ feature, children }) => characterFeatureCard(ctx, feature, children, true)));
  section(sharedText('sheet.quick.items'), entries.items.map(i => quickEntry(ctx, 'item', i, `${i.type} \u00b7 \u00d7${i.qty}`,
    [el('p', {}, i.note || sharedText('sheet.quick.noDescription'))], [itemActions(ctx, i, true)])));
  const content = el('div', { class: 'quick-content' }, ...(sections.length ? sections : [
    el('p', { class: 'muted' }, sharedText('sheet.quick.empty')),
  ]));
  if (opts.readOnly?.()) {
    content.querySelectorAll<HTMLInputElement | HTMLButtonElement | HTMLSelectElement>('button, input, select').forEach(control => {
      if (!control.matches('.quick-description-toggle')) control.disabled = true;
    });
  }
  return content;
}
