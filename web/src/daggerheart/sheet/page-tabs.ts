// The tab bar and the page the selected tab shows.
import { el } from '../../core/dom';
import { sharedText } from '../text-catalog';
import { isTransformationEffect, transformationLabel } from '../engine';
import { companionRules } from '../companion';
import { dicePoolEffectKeys, isPoolDie } from '../dice-pool-views';
import { type Page, type SheetCtx } from './context';
import { equipPage } from './pages/equipment';
import { lootPage } from './pages/loot';
import { cardsPage } from './pages/cards';
import { charPage } from './pages/character';
import { companionPage } from './pages/companion';
import { beastformPage } from './pages/beastform';
import { effectsPage } from './pages/effects';
import { bgPage } from './pages/background';

const PAGES: Array<[Page, string]> = [
  ['char', 'sheet.tab.character'], ['companion', 'sheet.tab.companion'], ['beastform', 'sheet.tab.beastform'], ['cards', 'sheet.tab.cards'], ['equip', 'sheet.tab.equipment'], ['loot', 'sheet.tab.loot'], ['bg', 'sheet.tab.background'], ['effects', 'sheet.tab.effects'],
];

export function tabs(ctx: SheetCtx): HTMLElement {
  const { c } = ctx;
  const nav = el('nav', { class: 'tabs' });
  nav.setAttribute('role', 'tablist');
  for (const [id, label] of PAGES) {
    if (id === 'companion' && !companionRules(c)) continue;
    // The transformation page is named by its form's label.
    if (id === 'beastform' && !c.effects.some(isTransformationEffect)) continue;
    const poolKeys = dicePoolEffectKeys(c);
    const effectCount = c.effects.filter(e => !isPoolDie(e, poolKeys)).length;
    const count = id === 'effects' && effectCount ? ` (${effectCount})` : '';
    const b = el('button', { class: 'tab', type: 'button' }, (id === 'beastform' ? transformationLabel(c)! : sharedText(label)) + count);
    b.setAttribute('role', 'tab');
    b.setAttribute('aria-selected', String(id === ctx.state.page));
    b.addEventListener('click', () => { ctx.state.page = id; ctx.render(false); });
    nav.append(b);
  }
  return nav;
}

export function pages(ctx: SheetCtx): HTMLElement {
  const { c } = ctx;
  const wrap = el('div', { class: 'pages' });
  // Dragover fires continuously while dragging, so scroll when the pointer is near the top or bottom edge.
  wrap.addEventListener('dragover', (e) => {
    const r = wrap.getBoundingClientRect();
    const zone = Math.min(70, r.height / 4);
    if (e.clientY < r.top + zone) wrap.scrollTop -= Math.ceil((r.top + zone - e.clientY) / 4);
    else if (e.clientY > r.bottom - zone) wrap.scrollTop += Math.ceil((e.clientY - (r.bottom - zone)) / 4);
  });
  if (ctx.state.page === 'beastform' && !c.effects.some(isTransformationEffect)) ctx.state.page = 'char';
  if (ctx.state.page === 'companion' && !companionRules(c)) ctx.state.page = 'char';
  wrap.append(ctx.state.page === 'char' ? charPage(ctx) : ctx.state.page === 'companion' ? companionPage(ctx) : ctx.state.page === 'beastform' ? beastformPage(ctx) : ctx.state.page === 'effects' ? effectsPage(ctx) : ctx.state.page === 'equip' ? equipPage(ctx) : ctx.state.page === 'loot' ? lootPage(ctx) : ctx.state.page === 'cards' ? cardsPage(ctx) : bgPage(ctx));
  return wrap;
}
