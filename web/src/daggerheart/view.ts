// The Daggerheart character sheet: renderSheetView builds a sheet for a character and keeps it current. The parts of the
// sheet live in ./sheet (see docs/ARCHITECTURE.md, "Browser client"); this module creates the sheet's SheetCtx, connects
// it to the host's options and bus, and rebuilds the page on every render.
import { el } from '../core/dom';
import { rollLocal, syncDerived, withDerivedValues, isTransformationEffect, transformationLabel } from './engine';
import { syncPairedEquipment } from './compendium';
import { assignInstanceIds, hasUnassignedV2Row } from './automation-state';
import { resolveBonded, companionRules } from './companion';
import { sharedText } from './text-catalog';
import { formatActionReport } from './action-summary';
import { takeLifecycleReports } from '../automation-v2/lifecycle';
import { v2AllyDamageReactions, v2Claim, v2FollowUp, v2RestRerolls, v2WatchRules, type V2SheetOptions } from './v2-sheet';
import { initialViewState, sheetReady, type SheetCtx, type Page } from './sheet/context';
import { SheetLayout, sizeBackgroundArea } from './sheet/layout';
import { SheetRolls } from './sheet/rolls';
import { SheetDialogs } from './sheet/dialogs';
import type { SheetCore, SheetViewOptions } from './sheet/options';
import { applyReadOnlyControls, editSwitch } from './sheet/edit-controls';
import { ancestryBanner, header, startBanner } from './sheet/header';
import { miniStrip, traits } from './sheet/vitals';
import { updateCardPage, cardsPage, dcard } from './sheet/pages/cards';
import { dicePoolEffectKeys, isPoolDie } from './dice-pool-v2';
import { equipPage, weaponSlot } from './sheet/pages/equipment';
import { lootPage, itemActions } from './sheet/pages/loot';
import { charPage, characterFeatureCard } from './sheet/pages/character';
import { companionPage } from './sheet/pages/companion';
import { beastformPage } from './sheet/pages/beastform';
import { effectsPage } from './sheet/pages/effects';
import { bgPage } from './sheet/pages/background';
import { quickAccessEntries } from './quick-access';
import { quickEntry } from './sheet/quick-entry';

export { SheetBus, type RollRequest, type RollUpdate, type WeaponDamageAction } from './sheet/sheet-bus';
export { openRollDialog, type DamageDialogHooks, type RollDialogOptions, type V2Pending } from './sheet/roll-dialog';
export type { SheetViewOptions } from './sheet/options';
export { pips } from './sheet/widgets';

export function renderSheetView(opts: SheetViewOptions): HTMLElement {
  const c = opts.character;
  const root = el('div', { class: 'dh' });
  blockReadOnlyInput(root, opts);
  const layout = new SheetLayout(root, () => opts.visible?.() !== false);
  layout.listen();
  const v2: V2SheetOptions = {
    onLog: (text, rollSource) => opts.onLog?.(text, rollSource),
    gmFear: () => opts.gmFear?.() ?? 0,
    readOnly: () => opts.readOnly?.() === true,
    ...opts.onV2Commit && { commit: opts.onV2Commit },
    ...opts.v2CommitReports && { commitReports: true },
    ...opts.v2Party && { party: opts.v2Party },
    ...opts.v2Actors && { actors: opts.v2Actors },
    ...opts.v2SelfUses && { selfUses: opts.v2SelfUses },
    rollBlocker: () => c.pendingDeathRoll ? 'Resolve pending Risk It All recovery in chat before rolling.' : undefined,
    ...opts.actorId && { actorId: opts.actorId },
  };
  const state = initialViewState();
  let previousEquipment = structuredClone({ inventory: c.inventory, activeWeapons: c.activeWeapons, carriedWeapons: c.carriedWeapons });
  // The roll and dialog helpers see the sheet through `core`, which renders through the full context.
  const core: SheetCore = { c, opts, root, v2, render: save => ctx.render(save) };
  const ctx: SheetCtx = {
    ...core, state, layout, rolls: new SheetRolls(core), dialogs: new SheetDialogs(core),
    canEdit: () => state.editMode && !opts.readOnly?.(),
    readOnly: () => opts.readOnly?.() === true,
    render: (save = true) => {
      const readOnly = opts.readOnly?.() === true;
      previousEquipment = prepareRender(ctx, previousEquipment, readOnly);
      const ready = sheetReady(c);
      if (opts.visible?.() === false) renderHidden(ctx, ready, readOnly, save);
      else renderPage(ctx, ready, readOnly, save);
    },
  };
  // A v2 help rule's button opens the core Help an Ally dialog with it selected.
  v2.helpAlly = choice => { void ctx.dialogs.help(choice).catch((e: Error) => opts.onLog?.(`Could not open Help an Ally: ${e.message}`)); };
  // A v2 death-move action opens the core death-move dialog with its move chosen.
  v2.deathMove = move => ctx.dialogs.death(move);
  opts.v2WatchSaves?.(previous => { void v2WatchRules(c, v2, previous).catch(error => console.warn('Watch rules:', error)); });
  ctx.rolls.connect();
  if (opts.bus) connectBus(ctx, opts.bus);
  for (const ev of ['click', 'input', 'change']) root.addEventListener(ev, event => {
    const target = event.target as Element;
    if (target.closest('.tabs, .card-view-switch, .feature-search, .sheet-edit-control')
      || ev === 'click' && target.closest('.domain-list-summary') && !target.closest('button')) return;
    if (!opts.readOnly?.()) opts.onChange?.();
  });
  ctx.render();
  opts.cardPreferences?.subscribe(next => {
    if (next.view === state.cardState.view && next.pending === state.cardState.pending && next.error === state.cardState.error) return;
    state.cardState = next;
    updateCardPage(ctx);
  });
  void opts.cardPreferences?.load();
  return root;
}

/** A read-only sheet swallows clicks and drags, except on its tabs, search boxes, view switches and expandable rows. */
function blockReadOnlyInput(root: HTMLElement, opts: SheetViewOptions): void {
  root.addEventListener('click', event => {
    if (!opts.readOnly?.()) return;
    const target = event.target as Element;
    if (target.closest('.tabs [role="tab"], .loot-description-toggle, .card-view-switch button, .feature-search')
      || target.closest('.loot-table tr') && !target.closest('button, input, select, textarea, a, [role="button"]')
      || target.closest('.domain-list-summary') && !target.closest('button')) return;
    event.preventDefault();
    event.stopImmediatePropagation();
  }, true);
  for (const type of ['dragstart', 'dragover', 'drop']) {
    root.addEventListener(type, event => {
      if (opts.readOnly?.()) { event.preventDefault(); event.stopImmediatePropagation(); }
    }, true);
  }
}

/** The bus hooks that are not rolls: damage from a minimised sheet, the chat's v2 follow-ups, claims and rerolls, and refreshes. */
function connectBus(ctx: SheetCtx, bus: NonNullable<SheetViewOptions['bus']>): void {
  const { c, v2 } = ctx;
  bus.takeDamage = () => {
    if (ctx.readOnly() || !sheetReady(c)) return false;
    ctx.dialogs.damage(document.body);
    return true;
  };
  let renderPending = false;
  let renderSave = false;
  bus.subscribe((save = true) => {
    renderSave ||= save;
    if (renderPending) return;
    renderPending = true;
    queueMicrotask(() => {
      renderPending = false;
      const save = renderSave;
      renderSave = false;
      ctx.render(save);
    });
  });
  bus.v2FollowUp = (source, rule) => v2FollowUp(c, v2, source, rule);
  bus.v2AllyDamageReactions = () => v2AllyDamageReactions(c, v2);
  bus.v2Claim = (message, option) => v2Claim(c, v2, message, option);
  bus.v2RestRerolls = (message, die) => v2RestRerolls(c, v2, message, die);
}

/**
 * What every render does before it builds anything: report settled effects, settle companion bonds, pair equipment and
 * derive values. Returns the equipment the next render compares with.
 */
function prepareRender(ctx: SheetCtx, previousEquipment: Parameters<typeof syncPairedEquipment>[1], readOnly: boolean) {
  const { c, opts } = ctx;
  // Consequence lines of the sheet's own effect settling, posted once this render (which settles too) is done.
  queueMicrotask(() => {
    const lines = takeLifecycleReports(c);
    if (lines.length && !opts.readOnly?.()) opts.onLog?.(formatActionReport({ title: sharedText('report.effectEndedTitle'), character: c.name, lines }));
  });
  ctx.layout.hideTooltip();
  ctx.layout.observer.disconnect();
  const bonded = readOnly ? null : resolveBonded(c, rollLocal);
  if (bonded) opts.onLog?.(bonded);
  syncPairedEquipment(c, previousEquipment);
  const next = structuredClone({ inventory: c.inventory, activeWeapons: c.activeWeapons, carriedWeapons: c.carriedWeapons });
  // A row just added from the compendium folds into derived values only with an instance ID; the autosave's state sync would
  // give it one only after this render.
  if (hasUnassignedV2Row(c)) assignInstanceIds(c);
  syncDerived(c);
  return next;
}

/** A hidden sheet builds only what its minimised bar and Quick Access show. */
function renderHidden(ctx: SheetCtx, ready: boolean, readOnly: boolean, save: boolean): void {
  const { opts } = ctx;
  ctx.state.actionRefreshers = [];
  if (opts.miniVisible?.()) opts.onMiniStrip?.(ready ? miniStrip(ctx) : null);
  if (opts.miniVisible?.() || opts.quickAccessVisible?.()) opts.onQuickAccess?.(ready && opts.quickAccessVisible?.() ? quickAccess(ctx) : null);
  if (!readOnly && save) opts.onChange?.();
}

/** Rebuilds the visible sheet, keeping its scroll positions. */
function renderPage(ctx: SheetCtx, ready: boolean, readOnly: boolean, save: boolean): void {
  const { c, opts, root } = ctx;
  const scroll = root.querySelector('.pages')?.scrollTop ?? 0;
  const sidebarScroll = root.querySelector('.sheet-sidebar')?.scrollTop ?? 0;
  ctx.state.actionRefreshers = [];
  const editControl = editSwitch(ctx);
  opts.onEditControl?.(editControl);
  root.classList.toggle('edit-mode', ctx.canEdit());
  // One derived-value memo scope for the page build: building only reads the sheet (handlers run later).
  root.replaceChildren(...withDerivedValues(c, () => [...(opts.onEditControl ? [] : [el('div', { class: 'sheet-title' }, el('h2', {}, 'Daggerheart sheet'), editControl)]), header(ctx), ...(c.mancer?.done === false ? [startBanner(ctx)] : c.transformation === 'Shapeshifter' && !c.ancestryFeature ? [ancestryBanner(ctx)] : [
    el('div', { class: 'sheet-layout' },
      el('aside', { class: 'sheet-sidebar', ariaLabel: 'Traits' }, traits(ctx)),
      el('div', { class: 'sheet-main' }, tabs(ctx), pages(ctx))),
  ])]));
  ctx.layout.observeCards('.cards, .cards > .dcard, .cards > .feat');
  ctx.layout.cards();
  root.querySelectorAll<HTMLTextAreaElement>('.bg-textarea').forEach(sizeBackgroundArea);
  opts.onMiniStrip?.(c.mancer?.done === false || (c.transformation === 'Shapeshifter' && !c.ancestryFeature) ? null : miniStrip(ctx));
  if (opts.quickAccessVisible?.()) opts.onQuickAccess?.(ready ? quickAccess(ctx) : null);
  if (readOnly) {
    applyReadOnlyControls(ctx);
  } else if (save) opts.onChange?.();
  const p = root.querySelector('.pages');
  if (p) p.scrollTop = scroll;
  const sidebar = root.querySelector('.sheet-sidebar');
  if (sidebar) sidebar.scrollTop = sidebarScroll;
  ctx.layout.schedule();
}

const PAGES: Array<[Page, string]> = [
  ['char', 'Character'], ['companion', 'Companion'], ['beastform', 'Beastform'], ['cards', 'Domain Cards'], ['equip', 'Equipment'], ['loot', 'Loot'], ['bg', 'Background'], ['effects', 'Effects'],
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
    const b = el('button', { class: 'tab', type: 'button' }, (id === 'beastform' ? transformationLabel(c)! : label) + count);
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
  section('Weapons', entries.weapons.map(w => weaponSlot(ctx, w, true)));
  section('Domain Cards', entries.cards.map(d => dcard(ctx, d, true, false, true)));
  section('Character Features', entries.features.map(({ feature, children }) => characterFeatureCard(ctx, feature, children, true)));
  section('Items', entries.items.map(i => quickEntry(ctx, 'item', i, `${i.type} \u00b7 \u00d7${i.qty}`,
    [el('p', {}, i.note || 'No description.')], [itemActions(ctx, i, true)])));
  const content = el('div', { class: 'quick-content' }, ...(sections.length ? sections : [
    el('p', { class: 'muted' }, 'No active favorites. Star entries on your sheet; weapons must be equipped and domain cards in your loadout.'),
  ]));
  if (opts.readOnly?.()) {
    content.querySelectorAll<HTMLInputElement | HTMLButtonElement | HTMLSelectElement>('button, input, select').forEach(control => {
      if (!control.matches('.quick-description-toggle')) control.disabled = true;
    });
  }
  return content;
}
