// The Daggerheart character sheet: renderSheetView builds a sheet for a character and keeps it current. The parts of the
// sheet live in ./sheet (see docs/ARCHITECTURE.md, "Browser client"); this module creates the sheet's SheetCtx, connects
// it to the host's options and bus, and rebuilds the page on every render.
import { awaitsRetainedAncestryFeature } from './ancestry-swap';
import { el } from '../core/dom';
import { syncDerived, withDerivedValues } from './engine';
import { syncPairedEquipment } from './compendium';
import { assignInstanceIds, hasUnassignedSourceRow } from './automation-state';
import { throwBondedRescue } from './companion';
import { sharedText } from './text-catalog';
import { formatActionReport } from './action-summary';
import { takeLifecycleReports } from './automation/lifecycle';
import { allyDamageReactionButtons, claimButton, followUpButton, restRerollButtons, runWatchRules } from './sheet/sheet-actions';
import type { AutomationSheetOptions } from './sheet/automation-context';
import { initialViewState, sheetReady, type SheetCtx } from './sheet/context';
import { SheetLayout, sizeBackgroundArea } from './sheet/layout';
import { SheetRolls } from './sheet/rolls';
import { SheetDialogs } from './sheet/dialogs';
import type { SheetCore, SheetViewOptions } from './sheet/options';
import { applyReadOnlyControls, editSwitch } from './sheet/edit-controls';
import { ancestryBanner, header, startBanner } from './sheet/header';
import { miniStrip, traits } from './sheet/vitals';
import { pages, tabs } from './sheet/page-tabs';
import { quickAccess } from './sheet/quick-access-panel';
import { updateCardPage } from './sheet/pages/cards';

export { SheetBus, type RollRequest, type RollUpdate, type WeaponDamageAction } from './sheet/sheet-bus';
export { openRollDialog, type DamageDialogHooks, type RollDialogOptions, type PendingAction } from './sheet/roll-dialog';
export type { SheetViewOptions } from './sheet/options';
export { pips } from './sheet/widgets';

export function renderSheetView(opts: SheetViewOptions): HTMLElement {
  const c = opts.character;
  const root = el('div', { class: 'dh' });
  blockReadOnlyInput(root, opts);
  const layout = new SheetLayout(root, () => opts.visible?.() !== false);
  layout.listen();
  const v2: AutomationSheetOptions = {
    onLog: (text, rollSource) => opts.onLog?.(text, rollSource),
    gmFear: () => opts.gmFear?.() ?? 0,
    readOnly: () => opts.readOnly?.() === true,
    ...opts.onCommit && { commit: opts.onCommit },
    ...opts.commitPostsReports && { commitReports: true },
    ...opts.partyMembers && { party: opts.partyMembers },
    ...opts.partyActors && { actors: opts.partyActors },
    ...opts.identities && { identities: opts.identities },
    ...opts.selfSpentUses && { selfUses: opts.selfSpentUses },
    rollBlocker: () => c.pendingDeathRoll ? sharedText('sheet.blocked.pendingRisk') : undefined,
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
  // A help rule's button opens the core Help an Ally dialog with it selected.
  v2.helpAlly = choice => { void ctx.dialogs.help(choice).catch((e: Error) => opts.onLog?.(sharedText('sheet.error.helpAlly', { problem: e.message }))); };
  // A death-move action opens the core death-move dialog with its move chosen.
  v2.deathMove = move => ctx.dialogs.death(move);
  opts.watchSaves?.(previous => { void runWatchRules(c, v2, previous).catch(error => console.warn('Watch rules:', error)); });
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

/** The bus hooks that are not rolls: damage from a minimised sheet, the chat's follow-ups, claims and rerolls, and refreshes. */
function connectBus(ctx: SheetCtx, bus: NonNullable<SheetViewOptions['bus']>): void {
  const { c, v2 } = ctx;
  bus.takeDamage = (initial) => {
    if (ctx.readOnly() || !sheetReady(c)) return false;
    ctx.dialogs.damage(document.body, initial);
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
  bus.chatFollowUp = (source, rule) => followUpButton(c, v2, source, rule);
  bus.allyDamageReactions = () => allyDamageReactionButtons(c, v2);
  bus.chatClaim = (message, option) => claimButton(c, v2, message, option);
  bus.restRerolls = (message, die) => restRerollButtons(c, v2, message, die);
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
  // A due rescue's dice are thrown; once they stopped it is reported and saved.
  if (!readOnly) throwBondedRescue(c, () => opts.readOnly?.() !== true, line => {
    if (line) opts.onLog?.(line);
    ctx.render(!!line);
  });
  syncPairedEquipment(c, previousEquipment);
  const next = structuredClone({ inventory: c.inventory, activeWeapons: c.activeWeapons, carriedWeapons: c.carriedWeapons });
  // A row just added from the compendium folds into derived values only with an instance ID; the autosave's state sync would
  // give it one only after this render.
  if (hasUnassignedSourceRow(c)) assignInstanceIds(c);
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
  root.replaceChildren(...withDerivedValues(c, () => [...(opts.onEditControl ? [] : [el('div', { class: 'sheet-title' }, el('h2', {}, sharedText('sheet.title')), editControl)]), header(ctx), ...(c.mancer?.done === false ? [startBanner(ctx)] : awaitsRetainedAncestryFeature(c) ? [ancestryBanner(ctx)] : [
    el('div', { class: 'sheet-layout' },
      el('aside', { class: 'sheet-sidebar', ariaLabel: sharedText('sheet.traitsAria') }, traits(ctx)),
      el('div', { class: 'sheet-main' }, tabs(ctx), pages(ctx))),
  ])]));
  ctx.layout.observeCards('.cards, .cards > .dcard, .cards > .feat');
  ctx.layout.cards();
  root.querySelectorAll<HTMLTextAreaElement>('.bg-textarea').forEach(sizeBackgroundArea);
  opts.onMiniStrip?.(c.mancer?.done === false || (awaitsRetainedAncestryFeature(c)) ? null : miniStrip(ctx));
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
