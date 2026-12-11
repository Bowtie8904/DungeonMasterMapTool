import { damageTaken, getDeathOptions, takeDeathMove } from '../api';
import { afterDiceStill } from '../dice3d/physical-roll';
import { sharedText } from '../daggerheart/text-catalog';
import { cardPreferences } from '../daggerheart/card-preferences';
import { needsInventoryRarityCatalogs, refreshInventoryRarities } from '../daggerheart/compendium';
import type { CharacterSheet } from '../daggerheart/data';
import { autosave, loadCharacter, saveImportedCharacter, useSheetAction, type SheetSave } from '../daggerheart/persist';
import { hostSheetOptions, potionSheetOptions, tagTeamSheetOption, type LinkedActors } from '../daggerheart/online-sheet-options';
import { SheetBus, type RollUpdate } from '../daggerheart/sheet/sheet-bus';
import type { SheetConditions, SheetViewOptions } from '../daggerheart/sheet/options';
import { bringToFront, SheetWindow, trackStacking } from '../daggerheart/window';
import { el, loadingNote, whileBusy } from '../core/dom';
import { closeButton, iconButton } from '../icons';
import type { Actor, RollMessage } from '../protocol';
import type { SharedEntry } from '../shared-cards';
import type { Store } from '../store';
import { applyImportedPortrait } from '../token-artwork';

/** A loaded character sheet of one of the player's actors. */
export type SheetHandle = { character: CharacterSheet; bus: SheetBus; save: SheetSave };

/** What the character sheets need from the App shell. */
export interface SheetHostApp {
  readonly store: Store;
  readonly conn: { readonly isOpen: boolean; send(message: Record<string, unknown>): boolean };
  /** Players with at least one open connection. */
  readonly connectedPlayers: ReadonlySet<string>;
  /** This login's player ID. */
  readonly playerId: string;
  /** The roster's player colours, by player ID. */
  readonly playerColors: ReadonlyMap<string, string>;
  toast(text: string): void;
  /** Adds a sheet window to the stage. */
  mount(element: HTMLElement): void;
  /** The player's first enabled actor, whose sheet the shortcuts and Quick Access use. */
  activeActor(): Actor | undefined;
  /** Repaints what shows a sheet's data outside its window: the actor row, the effects overlay and chat actions. */
  actorRowChanged(actorId: string): void;
  scheduleEffects(): void;
  scheduleRollActions(): void;
  /** Removes the token conditions whose linked effects the player deleted on the sheet. */
  sendMissingConditionEffects(actorId: string, character: CharacterSheet): void;
  /** The condition toggles of the actor's sheet, acting on its tokens on the current map. */
  conditionsFor(actorId: string): SheetConditions;
  /** Posts a sheet entry as a card to chat. */
  shareEntry(actorId: string, entry: SharedEntry, offerQuantity?: number): Promise<void>;
  /** Opens the campaign's party inventory window. */
  openPartyInventory(): void;
}

/** How long a sheet must take to load before its loading window appears. */
const LOADING_WINDOW_DELAY_MS = 250;

/**
 * The character sheets of the player's actors: each is loaded once, autosaved, and shown in its own window on the stage.
 * Sheet actions that the host applies (help, rest, damage, death moves, transactional rolls) flush the sheet first.
 */
export class SheetHost {
  readonly handles = new Map<string, SheetHandle>();
  readonly windows = new Map<string, SheetWindow>();
  /** Host-linked copies of the party members' sheets, which workflows act on. */
  readonly linkedActors: LinkedActors = new Map();
  readonly quickAccessButton = iconButton('star', 'Quick Access', () => this.toggleQuickAccess());
  private readonly loads = new Map<string, Promise<SheetHandle>>();
  /** The loading windows of sheets asked for before they were loaded, by actor ID. */
  private readonly pending = new Map<string, { close: () => void; closed: boolean }>();

  constructor(private readonly app: SheetHostApp) {}

  ensureSheet(a: Actor): Promise<SheetHandle> {
    let load = this.loads.get(a.id);
    if (!load) {
      load = loadCharacter(a.id, a.name, (message) => this.app.toast(message)).then(character => this.open(a, character));
      load.catch(() => this.loads.delete(a.id));
      this.loads.set(a.id, load);
    }
    return load;
  }

  /** Opens the actor's sheet; while it still loads, a window with a spinner stands in for it (closing that one cancels the opening). */
  openSheet(a: Actor): void {
    const loading = this.handles.has(a.id) ? undefined : this.loadingWindow(a);
    this.ensureSheet(a).then(() => {
      if (loading) loading.close();
      if (!loading?.closed) this.windows.get(a.id)!.setOpen(true);
    }, (e: Error) => {
      loading?.close();
      this.app.toast(sharedText('sheet.error.load', { problem: e.message }));
    });
  }

  toggleQuickAccess(): void {
    const actor = this.app.activeActor();
    if (!actor) return;
    for (const [id, win] of this.windows) if (id !== actor.id) win.closeQuickAccess();
    const load = this.handles.has(actor.id) ? this.ensureSheet(actor) : whileBusy(this.quickAccessButton, () => this.ensureSheet(actor));
    load.then(() => this.windows.get(actor.id)?.toggleQuickAccess(this.quickAccessButton))
      .catch((e: Error) => this.app.toast(sharedText('sheet.error.load', { problem: e.message })));
  }

  /**
   * A stand-in sheet window with a spinner, shown after a short wait so a sheet that loads at once never flashes it. One per
   * actor: a second request while it is open reuses it. `close` removes it; `closed` is set when the player closed it.
   */
  private loadingWindow(a: Actor): { close: () => void; closed: boolean } {
    const existing = this.pending.get(a.id);
    if (existing) return existing;
    let frame: HTMLElement | null = null;
    const state = {
      closed: false,
      close: () => {
        window.clearTimeout(timer);
        frame?.remove();
        if (this.pending.get(a.id) === state) this.pending.delete(a.id);
      },
    };
    const timer = window.setTimeout(() => {
      const title = el('div', { class: 'dh-win-title' }, el('h2', {}, a.name), closeButton(() => { state.closed = true; state.close(); }));
      frame = el('section', { class: 'dh-win', ariaLabel: a.name, ariaBusy: 'true' }, title,
        el('div', { class: 'dh-win-body' }, loadingNote(sharedText('sheet.loading'), { centered: true })));
      trackStacking(frame);
      this.app.mount(frame);
      bringToFront(frame);
    }, LOADING_WINDOW_DELAY_MS);
    this.pending.set(a.id, state);
    return state;
  }

  /** Points the rail's Quick Access star at the active actor and closes the trays of the others. */
  updateQuickAccess(active: Actor | undefined): void {
    this.quickAccessButton.disabled = !active;
    this.quickAccessButton.title = active ? `Quick Access (${active.name})` : 'Quick Access (no active character)';
    for (const [id, win] of this.windows) if (id !== active?.id) win.closeQuickAccessFrom(this.quickAccessButton);
  }

  /** Repaints every loaded sheet; `save` false when nothing on the sheets changed. */
  notifyAll(save = true): void {
    for (const handle of this.handles.values()) handle.bus.notify(save);
  }

  /** Hands a roll to every sheet (null when the connection ended, so no sheet waits for its roll). */
  deliverRoll(m: RollMessage | null): void {
    for (const handle of this.handles.values()) handle.bus.deliverRoll(m);
  }

  deliverRollUpdate(m: RollUpdate): void {
    for (const handle of this.handles.values()) handle.bus.deliverRollUpdate(m);
  }

  /** Reloads every sheet from the host, reporting failures. */
  refreshAll(): void {
    for (const handle of this.handles.values()) {
      void handle.save.refresh().catch((e: Error) => this.app.toast(e.message));
    }
  }

  /** Loads the rarity metadata of the inventory items and repaints the sheets, without saving them. */
  refreshInventoryRarities(): void {
    if (!this.handles.size) return;
    void refreshInventoryRarities().finally(() => {
      for (const handle of this.handles.values()) handle.bus.notify(false);
    }).catch((error: Error) => this.app.toast(sharedText('sheet.error.rarity', { problem: error.message })));
  }

  ensureInventoryRarities(character: CharacterSheet): void {
    if (needsInventoryRarityCatalogs(character.inventory)) this.refreshInventoryRarities();
  }

  private open(a: Actor, character: CharacterSheet): SheetHandle {
    const bus = new SheetBus();
    const readOnly = () => this.app.store.state?.actors.find(actor => actor.id === a.id)?.disabled === true;
    const save = autosave(a.id, character, (m) => this.app.toast(m), 700, readOnly);
    const handle = { character, bus, save };
    this.handles.set(a.id, handle);
    bus.subscribe(() => {
      this.app.actorRowChanged(a.id);
      this.app.scheduleEffects();
    });
    // A host change redraws the sheet once the player's own dice in the air stopped, so the redraw does not make them
    // stutter; other players' dice do not hold it up.
    const refreshed = afterDiceStill(() => {
      bus.notify(false);
      this.ensureInventoryRarities(character);
      this.app.scheduleRollActions();
    });
    document.addEventListener('dmmt-inventory-refreshed', (event) => {
      if ((event as CustomEvent<string>).detail === a.id) refreshed();
    });
    save();
    const win = new SheetWindow(this.windowOptions(a, handle, readOnly), a.name,
      () => window.open(`/sheet/${encodeURIComponent(a.id)}`, '_blank', 'popup,width=900,height=900'),
      () => {},
    );
    this.windows.set(a.id, win);
    this.app.mount(win.element);
    this.app.actorRowChanged(a.id);
    return handle;
  }

  private windowOptions(a: Actor, handle: SheetHandle, readOnly: () => boolean): SheetViewOptions {
    const { character, bus, save: changed } = handle;
    const app = this.app;
    return {
      ...hostSheetOptions(a.id, () => changed, () => app.store.state?.actors ?? [], playerId => app.connectedPlayers.has(playerId), this.linkedActors,
        { playerId: () => app.playerId, color: playerId => app.playerColors.get(playerId) }),
      cardPreferences,
      character,
      readOnly,
      bus,
      onChange: () => {
        changed();
        app.actorRowChanged(a.id);
        app.sendMissingConditionEffects(a.id, character);
        app.scheduleEffects();
        app.scheduleRollActions();
      },
      onImport: async (imported, portrait) => {
        await saveImportedCharacter(character, imported, changed, () => !readOnly());
        const result = await applyImportedPortrait(a.id, portrait);
        if (result.artwork) bus.artwork = result.artwork;
        bus.notify(false);
        app.scheduleRollActions();
        return result.warning;
      },
      onHelpAlly: async (targetActorId, helpAlly) => {
        if (!app.conn.isOpen) throw new Error(sharedText('sheet.notConnected.helpAlly'));
        await changed.flush();
        await useSheetAction(changed, { actorId: a.id, key: '', actionId: 'help', targetActorId, helpAlly });
      },
      restActors: () => (app.store.state?.actors ?? []).filter(actor => !actor.disabled && actor.id !== a.id && !!actor.ownerId),
      ...potionSheetOptions(a.id, () => app.store.state),
      tagTeam: tagTeamSheetOption(a.id, () => changed, () => app.conn.isOpen, () => app.store.state?.tagTeams),
      onRest: async (rest, rebase) => {
        await changed.flush();
        await useSheetAction(changed, { actorId: a.id, key: '', actionId: 'rest', rest },
          rebase ? sheet => ({ actorId: a.id, key: '', actionId: 'rest', rest: rebase(sheet) }) : undefined);
      },
      gmFear: () => app.store.state?.fear ?? 0,
      onDamageTaken: async (severity) => {
        await changed.flush();
        await damageTaken(a.id, severity);
      },
      onIncomingDamage: async (incomingDamage, rebase) => {
        await changed.flush();
        await useSheetAction(changed, { actorId: a.id, key: '', actionId: 'damage', incomingDamage },
          rebase ? sheet => ({ actorId: a.id, key: '', actionId: 'damage', incomingDamage: rebase(sheet) }) : undefined);
      },
      onDeathOptions: async () => {
        await changed.flush();
        if (!app.conn.isOpen) throw new Error(sharedText('sheet.notConnected.deathOptions'));
        return getDeathOptions(a.id);
      },
      onDeathMove: async (move, extras) => {
        if (!app.conn.isOpen) throw new Error(sharedText('sheet.notConnected.deathMove'));
        await changed.flush();
        await takeDeathMove(a.id, move, extras);
      },
      actorId: a.id,
      conditions: app.conditionsFor(a.id),
      onShare: (entry, quantity) => { void app.shareEntry(a.id, entry, quantity).catch((e: Error) => app.toast(e.message)); },
      onPrepareShare: () => changed.flush(), onOpenPartyInventory: () => app.openPartyInventory(),
      onLog: (text, rollSource, restDice, incomingDamage, reportItems) => {
        const send = () => { if (!app.conn.send({ type: 'chat', text, rollSource, restDice, incomingDamage, reportItems, actorId: a.id, whisper: false })) app.toast(sharedText('sheet.notConnected.report')); };
        if (restDice || reportItems) { changed(); void changed.flush().then(send).catch((e: Error) => app.toast(e.message)); }
        else send();
      },
      artwork: a.artwork,
      onRoll: (r) => {
        if (r.hostOptions?.length || r.hostAction) {
          return (async () => {
            await changed.flush();
            await useSheetAction(changed, { actorId: a.id, key: '', actionId: 'roll', transactionalRoll: r });
            return true;
          })();
        }
        const sent = app.conn.send({ type: 'roll', ...r });
        if (!sent) app.toast(sharedText('sheet.notConnected.roll'));
        return sent;
      },
    };
  }
}
