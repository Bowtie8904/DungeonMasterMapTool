// The Domain Cards page: loadout and vault as cards or a list, with search, drag and drop, and the cards' Spellcast
// rolls and automation; also the domain card blocks Quick Access shows.
import { el, setDisabledReason } from '../../../core/dom';
import { sharedText } from '../../text-catalog';
import type { CharacterSheet } from '../../data';
import { DomainCard, Spell } from '../../data';
import { asksSpellcastRoll, derivedStats } from '../../engine';
import { domainCastBlocker } from '../../druid';
import { rollSourceFor } from '../../roll-source';
import { isAutomation } from '../../../automation/schema';
import { rich } from '../../rich';
import { iconButton } from '../../../icons';
import { copiedCardAvailable } from '../../copycat';
import type { DomainCardView } from '../../../api';
import { favoriteKey } from '../../quick-access';
import { spellcastCounterBlocker } from '../../automation/dispatch';
import type { SheetCtx } from '../context';
import { tag } from '../widgets';
import { deleteCardButton, favoriteButton, share } from '../sharing';
import { quickDescription, quickEntry } from '../quick-entry';
import { applyReadOnlyControls } from '../edit-controls';
import { actionRow, spellcastDifficulty, hidesProseControls } from '../automation-rows';
import { textMatches } from '../search';

const CARD_DRAG = 'application/x-dmmt-domain-card';

/** Why a card's Spellcast roll button is disabled: the card is in the vault, the character is transformed, or its counter is spent. */
function spellcastBlocker(c: CharacterSheet, loadout: boolean, automation: object | undefined): string | undefined {
  if (!loadout) return sharedText('sheet.cards.vaultBlocked');
  return domainCastBlocker(c) ?? spellcastCounterBlocker(c, automation) ?? undefined;
}

/** A grimoire spell: its own text, Spellcast roll and automation buttons, independent of the other spells. */
export function spellBlock(ctx: SheetCtx, d: DomainCard, s: Spell, loadout: boolean, cardKey = `card:${d.name}`, quick = false, introduction = ''): HTMLElement {
  const { c } = ctx;
  const acts = el('div', { class: 'act' });
  if (d.spellcast && !hidesProseControls(ctx, d.automation) && !hidesProseControls(ctx, s.automation)
    && asksSpellcastRoll(`${introduction}\n\n${s.text}`)) {
    const sp = el('button', { class: 'small primary', type: 'button' }, sharedText('sheet.cards.spellcast'));
    // A card in the vault, a transformation form and a used-up automation Spellcast counter block the roll.
    setDisabledReason(sp, spellcastBlocker(c, loadout, s.automation));
    sp.addEventListener('click', () => ctx.rolls.duality(sharedText('sheet.cards.spellcastRoll', { trait: d.spellcast!, name: s.name }).slice(0, 80), d.spellcast!, ['spellcast', `trait:${d.spellcast}`, cardKey, cardKey.startsWith('card:Copycat/') ? `${cardKey}/${s.name}` : `card:${s.name}`], undefined, rollSourceFor(c, `${cardKey}/${s.name}`), spellcastDifficulty(ctx, s.automation)));
    acts.append(sp);
  }
  if (loadout) {
    const actions = actionRow(ctx, `${cardKey}/${s.name}`, s.automation, s.name);
    if (actions) acts.append(actions);
  }
  const description = quick ? quickDescription(ctx, `${cardKey}/${s.name}`, s.name, [rich(s.text)]) : undefined;
  return el('div', { class: 'dspell' }, ...(description ? [description.toggle, description.text] : [el('span', { class: 'sn' }, s.name), rich(s.text)]), ...(acts.childElementCount ? [acts] : []));
}

export function dcard(ctx: SheetCtx, d: DomainCard, loadout: boolean, embedded = false, quick = false): HTMLElement {
  const { c } = ctx;
  const cardKey = embedded ? `card:Copycat/${d.name}` : `card:${d.name}`;
  const acts = el('div', { class: 'act' });
  const spells = d.spells?.length ? d.spells : null;
  const paragraphs = spells ? d.text.split(/\n\s*\n/) : [];
  const firstSpell = paragraphs.findIndex(paragraph => spells?.some(spell => paragraph.includes(spell.name)));
  const introduction = spells ? (firstSpell < 0 ? d.text : paragraphs.slice(0, firstSpell).join('\n\n')).trim() : '';
  if (!spells && d.spellcast && !hidesProseControls(ctx, d.automation)
    && asksSpellcastRoll(d.text)) {
    const sp = el('button', { class: 'small primary', type: 'button' }, sharedText('sheet.cards.spellcast'));
    setDisabledReason(sp, spellcastBlocker(c, loadout, d.automation));
    sp.addEventListener('click', () => ctx.rolls.duality(sharedText('sheet.cards.spellcastRoll', { trait: d.spellcast!, name: d.name }).slice(0, 80), d.spellcast!, ['spellcast', `trait:${d.spellcast}`, cardKey], undefined, rollSourceFor(c, cardKey), spellcastDifficulty(ctx, d.automation)));
    acts.append(sp);
  }
  // A grimoire's own rules (Tempest's three casts, with the prose Spellcast buttons of its spells hidden) render on
  // the card; a grimoire without automation keeps only its spells' controls.
  if (loadout && (!spells || isAutomation(d.automation))) {
    const actions = actionRow(ctx, cardKey, d.automation, d.name);
    if (actions) acts.append(actions);
  }
  if (quick) {
    const copied = d.borrowedCard ? [
      el('p', { class: 'muted' }, sharedText(copiedCardAvailable(d) ? 'sheet.cards.copied' : 'sheet.cards.copiedUnavailable', { actor: d.borrowedCard.sourceActorName })),
      ...(copiedCardAvailable(d) ? [dcard(ctx, d.borrowedCard.card, loadout, true, true)] : []),
    ] : [];
    const description = [rich(d.text)];
    const controls = [acts, ...(spells ? spells.map(s => spellBlock(ctx, d, s, loadout, cardKey, true, introduction)) : []), ...copied];
    if (embedded) {
      const { toggle, text } = quickDescription(ctx, cardKey, d.name, description);
      return el('div', { class: 'dspell' }, toggle, text, ...controls);
    }
    return quickEntry(ctx, 'domain', d, sharedText('sheet.cards.meta', { level: d.level, domain: d.domain, type: d.type }), description, controls);
  }
  if (embedded) {
    return el('div', { class: 'dspell copycat-borrowed' }, el('div', { class: 'hd' }, sharedText('sheet.cards.meta', { level: d.level, domain: d.domain, type: d.type })),
      el('span', { class: 'sn' }, d.name), ...(spells ? [...(introduction ? [rich(introduction)] : []), ...spells.map(s => spellBlock(ctx, d, s, loadout, cardKey, false, introduction))] : [rich(d.text)]), acts);
  }
  const move = () => {
    if (c.testingCharacter || d.permanentlyVaulted) return;
    if (loadout) { c.loadout.splice(c.loadout.indexOf(d), 1); c.vault.push(d); }
    else if (c.loadout.length < derivedStats(c).loadoutMax) { c.vault.splice(c.vault.indexOf(d), 1); c.loadout.push(d); }
    ctx.render();
  };
  let control: HTMLElement;
  if (d.permanentlyVaulted) control = tag(sharedText(c.testingCharacter ? 'sheet.cards.permanentlyUsedTesting' : 'sheet.cards.permanentlyVaulted'));
  else if (loadout) control = c.testingCharacter ? tag(sharedText('sheet.cards.alwaysActive')) : cardMenu(sharedText('sheet.cards.moveToVault'), move);
  else {
    control = el('button', { class: 'small', type: 'button' }, sharedText('sheet.cards.recall', { recall: d.recall }));
    control.addEventListener('click', move);
    acts.append(control);
  }
  if (!loadout && d.permanentlyVaulted) acts.append(control);
  const hd = el('div', { class: 'hd' }, el('span', { class: 'lv' }, String(d.level)), el('span', { class: 'dm' }, d.domain), el('span', { class: 'rc' }, `\u26A1 ${d.recall}`), ...(loadout ? [control] : []));
  const copied = d.borrowedCard ? [
    el('p', { class: 'muted' }, sharedText(copiedCardAvailable(d) ? 'sheet.cards.copied' : 'sheet.cards.copiedUnavailable', { actor: d.borrowedCard.sourceActorName })),
    ...(copiedCardAvailable(d) ? [dcard(ctx, d.borrowedCard.card, loadout, true)] : []),
  ] : [];
  const node = share(ctx, el('div', { class: 'dcard' }, hd, el('span', { class: 'ty' }, d.type), el('span', { class: 'nm' }, d.name), ...(spells ? [...(introduction ? [rich(introduction)] : []), ...spells.map(s => spellBlock(ctx, d, s, loadout, cardKey, false, introduction))] : [rich(d.text)]), acts, ...copied), { category: 'domain', item: d });
  return draggableCard(ctx, node, d, loadout);
}

export function draggableCard(ctx: SheetCtx, node: HTMLElement, d: DomainCard, loadout: boolean): HTMLElement {
  const { c, opts } = ctx;
  node.draggable = !c.testingCharacter && !d.permanentlyVaulted && !opts.readOnly?.();
  node.classList.add('inventory-draggable');
  node.addEventListener('dragstart', (e) => {
    ctx.state.draggedCard = { card: d, fromLoadout: loadout };
    if (e.dataTransfer) { e.dataTransfer.effectAllowed = 'copyMove'; e.dataTransfer.setData(CARD_DRAG, d.name); }
  });
  node.addEventListener('dragend', () => { ctx.state.draggedCard = null; });
  return node;
}

export function cardMenu(label: string, action: () => void): HTMLElement {
  const wrap = el('div', { class: 'card-menu' });
  const toggle = el('button', { class: 'card-menu-btn', type: 'button', title: 'Card actions', ariaLabel: 'Card actions', ariaHasPopup: 'menu' }, '\u22EE');
  const list = el('div', { class: 'card-menu-list', role: 'menu' });
  list.hidden = true;
  const item = el('button', { type: 'button', role: 'menuitem' }, label);
  const close = () => { list.hidden = true; document.removeEventListener('pointerdown', outside, true); };
  const outside = (e: Event) => { if (!wrap.contains(e.target as Node)) close(); };
  toggle.addEventListener('click', () => {
    if (!list.hidden) { close(); return; }
    list.hidden = false;
    document.addEventListener('pointerdown', outside, true);
  });
  item.addEventListener('click', () => { close(); action(); });
  list.append(item);
  wrap.append(toggle, list);
  return wrap;
}

/** Accepts dragged domain cards that currently live in the opposite zone and moves them into `toLoadout`. */
export function cardDropTarget(ctx: SheetCtx, node: HTMLElement, toLoadout: boolean): HTMLElement {
  const { c } = ctx;
  const accepts = () => !c.testingCharacter && !!ctx.state.draggedCard && !ctx.state.draggedCard.card.permanentlyVaulted
    && ctx.state.draggedCard.fromLoadout !== toLoadout && (!toLoadout || c.loadout.length < derivedStats(c).loadoutMax);
  node.addEventListener('dragover', (e) => {
    if (!accepts()) return;
    e.preventDefault();
    if (e.dataTransfer) e.dataTransfer.dropEffect = 'move';
    node.classList.add('drop-active');
  });
  node.addEventListener('dragleave', (e) => {
    if (!node.contains(e.relatedTarget as Node | null)) node.classList.remove('drop-active');
  });
  node.addEventListener('drop', (e) => {
    node.classList.remove('drop-active');
    if (!accepts()) return;
    e.preventDefault();
    const d = ctx.state.draggedCard!.card;
    ctx.state.draggedCard = null;
    const [from, to] = toLoadout ? [c.vault, c.loadout] : [c.loadout, c.vault];
    const i = from.indexOf(d);
    if (i < 0) return;
    from.splice(i, 1);
    to.push(d);
    ctx.render();
  });
  return node;
}

export function updateCardPage(ctx: SheetCtx): void {
  const { opts } = ctx;
  if (ctx.state.page !== 'cards' || !ctx.state.cardPage) return;
  ctx.layout.observer.disconnect();
  ctx.state.cardPage.replaceChildren(...cardPageContents(ctx));
  if (opts.readOnly?.()) applyReadOnlyControls(ctx);
  ctx.root.querySelectorAll<HTMLElement>('.cards, .cards > .dcard').forEach(node => ctx.layout.observer.observe(node));
  ctx.layout.cards();
}

export function cardViewSwitch(ctx: SheetCtx, current = ctx.state.cardState.view, pending = ctx.state.cardState.pending, label = 'Domain card view', onSelect?: (view: DomainCardView) => void): HTMLElement {
  const { opts } = ctx;
  const buttons = (['card', 'list'] as DomainCardView[]).map(view => {
    const button = iconButton(view === 'card' ? 'cards' : 'list', view === 'card' ? 'Card view' : 'List view', () => {
      if (view === current || pending) return;
      if (onSelect) onSelect(view);
      else if (opts.cardPreferences) void opts.cardPreferences.save(view);
      else { ctx.state.cardState = { ...ctx.state.cardState, view }; updateCardPage(ctx); }
    });
    button.setAttribute('aria-pressed', String(current === view));
    button.disabled = pending;
    return button;
  });
  return el('span', { class: 'card-view-switch', role: 'group', ariaLabel: label }, ...buttons);
}

export function cardListRow(ctx: SheetCtx, d: DomainCard, loadout: boolean): HTMLElement {
  const { c, opts } = ctx;
  const key = favoriteKey('domain', d);
  const details = el('details', { class: 'domain-list-row', open: ctx.state.expandedCards.has(key) });
  const move = () => {
    if (c.testingCharacter || d.permanentlyVaulted || opts.readOnly?.()) return;
    if (loadout) { c.loadout.splice(c.loadout.indexOf(d), 1); c.vault.push(d); }
    else if (c.loadout.length < derivedStats(c).loadoutMax) { c.vault.splice(c.vault.indexOf(d), 1); c.loadout.push(d); }
    ctx.render();
  };
  const menu = d.permanentlyVaulted ? tag(sharedText(c.testingCharacter ? 'sheet.cards.permanentlyUsed' : 'sheet.cards.permanentlyVaulted'))
    : c.testingCharacter ? el('span', { class: 'list-menu' }) : cardMenu(
    loadout ? sharedText('sheet.cards.moveToVault') : sharedText('sheet.cards.recall', { recall: d.recall }), move);
  const chat = el('span', { class: 'list-chat' }, favoriteButton(ctx, 'domain', d));
  if (opts.onShare) {
    const button = iconButton('chat', `Post ${d.name} to chat`, () => opts.onShare!({ category: 'domain', item: d }));
    button.classList.add('share-icon');
    chat.append(button);
  }
  if (ctx.canEdit()) chat.append(deleteCardButton(ctx, d));
  const summary = draggableCard(ctx, el('summary', { class: 'domain-list-summary', title: `Expand or collapse ${d.name}` },
    el('span', { class: 'list-level', title: sharedText('sheet.cards.levelTitle') }, String(d.level)),
    el('span', { class: 'list-name' }, d.name),
    el('span', { class: 'list-domain' }, d.domain),
    el('span', { class: 'list-recall', title: sharedText('sheet.cards.recallTitle'), ariaLabel: sharedText('sheet.cards.recallAria', { recall: d.recall }) }, `\u26A1 ${d.recall}`),
    menu, chat), d, loadout);
  summary.addEventListener('click', event => {
    if ((event.target as Element).closest('button, .card-menu-list')) event.preventDefault();
  });
  details.addEventListener('toggle', () => {
    if (details.open) ctx.state.expandedCards.add(key);
    else ctx.state.expandedCards.delete(key);
  });
  details.append(summary, dcard(ctx, d, loadout));
  return details;
}

export function cardMatches(d: DomainCard, q: string): boolean {
  return textMatches(`${d.name} ${d.domain} ${d.type} ${d.text}`, q);
}

/** Card panel with a header search box; filtering toggles visibility in place so typing is not interrupted by a re-render. */
export function cardZone(ctx: SheetCtx, key: 'loadout' | 'vault', title: string, info: string, cards: DomainCard[], extras: HTMLElement[]): HTMLElement {
  const nodes = [...cards].sort((a, b) => a.level - b.level).map((d) => ({
    d, node: ctx.state.cardState.view === 'list' ? cardListRow(ctx, d, key === 'loadout') : dcard(ctx, d, key === 'loadout'),
  }));
  const search = el('input', { type: 'search', placeholder: 'Search name, domain, text', value: ctx.state.cardQuery[key], ariaLabel: `Search ${title.toLowerCase()} cards` });
  search.style.width = '190px';
  const grid = el('div', { class: `cards${ctx.state.cardState.view === 'list' ? ' cards-list' : ''}` }, ...nodes.map((n) => n.node), ...extras);
  const none = el('p', { class: 'muted', style: 'font-size:12px;margin:6px 0 0' }, 'No cards match the search.');
  const apply = () => {
    const q = search.value.trim();
    ctx.state.cardQuery[key] = search.value;
    let shown = 0;
    for (const { d, node } of nodes) { const ok = !q || cardMatches(d, q); node.hidden = !ok; if (ok) shown++; }
    for (const x of extras) x.hidden = !!q;
    none.hidden = !q || shown > 0 || nodes.length === 0;
    ctx.layout.cards();
  };
  search.addEventListener('input', apply);
  apply();
  return el('div', { class: 'card drop-zone' }, el('h3', { class: 'card-zone-header' }, title,
    el('span', { class: 'right muted' }, search, info, ...(key === 'loadout' ? [cardViewSwitch(ctx)] : []))), grid, none);
}

export function cardPageContents(ctx: SheetCtx): HTMLElement[] {
  const { c } = ctx;
  const error = el('p', { class: 'error card-view-error', role: 'alert' }, ctx.state.cardState.error);
  error.hidden = !ctx.state.cardState.error;
  if (c.testingCharacter) return [error, cardZone(ctx, 'loadout', sharedText('sheet.cards.testingLoadout'), sharedText('sheet.cards.testingCount', { count: c.loadout.length }), c.loadout, [])];
  const max = derivedStats(c).loadoutMax;
  const empties = Array.from({ length: Math.max(0, max - c.loadout.length) }, () => el('div', { class: 'dcard empty' }, sharedText('sheet.cards.emptySlot')));
  return [
    error,
    cardDropTarget(ctx, cardZone(ctx, 'loadout', sharedText('sheet.cards.loadout'), sharedText('sheet.cards.loadoutCount', { count: c.loadout.length, max }), c.loadout, empties), true),
    cardDropTarget(ctx, cardZone(ctx, 'vault', sharedText('sheet.cards.vault'), sharedText('sheet.cards.vaultInfo'), c.vault, []), false),
    el('p', { class: 'muted', style: 'font-size:12px' }, sharedText('sheet.cards.alwaysActiveNote')),
  ];
}

export function cardsPage(ctx: SheetCtx): HTMLElement {
  ctx.state.cardPage = el('div', {}, ...cardPageContents(ctx));
  return ctx.state.cardPage;
}
