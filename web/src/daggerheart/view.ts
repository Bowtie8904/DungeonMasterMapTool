// The Daggerheart character sheet: renderSheetView builds a sheet for a character and keeps it current. The parts of the
// sheet live in ./sheet (see docs/ARCHITECTURE.md, "Browser client"); this module creates the sheet's SheetCtx, connects
// it to the host's options and bus, and rebuilds the page on every render.
import { el, openDialog } from '../core/dom';
import { rollLocal, syncDerived, withDerivedValues, activeFeatures, isTransformationEffect, transformationLabel, StatSource, derivedStats, statBreakdown, traitTotal, setManualStat, effectFeatures, asksSpellcastRoll, actionButtonText, ActiveEffect, isManualOverride, removeManualOverride, activeWeapons, weaponAttackBlocker, weaponProfiles, weaponWithProfile } from './engine';
import { syncPairedEquipment, cachedInventoryRarity } from './compendium';
import { assignInstanceIds, hasUnassignedV2Row } from './automation-state';
import { resolveBonded, companionRules, companionHopeTraining, companionAvailable, companionFeatures, companionWeapon, armoredOptionName, armoredTraining, markCompanionDamage } from './companion';
import { sharedText } from './text-catalog';
import { formatActionReport } from './action-summary';
import { takeLifecycleReports } from '../automation-v2/lifecycle';
import { v2AllyDamageReactions, v2Claim, v2FollowUp, v2RestRerolls, v2WatchRules, type V2SheetOptions, v2AdjustResource, v2RunAction, v2SourceRow, v2SetState } from './v2-sheet';
import { initialViewState, sheetReady, type SheetCtx, displayedPronouns, pronounsText, type Page } from './sheet/context';
import { SheetLayout, sizeBackgroundArea } from './sheet/layout';
import { SheetRolls } from './sheet/rolls';
import { SheetDialogs } from './sheet/dialogs';
import type { SheetCore, SheetViewOptions } from './sheet/options';
import { applyReadOnlyControls, editSwitch, textEdit, numberEdit, slotEditor } from './sheet/edit-controls';
import { editTokenArtwork } from '../token-artwork';
import { multiclassesOf, tierOf, TRAIT_ACTIONS, TRAIT_ORDER, DomainCard, Spell, Feature, Armor, Weapon, handsUsed, ignoresWeaponBurden, isSourceWeapon, InventoryItem } from './data';
import { openDemiplaneImport } from './demiplane-view';
import { openLevelUp, openMancer, openTransformation, openCompanionMancer } from './mancer';
import { MAX_LEVEL, shortSubclass } from './rules';
import { openTestingEditor } from './testing-view';
import { openRestDialog } from './rest-view';
import { reportedRestDice } from './rest';
import { canMakeDeathMove, hpHealingFloor } from './death';
import { openScarsDialog } from './death-view';
import { sheetContext, sheetSources, spellcastCounterBlocker } from '../automation-v2/dispatch';
import { effectCounterViews, headerResources, resourceViews } from '../automation-v2/surfaces';
import { inlineMessage, resourceField, resourceGroupField } from '../automation-v2/widgets';
import { isAnyKey } from '../keys';
import { card, levelBox, tag, vital, pips, featureCard, hopeUseText, offersActions, armorBadges, weaponBadges } from './sheet/widgets';
import { v2DicePoolBoxes } from './sheet/dice-pools';
import { dicePoolEffectKeys, isPoolDie } from './dice-pool-v2';
import { quickAccessEntries, favoriteKey } from './quick-access';
import { quickEntry, quickDescription } from './sheet/quick-entry';
import { signed } from '../core/util/format';
import { iconButton } from '../icons';
import { refreshActions, actionRow, spellcastDifficulty, v2HidesProse } from './sheet/automation-rows';
import { isAutomation, type Automation } from '../automation-v2/schema';
import { share, deleteCardButton, favoriteButton, offerEntry } from './sheet/sharing';
import { canCastDomain } from './druid';
import { rollSourceFor } from './roll-source';
import { rich, inline } from './rich';
import { copiedCardAvailable, actorAutomationAvailable } from './copycat';
import type { DomainCardView } from '../api';
import { textMatches, inventorySearch } from './sheet/search';
import { characterFeatureGroups } from './feature-groups';
import { randomId } from '../random-id';
import { dmEffectModifierTags, dmEffectUses } from './dm-effects';
import { isVitalityEffect, removeVitality } from './vitality';
import { isPermanentEffect, removePermanentEffect } from './permanent-effect';
import { UNSUPPORTED_AUTOMATION, unsupportedEffectAutomation } from '../automation-v2/catalog';
import { GENERATED_WEAPON_EFFECT, generatedWeaponEffectModifiers, generatedWeaponTraitChoice } from './generated-weapon';
import { noticeDialog } from '../dialogs';
import { gradedItemName, tierGrade, rarityGrade } from './inventory-grade';
import { detachItem, attachmentDef, attachItem, attachTargets } from './attachments';
import { INVENTORY_ITEM_ICONS } from '../item-artwork';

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

export function ancestryBanner(ctx: SheetCtx): HTMLElement {
  const { c } = ctx;
  const choose = el('button', { class: 'primary', type: 'button' }, 'Choose retained ancestry feature');
  choose.addEventListener('click', () => {
    if (c.testingCharacter) void openTestingEditor(ctx.root, c, () => ctx.render());
    else void openTransformation(ctx.root, c, () => ctx.render());
  });
  return card('Only Skin Deep', null, 'Choose the single ancestry feature your Shapeshifter retains before using the sheet.', choose);
}

export function startBanner(ctx: SheetCtx): HTMLElement {
  const { c, opts } = ctx;
  const go = el('button', { class: 'primary', type: 'button' }, 'Create Character');
  go.addEventListener('click', () => { void openMancer(ctx.root, c, () => ctx.render()); });
  const importButton = el('button', { type: 'button', disabled: !opts.actorId || !opts.onImport || opts.readOnly?.() === true }, 'Import from Demiplane');
  importButton.addEventListener('click', () => {
    if (!opts.actorId || !opts.onImport || opts.readOnly?.()) return;
    openDemiplaneImport(opts.actorId, () => !opts.readOnly?.() && c.mancer?.done === false && !c.className, async (imported, portrait) => {
      try { return await opts.onImport!(imported, portrait); }
      finally { ctx.render(false); }
    });
  });
  return el(
    'div', { class: 'dh-start' },
    el('h2', {}, 'Create your character'),
    el('p', {}, 'This sheet is empty. The Character Mancer guides you step by step through class, heritage, traits, gear and more - it only takes a few minutes.'),
    el('div', { class: 'acts' }, go, el('span', { class: 'muted' }, 'or'), importButton),
  );
}

export function header(ctx: SheetCtx): HTMLElement {
  const { c } = ctx;
  const { portrait, portraitError } = portraitBlock(ctx);
  const scars = el('button', { class: 'small', type: 'button' }, `Scars (${c.scars ?? 0})`);
  scars.addEventListener('click', () => openScarsDialog(ctx.root, c, ctx.render));
  return el(
    'header', { class: 'ident' },
    el(
      'div', { class: 'ident-profile' },
      el(
        'div', { class: 'profile-top' },
        el('div', { class: 'portrait-wrap' }, portrait, portraitError),
        el('div', { class: 'ident-main' }, ...identity(ctx), ...headerActions(ctx),
          ...(c.pendingDeathRoll ? [el('p', { class: 'muted' }, 'Risk recovery pending — resolve the result in chat before rolling.')] : []),
          ...(c.deathNarrative ? [el('p', { class: 'muted' }, c.deathNarrative)] : [])),
      ),
      ...(c.mancer?.done === false ? [] : [el('div', { class: 'header-vitals-row' }, vitals(ctx))]),
    ),
    el(
      'div', { class: 'ident-right' },
      el(
        'div', { class: 'lvl-row' },
        levelBox(c.level, 'Level'), levelBox(tierOf(c.level), 'Tier'),
        levelUpButton(ctx),
      ),
      vital('Hope', el('div', {}, hopePips(ctx), scars)),
      vital('Proficiency', proficiencyPips(ctx)),
      v2HeaderResources(ctx),
      // A v2 source's dice pools (presentation.dicePools), in the same vital box.
      ...activeFeatures(c).flatMap(f => v2DicePoolBoxes(ctx, f.automation).map(pool => vital(pool.label, pool.box))),
    ),
  );
}

/** The portrait, which opens the character image editor in edit mode, and the message of a failed change. */
function portraitBlock(ctx: SheetCtx): { portrait: HTMLElement; portraitError: HTMLElement } {
  const { c, opts } = ctx;
  const portrait = el('div', { class: 'portrait', title: ctx.canEdit() ? 'Edit character image' : 'Character image' });
  const artwork = opts.bus?.artwork ?? opts.artwork;
  if (artwork) portrait.append(el('img', { src: artwork, alt: '' }));
  else portrait.textContent = c.name.slice(0, 1).toUpperCase();
  const portraitError = el('span', { class: 'error portrait-error', role: 'alert' }, ctx.state.portraitError);
  if (!ctx.canEdit() || !opts.actorId) return { portrait, portraitError };
  portrait.classList.add('editable-portrait');
  portrait.tabIndex = 0;
  portrait.setAttribute('role', 'button');
  portrait.setAttribute('aria-label', 'Edit character image');
  portrait.append(el('span', { class: 'portrait-edit-indicator' }, 'Edit image'));
  let editing = false;
  const edit = async () => {
    if (editing || !ctx.canEdit()) return;
    editing = true;
    ctx.state.portraitError = '';
    try {
      const artwork = await editTokenArtwork(opts.actorId!, ctx.canEdit);
      if (artwork) {
        opts.artwork = artwork;
        if (opts.bus) opts.bus.artwork = artwork;
        ctx.render(false);
      }
    } catch (error) {
      ctx.state.portraitError = `Could not update character image: ${(error as Error).message}`;
      ctx.render(false);
    }
    finally { editing = false; }
  };
  portrait.addEventListener('click', () => { void edit(); });
  portrait.addEventListener('keydown', event => {
    if ((isAnyKey(event, 'Enter', ' ')) && ctx.canEdit()) { event.preventDefault(); void edit(); }
  });
  return { portrait, portraitError };
}

/** The name (editable in edit mode) with the pronouns, and the class, multiclass, domain, heritage and player lines. */
function identity(ctx: SheetCtx): HTMLElement[] {
  const { c, opts } = ctx;
  const sub = (label: string, ...bold: string[]) => el('div', { class: 'sub' }, label, ...bold.map((b) => el('b', {}, b)));
  const classText = (className?: string, subclass?: string) => [className?.trim(), subclass?.trim()].filter(Boolean).join(' - ');
  const primaryClass = classText(c.className, c.subclass);
  const ancestry = (c.ancestry ?? '').split(' / ').map(name => name.trim()).filter(Boolean).join('-');
  const transformation = c.transformation?.trim();
  const heritage = [c.community?.trim(), transformation, ancestry].filter(Boolean).join(' ');
  return [
    el('p', { class: 'name' }, ctx.canEdit() ? textEdit(ctx, 'Character name', c.name, value => {
      c.name = value;
      if ('Name' in c.description) c.description.Name = value;
    }, true) : c.name, ctx.state.pronounsDisplay = el('span', { class: 'muted', style: 'font-size:13px;font-weight:400' }, pronounsText(displayedPronouns(c))),
      ...(opts.readOnly?.() ? [el('span', { class: 'tag', style: 'margin-left:8px', role: 'status' }, 'Disabled - read-only')] : [])),
    ...(c.testingCharacter ? [tag('TESTING CHARACTER - unrestricted', 'hope')] : []),
    ...(primaryClass ? [sub('Class: ', primaryClass)] : []),
    ...multiclassesOf(c).flatMap((m) => {
      const domain = m.domain?.trim();
      const details = [classText(m.className, shortSubclass(m.subclass ?? '')), domain ? `Domain: ${domain}` : ''].filter(Boolean).join(' - ');
      return details ? [sub('Multiclass: ', details)] : [];
    }),
    sub('Domains: ', c.domains.join(' & ')),
    ...(heritage ? [sub('Heritage: ', heritage)] : []),
    ...(c.player ? [sub('Played by ', c.player)] : []),
  ];
}

/** The rest and death-move buttons, and Help an Ally. */
function headerActions(ctx: SheetCtx): HTMLElement[] {
  const { c, opts } = ctx;
  const death = el('button', { class: 'small', type: 'button', title: 'Choose a death move when all HP are marked' }, 'Death move...');
  death.disabled = !canMakeDeathMove(c);
  death.addEventListener('click', () => ctx.dialogs.death());
  const restActions = el(
    'div', { class: 'header-actions' },
    ...([['Short rest', 'short', 'Short rest: refreshes short-rest abilities and ends effects lasting until a rest'], ['Long rest', 'long', 'Long rest: refreshes all rest abilities and ends effects lasting until a rest']] as const)
      .map(([label, kind, title]) => {
        const b = el('button', { class: 'small', type: 'button', title }, label);
        b.addEventListener('click', () => openRestDialog(ctx.root, c, kind, (summary, result) => { opts.onLog?.(summary, undefined, kind === 'short' ? reportedRestDice(result) : undefined); opts.onChange?.(); ctx.render(); },
          opts.onRest, {
            // The other characters' host-linked copies, and the action a rest choice casts before the rest (restConfig cast).
            ...opts.v2Actors && { actors: opts.v2Actors },
            ...opts.onV2Commit && { cast: async (sourceKey: string, ruleId: string) => {
              const source = sheetSources(c).sources.find(item => item.key === sourceKey);
              const name = source?.name ?? 'The spell';
              const message = await v2RunAction(c, ctx.v2, { sourceKey, ruleId, changed: name, rowLabel: name });
              if (message) throw new Error(message);
            } },
          }));
        return b;
      }),
    death,
  );
  const help = el('button', { class: 'small', type: 'button', disabled: !opts.onHelpAlly,
    title: 'Spend 1 Hope to help an ally make an action roll' }, 'Help an Ally');
  help.addEventListener('click', () => { void ctx.dialogs.help().catch((e: Error) => opts.onLog?.(`Could not open Help an Ally: ${e.message}`)); });
  return [restActions, el('div', { class: 'header-actions' }, help)];
}

/**
 * The header resources and counters of the sheet's v2 sources, filled once they are evaluated: single resources, resource
 * groups (a circular widget in one vital box) and effect counters of features.
 */
function v2HeaderResources(ctx: SheetCtx): HTMLElement {
  const { c, opts } = ctx;
  const host = el('div', { class: 'v2-header-resources', style: 'display:contents' });
  const errorMessage = inlineMessage('');
  errorMessage.hidden = true;
  const sources = sheetSources(c).sources;
  const featureAutomations = new Set<unknown>([...activeFeatures(c), ...c.heritage].map(f => f.automation));
  void Promise.all(sources.map(async source => {
    const runtime = { ...sheetContext(c, { sources, fear: { value: opts.gmFear?.() ?? 0, max: 12 } }), ...opts.actorId && { ownActor: opts.actorId } };
    return { source, resources: await resourceViews(runtime, source),
      counters: featureAutomations.has(source.automation) ? await effectCounterViews(runtime, source) : [] };
  })).then(rows => {
    // A card's or item's resources show on that card; class and other resources show here.
    const resources = headerResources(rows);
    const groups = new Map<string, typeof resources>();
    for (const entry of resources) if (entry.resource.group) {
      const key = `${entry.source.key}:${entry.resource.group}`;
      groups.set(key, [...groups.get(key) ?? [], entry]);
    }
    const grouped = new Set([...groups.values()].flat());
    // Set by hand, committed through the v2 commit path; read-only without one.
    const adjust = (sourceKey: string) => opts.onV2Commit && !opts.readOnly?.() ? async (resource: { id: string }, value: number) => {
      await v2AdjustResource(c, ctx.v2, sourceKey, resource.id, value);
      ctx.render(false);
    } : undefined;
    host.replaceChildren(
      ...resources.filter(entry => !grouped.has(entry)).map(entry => vital(entry.resource.label, resourceField(entry.resource, adjust(entry.source.key)))),
      ...[...groups.values()].map(entries => vital(entries[0].resource.group!,
        resourceGroupField(entries.map(entry => entry.resource), adjust(entries[0].source.key)), 'resource-group-vital')),
      ...rows.flatMap(row => row.counters.filter(counter => !counter.cardOnly))
        .map(counter => vital(counter.label, el('output', { ariaLabel: counter.label }, counter.text))),
    );
    host.hidden = host.childElementCount === 0;
  }).catch((error: Error) => {
    errorMessage.textContent = `Automation v2 resources are unavailable: ${error.message}`;
    errorMessage.hidden = false;
    host.replaceChildren(errorMessage);
    host.hidden = false;
  });
  return host;
}

export function levelUpButton(ctx: SheetCtx): HTMLElement {
  const { c } = ctx;
  if (c.testingCharacter) {
    const edit = el('button', { class: 'primary small', type: 'button' }, 'Edit testing build');
    edit.addEventListener('click', () => { void openTestingEditor(ctx.root, c, () => ctx.render()); });
    return edit;
  }
  const max = c.level >= MAX_LEVEL;
  const unfinished = c.mancer?.done === false;
  const b = el('button', { class: 'primary small', type: 'button', title: unfinished ? 'Complete character creation before leveling up' : max ? 'Maximum level reached' : `Level up to ${c.level + 1}` }, 'Level up');
  b.disabled = unfinished || max;
  b.addEventListener('click', () => { void openLevelUp(ctx.root, c, () => ctx.render()); });
  return b;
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

export function hopePips(ctx: SheetCtx, compact = false): HTMLElement {
  const { c, opts } = ctx;
  const track = pips(c.hope, 'hope', 'var(--hope)', true, ctx.render, c.scars, 0, 0, undefined, !compact || opts.readOnly?.() !== true, compact);
  // The Hope slots trained companion options give.
  let index = c.hope.slots;
  for (const option of companionHopeTraining(c)) for (let n = 0; n < option.slots; n++) {
    const slot = track.children[--index] as HTMLElement | undefined;
    if (slot) {
      slot.classList.add('companion-hope');
      slot.textContent = '\u2726';
      slot.title = `${option.name} - ${c.companion!.name}${slot.classList.contains('scarred') ? ' (crossed out by a scar)' : ''}`;
      slot.setAttribute('aria-label', slot.title);
    }
  }
  return track;
}

export function proficiencyPips(ctx: SheetCtx): HTMLElement {
  const { c } = ctx;
  const draft = { ...c.proficiency };
  return pips(draft, 'prof', 'var(--accent)', true, () => {
    if (!ctx.canEdit()) return;
    setManualStat(c, 'proficiency', draft.on);
    ctx.render();
  }, 0, 0, 0, undefined, ctx.canEdit());
}

export function traits(ctx: SheetCtx): HTMLElement {
  const { c } = ctx;
  const traits = el('div', { class: 'traits', title: 'Click a trait to roll it. Circular marks are updated automatically by level-ups (marked traits cannot be raised again this tier).' });
  for (const name of TRAIT_ORDER) {
    const t = c.traits.find((x) => x.name === name)!;
    const mark = el('span', {
      class: `trait-mark${t.marked ? ' marked' : ''}`,
      role: 'img',
      title: 'Updated automatically by level-ups; marked traits cannot be raised again this tier.',
    });
    mark.setAttribute('aria-label', `${name}: ${t.marked ? 'marked' : 'unmarked'}`);
    mark.addEventListener('click', (e) => e.stopPropagation());
    const th2 = el('div', { class: 'th' }, el('span', { class: 'nm' }, name));
    if (t.spellcast) th2.append(el('span', { class: 'spell', title: 'Subclass Spellcast trait' }, '\u2726'));
    const total = traitTotal(c, name);
    const md = ctx.canEdit() ? numberEdit(ctx, `${name} base modifier`, t.mod, value => { setManualStat(c, `trait.${name}`, value); }, 99)
      : el('span', { class: 'md', title: total !== t.mod ? `Base ${signed(t.mod)}, modified by equipment and effects` : '' }, signed(total));
    md.classList.add('md');
    if (!ctx.canEdit() && total !== t.mod) md.style.color = total > t.mod ? 'var(--hope, #4a9)' : 'var(--hp, #c55)';
    const tile = el('div', { class: 'trait' }, mark, th2, md, el('span', { class: 'vb' }, TRAIT_ACTIONS[name]));
    tile.addEventListener('click', () => ctx.rolls.duality(name, name, [`trait:${name}`]));
    traits.append(tile);
  }
  return traits;
}

export function miniStrip(ctx: SheetCtx): HTMLElement {
  const { c } = ctx;
  return withDerivedValues(c, () => buildMiniStrip(ctx));
}

export function buildMiniStrip(ctx: SheetCtx): HTMLElement {
  const { c, opts } = ctx;
  const interactive = opts.readOnly?.() !== true;
  const resources = el('div', { class: 'mini-resources', role: 'group', ariaLabel: 'Character resources' },
    vital('HP', pips(c.hp, 'hp', 'var(--hp)', false, ctx.render, 0, c.permanentHp, hpHealingFloor(c) - (c.permanentHp ?? 0), undefined, interactive, true)),
    vital('Stress', pips(c.stress, 'stress', 'var(--stress)', false, ctx.render, 0, 0, 0, undefined, interactive, true)),
    vital('Armor', pips(c.armorTrack, 'armor', 'var(--armor)', false, ctx.render, 0, 0, 0, undefined, interactive, true)),
    vital('Hope', hopePips(ctx, true)));
  const strip = el('div', { class: 'mini-strip' });
  const evasion = el('div', { class: 'mini-evasion', title: 'Evasion' },
    el('span', { class: 'nm' }, 'Evasion'), el('span', { class: 'md' }, String(derivedStats(c).evasion)));
  const group = el('div', { class: 'mini-traits', role: 'group', ariaLabel: 'Traits' });
  for (const name of TRAIT_ORDER) {
    const base = c.traits.find((x) => x.name === name)!.mod;
    const total = traitTotal(c, name);
    const md = el('span', { class: 'md' }, signed(total));
    if (total !== base) md.style.color = total > base ? 'var(--hope, #4a9)' : 'var(--hp, #c55)';
    const tile = el('button', { type: 'button', class: 'mini-trait', title: `Roll ${name}`, disabled: opts.readOnly?.() === true }, el('span', { class: 'nm' }, name), md);
    tile.addEventListener('click', () => ctx.rolls.duality(name, name, [`trait:${name}`]));
    group.append(tile);
  }
  const damage = iconButton('shield', 'Take damage: calculate HP to mark and mitigation', () => ctx.dialogs.damage(document.body));
  damage.classList.add('mini-damage');
  damage.disabled = opts.readOnly?.() === true;
  strip.append(evasion, damage, el('span', { class: 'mini-sep', ariaHidden: 'true' }), group);
  return el('div', { class: 'mini-summary dh' }, resources, strip);
}

export function vitals(ctx: SheetCtx): HTMLElement {
  const { c } = ctx;
  const th = derivedStats(c);
  const thr = (n: string, t: string) => el('div', { class: 'thr' }, el('div', { class: 'n' }, n), el('div', { class: 't' }, t));
  const sep = () => el('span', { class: 'thr-sep' }, '|');
  const srcs = statBreakdown(c);
  const withSources = (v: HTMLElement, rows: StatSource[], total: number | string, note = '') => {
    v.classList.add('has-src');
    v.tabIndex = 0;
    const row = (r: StatSource) => r.problem
      ? el('div', { class: 'sr problem', title: r.problem }, el('span', {}, `${r.label}: ${r.problem}`), el('b', {}, '⚠'))
      : el('div', { class: 'sr' }, el('span', {}, r.label), el('b', {}, signed(r.value)));
    const tooltip = el('div', { class: 'stat-tooltip', role: 'tooltip' }, ...rows.map(row), el('div', { class: 'sr tot' }, el('span', {}, note || 'Total'), el('b', {}, String(total))));
    if (rows.some(r => r.problem)) v.classList.add('src-problem');
    tooltip.id = `stat-source-${Math.random().toString(36).slice(2)}`;
    v.setAttribute('aria-describedby', tooltip.id);
    const show = () => ctx.layout.showTooltip(tooltip, v);
    const hide = () => ctx.layout.hideTooltip();
    v.addEventListener('mouseenter', show);
    v.addEventListener('focus', show);
    v.addEventListener('mouseleave', hide);
    v.addEventListener('blur', hide);
    return v;
  };
  const thresholds = vital('Thresholds', el('div', { class: 'thresholds' }, thr(`< ${th.major}`, 'Minor'), sep(), thr(String(th.major), 'Major'), sep(), thr(String(th.severe), 'Severe')), 'v-th');
  const damageButton = iconButton('shield', 'Take damage: calculate HP to mark and mitigation', () => ctx.dialogs.damage());
  damageButton.classList.add('dh-dmg-btn');
  damageButton.addEventListener('click', (e) => e.stopPropagation());
  thresholds.querySelector('.lbl')?.append(damageButton);
  return el(
    'section', { class: 'vitals' },
    el(
      'div', { class: 'v-left' },
      withSources(vital('Evasion', ctx.canEdit() ? numberEdit(ctx, 'Evasion base value', c.evasion, value => { setManualStat(c, 'evasion', value); })
        : el('div', { class: 'big' }, String(th.evasion)), 'v-e'), srcs.evasion, th.evasion),
      withSources(vital('Armor', pips(c.armorTrack, 'armor', 'var(--armor)', false, () => refreshActions(ctx), 0, 0, 0, slotEditor(ctx, 'armor')), 'v-a'), srcs.armor, th.armorSlots, 'Armor slots'),
      withSources(thresholds,
        [...srcs.major.map((r) => ({ ...r, label: `${r.label} (major)` })), ...srcs.severe.map((r) => ({ ...r, label: `${r.label} (severe)` }))], `${th.major} / ${th.severe}`, 'Total (major / severe)'),
      vital('HP', pips(c.hp, 'hp', 'var(--hp)', false, ctx.render, 0, c.permanentHp, hpHealingFloor(c) - (c.permanentHp ?? 0), slotEditor(ctx, 'hp')), 'v-hp'),
      vital('Stress', pips(c.stress, 'stress', 'var(--stress)', false, ctx.render, 0, 0, 0, slotEditor(ctx, 'stress')), 'v-st'),
    ),
  );
}

export function experiences(ctx: SheetCtx): HTMLElement {
  const { c } = ctx;
  const add = iconButton('add', 'Add Experience', () => {
    if (!ctx.canEdit()) return;
    c.experiences.push({ name: 'New Experience', mod: 2 });
    ctx.render();
  });
  return card('Experiences', ctx.canEdit() ? add : null, el('div', { class: 'list' }, ...c.experiences.map((x, i) => {
    if (!ctx.canEdit()) return el('div', { class: 'row exp' }, el('span', { class: 'grow' }, x.name), el('span', { class: 'mod' }, signed(x.mod)));
    const remove = iconButton('delete', `Delete Experience ${i + 1}`, () => {
      if (!ctx.canEdit()) return;
      c.experiences.splice(c.experiences.indexOf(x), 1);
      ctx.render();
    });
    return el('div', { class: 'row exp' }, textEdit(ctx, `Experience ${i + 1} name`, x.name, value => { x.name = value; }),
      numberEdit(ctx, `Experience ${i + 1} bonus`, x.mod, value => { x.mod = value; }), remove);
  })));
}

export function bgPage(ctx: SheetCtx): HTMLElement {
  const { c, opts } = ctx;
  const area = (value: string, set: (v: string) => void, placeholder = '', label = '', commitOnBlur = false) => {
    const t = el('textarea', { class: 'bg-textarea', rows: 1, wrap: 'soft', value, placeholder, ariaLabel: label, readOnly: !ctx.canEdit() });
    let committed = value;
    t.addEventListener('input', () => {
      sizeBackgroundArea(t);
      if (ctx.canEdit() && !commitOnBlur) set(t.value);
    });
    if (commitOnBlur) t.addEventListener('blur', () => {
      if (!ctx.canEdit() || t.value === committed) return;
      set(t.value);
      committed = t.value;
      opts.onChange?.();
    });
    return t;
  };
  const fields = el('div', { class: 'fields' }, ...Object.keys(c.description).map((k) => {
    const i = area(k === 'Pronouns' ? displayedPronouns(c) : c.description[k], value => {
      c.description[k] = value;
      if (k === 'Name') c.name = value;
      if (k === 'Pronouns') {
        c.pronouns = value;
        ctx.state.pronounsDisplay!.textContent = pronounsText(value);
      }
    }, '', k, k === 'Name');
    return el('label', { class: 'field' }, k, i);
  }));
  const qa = (list: string[], prefix: string) => el('div', { class: 'qa' }, ...list.map((v, i) => el('label', { class: 'q' }, `${prefix} ${i + 1}`, area(v, (x) => { list[i] = x; }))));
  return el(
    'div', { class: 'cols' },
    el(
      'div', {},
      experiences(ctx),
      card('Character description', null, fields, el('label', { class: 'field', style: 'margin-top:8px' }, 'Other details', area(c.otherDetails, (v) => { c.otherDetails = v; }))),
      card('Notes', null, area(c.notes, (v) => { c.notes = v; }, 'Free notes', 'Notes')),
    ),
    el('div', {}, card('Background questions', el('span', { class: 'muted' }, 'From the class guide'), qa(c.backgroundQuestions, 'Question')), card('Connections', el('span', { class: 'muted' }, 'Relationships with other PCs'), qa(c.connections, 'Connection question'))),
  );
}

export function beastformPage(ctx: SheetCtx): HTMLElement {
  const { c } = ctx;
  const form = c.effects.find(isTransformationEffect)!;
  const drop = el('button', { type: 'button', class: 'small' }, `Drop ${transformationLabel(c)!}`);
  drop.addEventListener('click', () => { c.effects = c.effects.filter(e => e !== form); ctx.render(); });
  // A v2 form's features are nested sources of the effect; others are keyed by name.
  const rows = effectFeatures(form).map((f, i) => {
    const node = featureCard(f);
    const actions = actionRow(ctx, isAutomation(f.automation) ? `effect:${form.id}/feature:${i}` : `feat:${f.name}`, f.automation, f.name);
    if (actions) node.append(actions);
    // Posted as the sheet stores it (the host finds an effect's features on the sheet), without the displayed source.
    return share(ctx, node, { category: 'feature', item: form.features![i] });
  });
  return card(form.name, drop, ...(form.weapon ? [weaponSlot(ctx, form.weapon)] : []), ...rows);
}

const CARD_DRAG = 'application/x-dmmt-domain-card';

/** A grimoire spell: its own text, Spellcast roll and automation buttons, independent of the other spells. */
export function spellBlock(ctx: SheetCtx, d: DomainCard, s: Spell, loadout: boolean, cardKey = `card:${d.name}`, quick = false, introduction = ''): HTMLElement {
  const { c } = ctx;
  const acts = el('div', { class: 'act' });
  if (d.spellcast && !v2HidesProse(ctx, d.automation) && !v2HidesProse(ctx, s.automation)
    && asksSpellcastRoll(`${introduction}\n\n${s.text}`)) {
    const sp = el('button', { class: 'small primary', type: 'button' }, 'Spellcast roll');
    const spent = spellcastCounterBlocker(c, s.automation); // A v2 card's Spellcast counter
    sp.disabled = !loadout || !canCastDomain(c) || !!spent;
    if (spent) sp.title = spent;
    sp.addEventListener('click', () => ctx.rolls.duality(`Spellcast (${d.spellcast}) - ${s.name}`.slice(0, 80), d.spellcast!, ['spellcast', `trait:${d.spellcast}`, cardKey, cardKey.startsWith('card:Copycat/') ? `${cardKey}/${s.name}` : `card:${s.name}`], undefined, rollSourceFor(c, `${cardKey}/${s.name}`), spellcastDifficulty(ctx, s.automation)));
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
  if (!spells && d.spellcast && !v2HidesProse(ctx, d.automation)
    && asksSpellcastRoll(d.text)) {
    const sp = el('button', { class: 'small primary', type: 'button' }, 'Spellcast roll');
    const spent = spellcastCounterBlocker(c, d.automation);
    sp.disabled = !loadout || !canCastDomain(c) || !!spent;
    if (spent) sp.title = spent;
    sp.addEventListener('click', () => ctx.rolls.duality(`Spellcast (${d.spellcast}) - ${d.name}`.slice(0, 80), d.spellcast!, ['spellcast', `trait:${d.spellcast}`, cardKey], undefined, rollSourceFor(c, cardKey), spellcastDifficulty(ctx, d.automation)));
    acts.append(sp);
  }
  // A v2 grimoire's own rules (Tempest's three casts, with the prose Spellcast buttons of its spells hidden) render on
  // the card; a grimoire without v2 automation keeps only its spells' controls.
  if (loadout && (!spells || isAutomation(d.automation))) {
    const actions = actionRow(ctx, cardKey, d.automation, d.name);
    if (actions) acts.append(actions);
  }
  if (quick) {
    const copied = d.name === 'Copycat' && d.borrowedCard ? [
      el('p', { class: 'muted' }, `Copied from ${d.borrowedCard.sourceActorName}. Ends on rest or source vaulting.${copiedCardAvailable(d) ? '' : ' Source disabled; copied card is unavailable.'}`),
      ...(copiedCardAvailable(d) ? [dcard(ctx, d.borrowedCard.card, loadout, true, true)] : []),
    ] : [];
    const description = [rich(d.text)];
    const controls = [acts, ...(spells ? spells.map(s => spellBlock(ctx, d, s, loadout, cardKey, true, introduction)) : []), ...copied];
    if (embedded) {
      const { toggle, text } = quickDescription(ctx, cardKey, d.name, description);
      return el('div', { class: 'dspell' }, toggle, text, ...controls);
    }
    return quickEntry(ctx, 'domain', d, `Level ${d.level} \u00b7 ${d.domain} \u00b7 ${d.type}`, description, controls);
  }
  if (embedded) {
    return el('div', { class: 'dspell copycat-borrowed' }, el('div', { class: 'hd' }, `Level ${d.level} · ${d.domain} · ${d.type}`),
      el('span', { class: 'sn' }, d.name), ...(spells ? [...(introduction ? [rich(introduction)] : []), ...spells.map(s => spellBlock(ctx, d, s, loadout, cardKey, false, introduction))] : [rich(d.text)]), acts);
  }
  const move = () => {
    if (c.testingCharacter || d.permanentlyVaulted) return;
    if (loadout) { c.loadout.splice(c.loadout.indexOf(d), 1); c.vault.push(d); }
    else if (!(d.name === 'Vitality' && c.vitalityBenefits?.length) && c.loadout.length < derivedStats(c).loadoutMax) { c.vault.splice(c.vault.indexOf(d), 1); c.loadout.push(d); }
    ctx.render();
  };
  let control: HTMLElement;
  if (d.permanentlyVaulted || d.name === 'Vitality' && c.vitalityBenefits?.length) control = tag(c.testingCharacter ? 'Permanently used · fixed testing loadout' : 'Permanently vaulted');
  else if (loadout) control = c.testingCharacter ? tag('Always active') : cardMenu('Move to vault', move);
  else {
    control = el('button', { class: 'small', type: 'button' }, `Recall to loadout (mark ${d.recall} Stress)`);
    control.addEventListener('click', move);
    acts.append(control);
  }
  if (!loadout && d.permanentlyVaulted) acts.append(control);
  const hd = el('div', { class: 'hd' }, el('span', { class: 'lv' }, String(d.level)), el('span', { class: 'dm' }, d.domain), el('span', { class: 'rc' }, `\u26A1 ${d.recall}`), ...(loadout ? [control] : []));
  const copied = d.name === 'Copycat' && d.borrowedCard ? [
    el('p', { class: 'muted' }, `Copied from ${d.borrowedCard.sourceActorName}. Ends on rest or source vaulting.${copiedCardAvailable(d) ? '' : ' Source disabled; copied card is unavailable.'}`),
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
  const accepts = () => !c.testingCharacter && !!ctx.state.draggedCard && !ctx.state.draggedCard.card.permanentlyVaulted && !(ctx.state.draggedCard.card.name === 'Vitality' && c.vitalityBenefits?.length)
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
    else if (!(d.name === 'Vitality' && c.vitalityBenefits?.length) && c.loadout.length < derivedStats(c).loadoutMax) { c.vault.splice(c.vault.indexOf(d), 1); c.loadout.push(d); }
    ctx.render();
  };
  const menu = d.permanentlyVaulted || d.name === 'Vitality' && c.vitalityBenefits?.length ? tag(c.testingCharacter ? 'Permanently used' : 'Permanently vaulted')
    : c.testingCharacter ? el('span', { class: 'list-menu' }) : cardMenu(
    loadout ? 'Move to vault' : `Recall to loadout (mark ${d.recall} Stress)`, move);
  const chat = el('span', { class: 'list-chat' }, favoriteButton(ctx, 'domain', d));
  if (opts.onShare) {
    const button = iconButton('chat', `Post ${d.name} to chat`, () => opts.onShare!({ category: 'domain', item: d }));
    button.classList.add('share-icon');
    chat.append(button);
  }
  if (ctx.canEdit()) chat.append(deleteCardButton(ctx, d));
  const summary = draggableCard(ctx, el('summary', { class: 'domain-list-summary', title: `Expand or collapse ${d.name}` },
    el('span', { class: 'list-level', title: 'Level' }, String(d.level)),
    el('span', { class: 'list-name' }, d.name),
    el('span', { class: 'list-domain' }, d.domain),
    el('span', { class: 'list-recall', title: 'Recall cost', ariaLabel: `Recall cost: ${d.recall}` }, `\u26A1 ${d.recall}`),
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
  if (c.testingCharacter) return [error, cardZone(ctx, 'loadout', 'Testing loadout', `${c.loadout.length} active - no limit`, c.loadout, [])];
  const max = derivedStats(c).loadoutMax;
  const empties = Array.from({ length: Math.max(0, max - c.loadout.length) }, () => el('div', { class: 'dcard empty' }, 'Empty loadout slot'));
  return [
    error,
    cardDropTarget(ctx, cardZone(ctx, 'loadout', 'Loadout', `${c.loadout.length} / ${max} active`, c.loadout, empties), true),
    cardDropTarget(ctx, cardZone(ctx, 'vault', 'Vault', 'Inactive cards', c.vault, []), false),
    el('p', { class: 'muted', style: 'font-size:12px' }, 'Subclass, ancestry and community cards are always active and do not count towards loadout or vault (see the Character tab).'),
  ];
}

export function cardsPage(ctx: SheetCtx): HTMLElement {
  ctx.state.cardPage = el('div', {}, ...cardPageContents(ctx));
  return ctx.state.cardPage;
}

export function charPage(ctx: SheetCtx): HTMLElement {
  ctx.state.featurePage = el('div', {}, featurePanel(ctx));
  return ctx.state.featurePage;
}

export function characterFeatureCard(ctx: SheetCtx, f: Feature, children: Feature[] = [], quick = false): HTMLElement {
  const { c } = ctx;
  const use = f.hope && !offersActions(f.automation) ? () => {
    if (c.hope.on < (f.cost ?? 0)) return;
    c.hope.on -= f.cost ?? 0;
    ctx.render();
  } : undefined;
  const useButton = quick && use ? el('button', { type: 'button', class: 'small', disabled: c.hope.on < (f.cost ?? 0) }, actionButtonText(hopeUseText(f), { actor: c.name, source: f.name }, `${f.cost ?? 0} Hope`)) : undefined;
  if (useButton && use) useButton.addEventListener('click', use);
  const node = quick ? quickEntry(ctx, 'feature', f, f.source, [rich(f.text)], useButton ? [useButton] : []) : featureCard(f, use);
  const actions = actionRow(ctx, `feat:${f.name}`, f.automation, f.name);
  if (actions) node.append(actions);
  if (quick && isAutomation(f.automation) && (f.automation as { presentation?: { resourceLayout?: string } }).presentation?.resourceLayout === 'card') {
    const resources = v2SourceRow(c, ctx.v2, { automation: f.automation, label: f.name, part: 'resources', onAdjusted: () => ctx.render(false) });
    if (resources) node.append(resources.element);
  }
  if (quick) node.append(...v2DicePoolBoxes(ctx, f.automation).map(pool => pool.box));
  for (const child of children) {
    if (quick) {
      node.append(characterFeatureCard(ctx, child, [], true));
      continue;
    }
    const section = el('div', { class: 'feature-section' },
      el('div', { class: 'src' }, el('span', { class: 'feature-section-name' }, child.name)),
      rich(child.text));
    const childActions = actionRow(ctx, `feat:${child.name}`, child.automation, child.name);
    if (childActions) section.append(childActions);
    node.append(share(ctx, section, { category: 'feature', item: child }));
  }
  return quick ? node : share(ctx, node, { category: 'feature', item: f });
}

export function featurePanel(ctx: SheetCtx): HTMLElement {
  const { c, opts } = ctx;
  const tf = el('button', { class: 'small', type: 'button', title: 'A character can have one transformation; it counts as heritage' }, c.transformation ? `Transformation: ${c.transformation} (change)` : 'Add a transformation');
  tf.addEventListener('click', () => {
    if (!ctx.canEdit()) return;
    if (c.testingCharacter) void openTestingEditor(ctx.root, c, () => ctx.render());
    else void openTransformation(ctx.root, c, () => ctx.render());
  });
  const nodes = characterFeatureGroups(c.features, c.heritage).map(({ feature, children }) => {
    const full = characterFeatureCard(ctx, feature, children);
    if (ctx.state.featureView === 'card') return { feature, children, node: full };
    const key = favoriteKey('feature', feature);
    const details = el('details', { class: 'domain-list-row feature-list-row', open: ctx.state.expandedFeatures.has(key) });
    const chat = el('span', { class: 'list-chat' }, favoriteButton(ctx, 'feature', feature));
    if (opts.onShare) {
      const button = iconButton('chat', `Post ${feature.name} to chat`, () => opts.onShare!({ category: 'feature', item: feature }));
      button.classList.add('share-icon');
      chat.append(button);
    }
    const summary = el('summary', { class: 'domain-list-summary feature-list-summary', title: `Expand or collapse ${feature.name}` },
      el('span', { class: 'list-name' }, feature.name),
      el('span', { class: 'list-domain' }, feature.source), chat);
    summary.addEventListener('click', event => {
      if ((event.target as Element).closest('button')) event.preventDefault();
    });
    details.addEventListener('toggle', () => {
      if (details.open) ctx.state.expandedFeatures.add(key);
      else ctx.state.expandedFeatures.delete(key);
    });
    details.append(summary, full);
    return { feature, children, node: details };
  });
  const search = el('input', { class: 'feature-search', type: 'search', placeholder: 'Search name, source, text', value: ctx.state.featureQuery, ariaLabel: 'Search features' });
  search.style.width = '190px';
  const grid = el('div', { class: `cards feature-cards${ctx.state.featureView === 'list' ? ' cards-list' : ''}` }, ...nodes.map(n => n.node));
  const none = el('p', { class: 'muted' }, 'No features match the search.');
  const apply = () => {
    ctx.state.featureQuery = search.value;
    let shown = 0;
    for (const { feature, children, node } of nodes) {
      node.hidden = !textMatches([feature, ...children].map(f => `${f.name} ${f.source} ${f.text}`).join(' '), ctx.state.featureQuery);
      if (!node.hidden) shown++;
    }
    none.hidden = shown > 0 || !ctx.state.featureQuery.trim();
    ctx.layout.cards();
  };
  search.addEventListener('input', apply);
  apply();
  const viewSwitch = cardViewSwitch(ctx, ctx.state.featureView, false, 'Feature view', view => {
    ctx.state.featureView = view;
    ctx.layout.observer.disconnect();
    ctx.state.featurePage?.replaceChildren(featurePanel(ctx));
    if (opts.readOnly?.()) applyReadOnlyControls(ctx);
    ctx.root.querySelectorAll<HTMLElement>('.cards, .cards > .feat').forEach(node => ctx.layout.observer.observe(node));
    ctx.layout.cards();
  });
  return el('div', { class: 'card' },
    el('h3', { class: 'card-zone-header' }, 'Features', el('span', { class: 'right' }, search, ...(ctx.canEdit() ? [tf] : []), viewSwitch)), grid, none);
}

export function companionPage(ctx: SheetCtx): HTMLElement {
  const { c, opts } = ctx;
  const pet = c.companion;
  if (!pet) {
    const create = el('button', { type: 'button', class: 'primary' },sharedText('companion.page.create'));
    create.addEventListener('click', () => { void openCompanionMancer(ctx.root, c, ctx.render); });
    return el('div', { class: 'dh-start' }, create);
  }
  const w = companionWeapon(c)!;
  const available = companionAvailable(c);
  const edit = (label: string, value: string, set: (value: string) => void) => {
    const input = el('input', { value, ariaLabel: label, required: true });
    input.addEventListener('change', () => {
      if (!input.value.trim()) { input.value = value; opts.onLog?.(sharedText('companion.page.emptyField', { label })); return; }
      set(input.value.trim()); ctx.render();
    });
    return el('label', { class: 'field' }, label, input);
  };
  const command = el('button', { type: 'button', class: 'small primary', disabled: !available }, sharedText('companion.page.command'));
  command.addEventListener('click', () => ctx.rolls.duality(sharedText('companion.page.commandRoll', { companion: pet.name }), w.trait, ['companion', 'spellcast', `trait:${w.trait}`]));
  const takeDamage = el('button', { type: 'button', class: 'small', disabled: !available }, sharedText('companion.page.takeDamage'));
  takeDamage.addEventListener('click', () => openCompanionDamage(ctx));
  const stress = pips(pet.stress, sharedText('companion.page.stressPips'), 'var(--stress)', false, ctx.render);
  if (!available) stress.querySelectorAll<HTMLButtonElement>('button').forEach(b => { b.disabled = true; });
  const learned = companionFeatures(c).map(f => {
    const feature = featureCard(f);
    const count = pet.training.filter(t => companionRules(c)!.options.find(o => o.id === t.id)?.name === f.name).length;
    if (count > 1) feature.querySelector('.ft')?.append(tag(sharedText('companion.page.trainingCount', { count })));
    const actions = actionRow(ctx, `feat:${f.name}`, f.automation, f.name);
    if (actions) feature.append(actions);
    return feature;
  });
  return el('div', { class: 'cols companion-ctx.state.page' },
    el('div', {},
      card(sharedText('companion.page.card.companion'), null, el('div', { class: 'fields' },
        edit(sharedText('companion.page.field.name'), pet.name, value => { pet.name = value; }),
        edit(sharedText('companion.page.field.animal'), pet.animal, value => { pet.animal = value; })),
        el('div', { class: 'row' }, vital(sharedText('companion.page.field.evasion'), el('div', { class: 'big' }, String(pet.evasion))),
          vital(sharedText('companion.page.field.stress'), stress)),
        el('p', { class: available ? 'muted' : 'error' }, sharedText(available ? 'companion.page.available' : 'companion.page.unavailable')),
        el('div', { class: 'actions' }, command, takeDamage)),
      card(sharedText('companion.page.card.attack'), null, weaponSlot(ctx, w),
        edit(sharedText('companion.page.field.attack'), pet.attack, value => { pet.attack = value; })),
      card(sharedText('companion.page.card.experiences'), null, ...pet.experienceStats.map((experience, i) =>
        el('div', { class: 'row exp' }, edit(sharedText('companion.page.field.experience', { number: i + 1 }), experience.name, value => { experience.name = value; }),
          el('span', { class: 'mod' }, signed(experience.mod)))))),
    el('div', {}, card(sharedText('companion.page.card.training'), null, ...(learned.length ? learned : [el('p', { class: 'muted' }, sharedText('companion.page.noTraining'))])),
      card(sharedText('companion.page.card.together'), null, rich(sharedText('companion.page.together')))));
}

export function openCompanionDamage(ctx: SheetCtx): void {
  const { c, opts } = ctx;
  const amount = el('input', { type: 'number', min: '1', step: '1', value: '1', ariaLabel: sharedText('damageDialog.amountLabel') });
  const type = el('select', { ariaLabel: sharedText('companion.damageDialog.typeLabel') },
    el('option', { value: 'physical' }, sharedText('damageDialog.type.physical')), el('option', { value: 'magic' }, sharedText('damageDialog.type.magic')));
  const armoredName = armoredTraining(c);
  const armored = el('input', { type: 'checkbox', disabled: !armoredName || c.armorTrack.on >= c.armorTrack.slots });
  const error = el('div', { class: 'error', role: 'alert' });
  const apply = el('button', { type: 'button', class: 'primary' }, sharedText('dialog.apply'));
  const cancel = el('button', { type: 'button' }, sharedText('dialog.cancel'));
  cancel.addEventListener('click', () => dialog.close());
  apply.addEventListener('click', () => {
    if (!Number.isInteger(amount.valueAsNumber) || amount.valueAsNumber < 1) { error.textContent = sharedText('companion.damageDialog.invalidAmount'); return; }
    if (!companionAvailable(c)) { error.textContent = sharedText('companion.unavailable'); return; }
    try {
      const summary = markCompanionDamage(c, armored.checked);
      opts.onLog?.(summary);
      dialog.close(); ctx.render();
    }
    catch (e) { error.textContent = (e as Error).message; }
  });
  const dialog = openDialog({ class: 'dh dh-rolldlg', ariaLabel: sharedText('companion.damageDialog.ariaLabel'), heading: 'h4',
    title: sharedText('companion.damageDialog.title'), body: [el('label', {}, sharedText('damageDialog.amountLabel'), amount), type,
      // Named by the companion declaration's armored option (trained or not), not by code.
      el('label', { class: 'dh-roll-option' }, armored, el('span', {}, sharedText('companion.damageDialog.armored', { option: armoredOptionName(c) }))),
      error],
    actions: [cancel, apply] });
}

export function effectsPage(ctx: SheetCtx): HTMLElement {
  const { c } = ctx;
  const effectKindText = (e: ActiveEffect) => sharedText(e.kind === 'buff' ? 'effects.kind.buff' : 'effects.kind.debuff');
  const untilText = (e: ActiveEffect) => sharedText(isVitalityEffect(e) ? 'effects.until.permanent'
    : e.dmManaged && (!e.until || e.until === 'manual') ? 'effects.until.dm' : `effects.until.${e.until ?? 'manual'}`);
  const poolKeys = dicePoolEffectKeys(c);
  const rows = c.effects.filter(e => !isPoolDie(e, poolKeys)).map((e) => {
    const dismiss = el('button', { class: 'small', type: 'button' }, sharedText('effects.remove'));
    const manual = isManualOverride(e);
    // A Vitality effect and any v2 permanent effect are removed only in edit mode, which reverses their grants.
    const vitality = isVitalityEffect(e) || isPermanentEffect(e);
    const weaponBuff = e.id === GENERATED_WEAPON_EFFECT;
    const partyGrant = !!e.partyGrantFrom || !!e.earthAuraGrant;
    dismiss.disabled = !!e.dmManaged || !!e.lockedHp || partyGrant || weaponBuff || (manual || vitality) && !ctx.canEdit();
    if (e.dmManaged) dismiss.title = sharedText('effects.dismiss.dm');
    if (weaponBuff) dismiss.title = sharedText('effects.dismiss.weaponBuff', { weapon: e.source ?? sharedText('effects.dismiss.generatedWeapon') });
    if (manual && !ctx.canEdit()) dismiss.title = sharedText('effects.dismiss.manual');
    if (vitality && !ctx.canEdit()) dismiss.title = sharedText('effects.dismiss.vitality', { effect: e.name });
    // A party grant's copy says why by its grant's `dismiss` text.
    if (e.partyGrantDismiss) dismiss.title = e.partyGrantDismiss;
    if (e.lockedHp) dismiss.title = sharedText('effects.dismiss.lockedHp');
    dismiss.addEventListener('click', () => {
      if (e.dmManaged || weaponBuff || (manual || vitality) && !ctx.canEdit()) return;
      if (isPermanentEffect(e)) removePermanentEffect(c, e, ctx.canEdit());
      else if (vitality) removeVitality(c, e, ctx.canEdit());
      else if (manual) removeManualOverride(c, e);
      else c.effects.splice(c.effects.indexOf(e), 1);
      ctx.render();
    });
    const mods = [...generatedWeaponEffectModifiers(c, e).map(m => `${m.stat.replace('trait.', '')} ${signed(m.value)}`), ...dmEffectModifierTags(e)];
    const dmUses = dmEffectUses(c, e);
    return el(
      'div', { class: `feat${e.kind === 'buff' ? ' hope' : ''}`, style: e.kind === 'debuff' ? 'border-left:3px solid var(--hp, #c55)' : '' },
      el('div', { class: 'src' }, e.source
        ? sharedText('effects.lineFrom', { kind: effectKindText(e), until: untilText(e), source: manual ? sharedText('effects.fromEditMode') : e.source })
        : sharedText('effects.line', { kind: effectKindText(e), until: untilText(e) })),
      el('div', { class: 'ft' }, e.name, el('span', { style: 'float:right' }, dismiss)),
      rich(e.text),
      ...(dmUses
        ? [el('div', { class: 'badges' }, tag(sharedText('effects.dmUses', { remaining: dmUses.remaining, max: dmUses.max })),
          ...(dmUses.expires ? [tag(dmUses.expires)] : []))] : []),
      ...(mods.length ? [el('div', { class: 'badges' }, ...mods.map((m) => tag(m)))] : []),
      ...(isTransformationEffect(e) || !actorAutomationAvailable(e.sourceActorId) ? [] : effectFeatures(e)).map(f => {
        const node = featureCard(f);
        const actions = actionRow(ctx, `feat:${f.name}`, f.automation, f.name);
        if (actions) node.append(actions);
        return node;
      }),
      // An effect carries its actions in its own automation.
      ...(isAutomation((e as { automation?: Automation }).automation) && actorAutomationAvailable(e.sourceActorId)
        ? [actionRow(ctx, `effect:${e.id}`, (e as { automation?: Automation }).automation, e.name)].flatMap(row => row ? [row] : []) : []),
      // A stored effect in the version-1 format shows the notice, since none of its automation runs.
      ...(unsupportedEffectAutomation(e) ? [el('div', { class: 'error' }, `${e.name}: ${UNSUPPORTED_AUTOMATION}`)] : []),
    );
  });
  const name = el('input', { placeholder: sharedText('effects.add.namePlaceholder') });
  const kind = el('select', {}, el('option', { value: 'debuff' }, sharedText('effects.kind.debuff')), el('option', { value: 'buff' }, sharedText('effects.kind.buff')));
  const text = el('input', { placeholder: sharedText('effects.add.textPlaceholder') });
  const add = el('button', { class: 'small', type: 'button' }, sharedText('effects.add.button'));
  add.addEventListener('click', () => {
    if (!name.value.trim()) return;
    // A plain v2 effect instance: no automation, kept until it is dismissed.
    const effectName = name.value.trim();
    c.effects = c.effects.filter(effect => effect.dmManaged || effect.name !== effectName);
    c.effects.push({ id: `e${randomId()}`, key: effectName, name: effectName, kind: kind.value as 'buff' | 'debuff', stacking: 'replaceKey',
      text: text.value.trim(), until: 'manual', source: 'Manual' } as unknown as ActiveEffect);
    ctx.render();
  });
  return el(
    'div', {},
    card(sharedText('effects.title'), el('span', { class: 'muted' }, sharedText('effects.subtitle')), ...(rows.length ? rows : [el('span', { class: 'muted' }, sharedText('effects.empty'))])),
    card(sharedText('effects.add.title'), null, el('div', { class: 'row', style: 'gap:6px;flex-wrap:wrap' }, name, kind, text, add)),
  );
}

export function weaponSlot(ctx: SheetCtx, w: Weapon, quick = false): HTMLElement {
  const { c, opts } = ctx;
  const companion = w.generated === 'companion';
  const attackButton = (weapon: Weapon) => {
    const mod = traitTotal(c, weapon.trait);
    const attack = el('button', { class: 'primary small', type: 'button' }, `Attack ${signed(mod)}`);
    const blocked = weaponAttackBlocker(c, weapon);
    attack.disabled = companion && !companionAvailable(c) || !!blocked;
    if (blocked) attack.title = blocked;
    attack.addEventListener('click', () => ctx.rolls.duality(`Attack - ${weapon.name}${weapon.profile ? ` (${weapon.profile}, ${weapon.trait})` : ` (${weapon.trait})`}`, weapon.trait, [...(companion ? ['companion', 'spellcast'] : []), 'attack', `trait:${weapon.trait}`], weapon));
    return attack;
  };
  const attack = attackButton(w);
  const dmg = el('button', { class: 'small', type: 'button' }, 'Damage');
  dmg.disabled = companion && !companionAvailable(c);
  dmg.addEventListener('click', () => ctx.rolls.weaponDamage(w));
  const profiles = weaponProfiles(w).map(profile => {
    const alternate = weaponWithProfile(w, profile.label);
    const damage = el('button', { class: 'small', type: 'button' }, 'Damage');
    damage.addEventListener('click', () => ctx.rolls.weaponDamage(alternate));
    return el('div', { class: 'weapon-profile' },
      el('span', { class: 'muted' }, `${profile.label}: ${alternate.trait}, ${alternate.range}, ${alternate.damage}${alternate.damageType === 'magic' ? ' magic' : ' phy'}`),
      el('div', { class: 'inventory-controls' }, attackButton(alternate), damage));
  });
  const unequip = el('button', { class: 'small', type: 'button' }, 'Unequip');
  unequip.hidden = !!w.generated;
  unequip.addEventListener('click', () => { c.activeWeapons.splice(c.activeWeapons.indexOf(w), 1); c.carriedWeapons.push(w); ctx.render(); });
  const actions = actionRow(ctx, `weapon:${w.name}`, w.automation, w.feature?.name ?? w.name);
  // The host's Unloaded effect of a reloading weapon (a v2 instance): its Reload action sits beside the attack.
  const unloaded = c.effects.find(e => e.unloadedWeapon === w.name && actorAutomationAvailable(e.sourceActorId));
  const reload = unloaded ? actionRow(ctx, `effect:${unloaded.id}`, (unloaded as { automation?: Automation }).automation, unloaded.name) : null;
  // A source-granted weapon's trait choice: the granting v2 source's declared state.
  const choice = isSourceWeapon(w) ? generatedWeaponTraitChoice(c) : undefined;
  const traitChoice = choice ? el('select', { ariaLabel: `${w.name} trait` }, ...TRAIT_ORDER.map(name => el('option', { value: name }, name))) : undefined;
  if (traitChoice && choice) {
    traitChoice.value = w.trait;
    traitChoice.disabled = opts.readOnly?.() === true;
    traitChoice.addEventListener('change', () => {
      traitChoice.disabled = true;
      void v2SetState(c, ctx.v2, choice.automation, choice.state, traitChoice.value).then(async message => {
        if (message) await noticeDialog(message, `${w.name} trait`);
        ctx.render();
      }, async (error: Error) => { await noticeDialog(error.message, `${w.name} trait`); ctx.render(); });
    });
  }
  if (quick) return quickEntry(ctx, 'weapon', w, weaponBadges(w),
    [...(w.feature ? [el('b', {}, w.feature.name), rich(w.feature.text)] : []),
      ...(w.attachments ?? []).map(attachment => el('p', {}, `Attached: ${attachment.item.name}`))],
    [...(traitChoice ? [el('label', {}, 'Attack trait', traitChoice)] : []),
      el('div', { class: 'inventory-controls' }, attack, dmg, ...(reload ? [reload] : []), ...(actions ? [actions] : [])), ...profiles]);
  return share(ctx, el(
    'div', { class: 'slot' },
    el('div', { class: 'top' }, el('span', { class: 'cat' }, w.slot), el('span', { class: 'nm' }, w.name)),
    weaponBadges(w),
    ...(traitChoice ? [el('label', {}, 'Attack trait', traitChoice)] : []),
    ...(w.feature ? [el('div', { class: 'feat', style: 'margin-top:6px' }, el('div', { class: 'ft' }, w.feature.name), rich(w.feature.text))] : []),
    ...(attachmentControls(ctx, w) ? [attachmentControls(ctx, w)!] : []),
    el('div', { class: 'inventory-controls' }, attack, dmg, ...(reload ? [reload] : []), ...(actions ? [actions] : []), unequip),
    ...profiles,
  ), { category: 'weapon', item: w });
}

export function equipPage(ctx: SheetCtx): HTMLElement {
  const { c } = ctx;
  const used = handsUsed(c);
  const hands = ignoresWeaponBurden(c)
    ? el('span', { class: 'right hands muted' }, 'Weapon burden ignored')
    : el('span', { class: 'right hands', title: 'Max burden is 2 hands' }, el('span', { class: 'muted' }, 'Hands'), el('span', { class: `hand${used >= 1 ? ' on' : ''}` }), el('span', { class: `hand${used >= 2 ? ' on' : ''}` }), el('span', { class: 'muted' }, `${used} / 2`));
  const weapons = el('div', { class: 'card' }, el('h3', {}, 'Active weapons', hands));
  const primary = activeWeapons(c).find((w) => w.slot === 'Primary');
  const secondary = activeWeapons(c).find((w) => w.slot === 'Secondary');
  const emptySlot = (name: string) => el('div', { class: 'slot empty' }, el('div', { class: 'top' }, el('span', { class: 'cat' }, name), el('span', { class: 'nm', style: 'font-weight:400' }, 'Empty')));
  weapons.append(primary ? weaponSlot(ctx, primary) : emptySlot('Primary'));
  if (secondary) weapons.append(weaponSlot(ctx, secondary));
  else if (used < 2) weapons.append(emptySlot('Secondary'));

  const armorBody: Array<Node | string> = [];
  if (c.activeArmor) {
    const a = c.activeArmor;
    const un = el('button', { class: 'small', type: 'button' }, 'Unequip');
    un.addEventListener('click', () => { c.carriedArmor.push(a); c.activeArmor = undefined; ctx.render(); });
    const actions = actionRow(ctx, `armor:${a.name}`, a.automation, a.feature?.name ?? a.name);
    armorBody.push(share(ctx, el('div', { class: 'slot' }, el('div', { class: 'top' }, el('span', { class: 'nm' }, a.name)), armorBadges(a), ...(a.feature ? [el('div', { class: 'feat', style: 'margin-top:6px' }, el('div', { class: 'ft' }, a.feature.name), rich(a.feature.text))] : []),
      ...(attachmentControls(ctx, a) ? [attachmentControls(ctx, a)!] : []),
      el('div', { class: 'inventory-controls' }, ...(actions ? [actions] : []), un)), { category: 'armor', item: a }));
  } else {
    armorBody.push(el('div', { class: 'slot empty' }, 'No armor equipped'));
  }

  const rows: HTMLElement[] = [];
  const equipBtn = (fn: () => void) => { const b = el('button', { class: 'small', type: 'button' }, 'Equip'); b.addEventListener('click', fn); return b; };
  for (const w of c.carriedWeapons) {
    rows.push(share(ctx, el('tr', {}, el('td', {}, el('b', {}, gradedItemName(w, tierGrade(w.tier))), weaponBadges(w), ...(attachmentControls(ctx, w) ? [attachmentControls(ctx, w)!] : [])), featureCell(w.feature), el('td', { class: 'controls-cell' }, el('div', { class: 'inventory-controls' }, equipBtn(() => equipWeapon(ctx, w))))), { category: 'weapon', item: w }, true));
  }
  for (const a of c.carriedArmor) {
    rows.push(share(ctx, el('tr', {}, el('td', {}, el('b', {}, gradedItemName(a, tierGrade(a.tier))), armorBadges(a), ...(attachmentControls(ctx, a) ? [attachmentControls(ctx, a)!] : [])), featureCell(a.feature), el('td', { class: 'controls-cell' }, el('div', { class: 'inventory-controls' }, equipBtn(() => equipArmor(ctx, a))))), { category: 'armor', item: a }, true));
  }
  const table = el('table', { class: 't inventory-table equipment-table' }, el('thead', {}, el('tr', {}, el('th', {}, 'Name'), el('th', {}, 'Feature'), el('th', { class: 'controls-cell' }, 'Actions'))), el('tbody', {}, ...rows));
  const entries = [...c.carriedWeapons, ...c.carriedArmor];
  const search = inventorySearch(ctx, 'equipment', rows.map((node, i) => ({ node, text: `${entries[i].name} ${entries[i].feature?.name ?? ''} ${entries[i].feature?.text ?? ''}` })));
  return el('div', {}, el('div', { class: 'eq-top' }, weapons, card('Active armor', null, ...armorBody)), el('div', { class: 'card', style: 'margin-top:14px' }, el('h3', {}, 'Carried, not equipped', search.input), rows.length ? table : el('span', { class: 'muted' }, 'Nothing carried'), search.none));
}

export function featureCell(f?: { name: string; text: string }): HTMLElement {
  return f ? el('td', {}, el('b', {}, f.name), ' ', el('span', { class: 'muted' }, ...inline(f.text))) : el('td', { class: 'muted' }, '-');
}

export function equipWeapon(ctx: SheetCtx, w: Weapon): void {
  const { c } = ctx;
  // a two-handed weapon replaces everything; otherwise make room for it
  c.activeWeapons = c.activeWeapons.filter(x => !x.generated);
  if (ignoresWeaponBurden(c)) {
    c.carriedWeapons.push(...c.activeWeapons.filter(x => x.slot === w.slot));
    c.activeWeapons = c.activeWeapons.filter(x => x.slot !== w.slot);
  } else if (w.hands === 2) c.carriedWeapons.push(...c.activeWeapons.splice(0));
  else {
    c.carriedWeapons.push(...c.activeWeapons.filter((x) => x.hands === 2 || x.slot === w.slot));
    c.activeWeapons = c.activeWeapons.filter((x) => x.hands !== 2 && x.slot !== w.slot);
  }
  c.carriedWeapons.splice(c.carriedWeapons.indexOf(w), 1);
  c.activeWeapons.push(w);
  ctx.render();
}

export function equipArmor(ctx: SheetCtx, a: Armor): void {
  const { c } = ctx;
  if (c.activeArmor) c.carriedArmor.push(c.activeArmor);
  c.carriedArmor.splice(c.carriedArmor.indexOf(a), 1);
  c.activeArmor = a;
  ctx.render();
}

/** Attachment chips with Detach buttons, shown on weapon and armor cards. */
export function attachmentControls(ctx: SheetCtx, gear: Weapon | Armor): HTMLElement | null {
  const { c, opts } = ctx;
  if (!gear.attachments?.length) return null;
  return el('div', { class: 'badges gear-attachments' }, ...gear.attachments.map((attachment, index) => {
    const detach = el('button', { class: 'small', type: 'button', title: `Detach ${attachment.item.name} and return it to the inventory` }, 'Detach');
    detach.disabled = !!opts.readOnly?.();
    detach.addEventListener('click', () => {
      try {
        const lines = detachItem(c, gear, index);
        opts.onLog?.(formatActionReport({ title: `${attachment.item.name} - Detach`, character: c.name, lines }), rollSourceFor(c, `item:${attachment.item.name}`));
        ctx.render();
      } catch (e) { opts.onLog?.((e as Error).message); }
    });
    return el('span', { class: 'tag' }, `Attached: ${attachment.item.name}`, detach);
  }));
}

export function addCustomItem(ctx: SheetCtx): void {
  const { c, opts } = ctx;
  const name = el('input', { type: 'text', required: true, maxLength: 120, ariaLabel: 'Item name' });
  const note = el('textarea', { rows: 3, maxLength: 2000, ariaLabel: 'Item description' }) as HTMLTextAreaElement;
  const type = el('select', { ariaLabel: 'Item type' }, ...(['loot', 'gear', 'consumable', 'class item'] as const).map(t => el('option', { value: t }, t)));
  type.value = 'loot';
  const amount = el('input', { type: 'number', min: '1', max: '99', step: '1', value: '1', required: true, ariaLabel: 'Quantity' });
  type.addEventListener('change', () => { amount.max = type.value === 'consumable' ? '5' : '99'; });
  const cancel = el('button', { type: 'button' }, 'Cancel');
  const submit = el('button', { type: 'submit', class: 'primary' }, 'Add item');
  const form = el('form', {}, el('h3', {}, 'Add custom item'),
    el('label', {}, 'Name', name), el('label', {}, 'Description (optional)', note),
    el('label', {}, 'Type', type), el('label', {}, 'Quantity', amount), el('div', { class: 'row' }, cancel, submit));
  cancel.addEventListener('click', () => dialog.close());
  form.addEventListener('submit', e => {
    e.preventDefault();
    if (!name.value.trim()) name.value = '';
    if (!form.reportValidity()) return;
    const item: InventoryItem = { name: name.value.trim(), type: type.value as InventoryItem['type'], qty: amount.valueAsNumber, custom: true };
    item.image = INVENTORY_ITEM_ICONS[item.type];
    if (note.value.trim()) item.note = note.value.trim();
    c.inventory.push(item);
    dialog.close();
    opts.onChange?.();
    ctx.render();
  });
  const dialog = openDialog({ class: 'inventory-picker', body: [form] });
  name.focus();
}

export function qty(ctx: SheetCtx, item: InventoryItem): HTMLElement {
  const out = el('span', { class: 'qty' });
  const val = el('span', {}, String(item.qty));
  const step = (d: number) => {
    const b = el('button', { type: 'button' }, d < 0 ? '-' : '+');
    b.addEventListener('click', () => {
      item.qty = Math.max(0, Math.min(item.type === 'consumable' ? 5 : 99, item.qty + d));
      ctx.render();
    });
    return b;
  };
  out.append(step(-1), val, step(1));
  return out;
}

// Only using an item up removes it; the stepper may rest at 0 so accidental clicks lose nothing.
export function dropIfEmpty(ctx: SheetCtx, item: InventoryItem): void {
  const { c } = ctx;
  if (item.qty <= 0) c.inventory = c.inventory.filter(i => i !== item);
}

export function openAttachDialog(ctx: SheetCtx, item: InventoryItem): void {
  const { c, opts } = ctx;
  const def = attachmentDef(item);
  if (!def) return;
  const error = el('div', { class: 'error', role: 'alert' });
  const choices = el('div', { class: 'list dh-roll-options' });
  for (const gear of attachTargets(c, def)) {
    const equipped = gear === c.activeArmor || c.activeWeapons.includes(gear as Weapon);
    const button = el('button', { type: 'button', class: 'small' }, `${gear.name}${equipped ? ' (equipped)' : ''}`);
    button.addEventListener('click', () => {
      try {
        const lines = attachItem(c, item, gear);
        opts.onLog?.(formatActionReport({ title: `${item.name} - Attach`, character: c.name, lines }), rollSourceFor(c, `item:${item.name}`));
        dialog.close();
        ctx.render();
      } catch (e) { error.textContent = (e as Error).message; }
    });
    choices.append(button);
  }
  const cancel = el('button', { type: 'button' }, 'Cancel');
  cancel.addEventListener('click', () => dialog.close());
  const dialog = openDialog({ class: 'dh dh-rolldlg dh-option-rolldlg', ariaLabel: `Attach ${item.name}`, heading: 'h4', title: `Attach ${item.name}`,
    body: [el('p', { class: 'muted' }, `Choose ${def.to === 'weapon' ? 'a weapon' : 'armor'} to receive ${def.feature?.name ?? (def.trait ? `${def.trait} attacks` : item.name)}.`),
      choices, error, cancel] });
}

export function itemActions(ctx: SheetCtx, i: InventoryItem, quick = false): HTMLElement {
  const { c, opts } = ctx;
    const matches = (w: Weapon) => !!w.pairedItem && (w.catalog?.id === i.pairedWeapon
      || w.pairedItem === i.catalog?.id || w.name === i.name);
    const active = i.pairedWeapon ? c.activeWeapons.find(matches) : undefined;
    const carried = i.pairedWeapon ? c.carriedWeapons.find(matches) : undefined;
    const equip = i.pairedWeapon ? el('button', { class: 'small', type: 'button' }, active ? 'Unequip' : 'Equip') : null;
    if (equip) {
      equip.disabled = !active && (i.qty <= 0 || !carried);
      equip.addEventListener('click', () => {
        if (active) {
          c.activeWeapons.splice(c.activeWeapons.indexOf(active), 1);
          c.carriedWeapons.push(active);
          ctx.render();
        } else if (carried) equipWeapon(ctx, carried);
      });
    }
    const use = i.use && !i.custom ? el('button', { class: 'small', type: 'button' }, 'Use') : null;
    if (use) {
      use.disabled = i.qty <= 0 || !!c.pendingDeathRoll;
      if (c.pendingDeathRoll) use.title = 'Resolve pending Risk It All recovery in chat before rolling';
    }
    use?.addEventListener('click', () => {
      if (c.pendingDeathRoll) { opts.onLog?.('Resolve pending Risk It All recovery in chat before rolling.'); return; }
      if (i.qty > 0) { i.qty--; dropIfEmpty(ctx, i); ctx.rolls.damage(i.name + (i.note ? ` (${i.note})` : ''), i.use!, rollSourceFor(c, `item:${i.name}`)); ctx.render(); }
    });
    const actions = i.custom ? null : actionRow(ctx, `item:${i.name}`, i.automation, i.name);
    const attachDef = quick ? undefined : attachmentDef(i);
    const attach = attachDef ? el('button', { class: 'small primary', type: 'button' }, 'Attach to\u2026') : null;
    if (attach && attachDef) {
      attach.disabled = i.qty <= 0 || !attachTargets(c, attachDef).length;
      attach.title = attach.disabled ? `No ${attachDef.to === 'weapon' ? 'weapon' : 'armor'} can receive ${i.name}.` : `Attach ${i.name} to ${attachDef.to === 'weapon' ? 'a weapon' : 'armor'}`;
      attach.addEventListener('click', () => openAttachDialog(ctx, i));
    }
    return el('div', { class: 'inventory-controls loot-actions' }, ...(equip ? [equip] : []), ...(use ? [use] : []), ...(attach ? [attach] : []), ...(actions ? [actions] : []));
}

export function lootPage(ctx: SheetCtx): HTMLElement {
  const { c, opts } = ctx;
  const input = el('input', { type: 'number', value: String(c.gold), min: '0' });
  input.setAttribute('aria-label', 'Gold coins');
  input.addEventListener('change', () => { c.gold = Math.max(0, Math.floor(Number(input.value) || 0)); input.value = String(c.gold); refreshActions(ctx); });
  const adj = (d: number) => { const b = el('button', { type: 'button' }, d < 0 ? '-' : '+'); b.addEventListener('click', () => { c.gold = Math.max(0, c.gold + d); input.value = String(c.gold); refreshActions(ctx); }); return b; };
  const gold = el(
    'div', { class: 'card goldbar' },
    el('span', { class: 'coin' }), el('span', { class: 'cat' }, 'Gold'),
    el('span', { class: 'qty' }, adj(-1), input, adj(1)),
    el('span', { class: 'muted', style: 'font-size:11.5px' }, 'coins (10 coins = 1 handful, 10 handfuls = 1 bag, 10 bags = 1 chest)'),
  );
  if (opts.onShare) {
    const transfer = iconButton('transfer', 'Offer gold for transfer', () => offerEntry(ctx, { category: 'gold', item: { name: 'Gold' } }));
    transfer.classList.add('share-icon', 'gold-transfer');
    transfer.disabled = c.gold <= 0;
    input.addEventListener('change', () => { transfer.disabled = c.gold <= 0; });
    gold.querySelectorAll('.qty button').forEach(b => b.addEventListener('click', () => { transfer.disabled = c.gold <= 0; }));
    gold.append(transfer);
  }
  const items = [...c.inventory].sort((a, b) => a.name.localeCompare(b.name, 'en', { sensitivity: 'base' }));
  const rows = items.map((i) => {
    const grade = rarityGrade(cachedInventoryRarity(i));
    const name = el('div', { class: 'loot-name' }, el('b', {}, gradedItemName(i, grade, INVENTORY_ITEM_ICONS[i.type])));
    const description = i.note ? el('div', { class: 'loot-description muted' }, i.note) : null;
    const row = share(ctx, el('tr', {},
      el('td', {}, name, ...(description ? [description] : [])),
      el('td', {}, qty(ctx, i)),
      el('td', { class: 'usage-cell' }, itemActions(ctx, i)),
      el('td', { class: 'tools-cell' }, el('div', { class: 'inventory-controls inventory-row-tools', role: 'group', ariaLabel: `${i.name} tools` })),
    ), { category: 'item', item: i }, true, i.qty > 0);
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
  });
  const search = inventorySearch(ctx, 'loot', rows.map((node, i) => ({ node, text: `${items[i].name} ${items[i].note ?? ''}` })));
  const addItem = iconButton('add', 'Add custom item', () => addCustomItem(ctx));
  addItem.classList.add('share-icon', 'add-custom-item');
  return el(
    'div', {}, gold,
    el(
      'div', { class: 'card', style: 'margin-top:14px' },         el('h3', {}, 'Inventory', el('span', { class: 'right inventory-tools' }, search.input, addItem)),
              el('table', { class: 't inventory-table loot-table' }, el('thead', {}, el('tr', {}, el('th', {}, 'Item'), el('th', {}, 'Qty'), el('th', { class: 'usage-cell' }, 'Usage & actions'), el('th', { class: 'tools-cell' }, 'Tools'))), el('tbody', {}, ...rows)),
      search.none,
      el('p', { class: 'muted', style: 'font-size:11.5px;margin:6px 0 0' }, 'Consumables are single-use; at most 5 of each. Loot stays until sold, discarded or lost.'),
    ),
  );
}
