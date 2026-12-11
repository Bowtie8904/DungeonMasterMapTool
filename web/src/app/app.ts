import { timed } from '../client-timings';
import { hostFetch } from '../api';
import { OnlineAudio } from '../audio';
import { CompendiumPanel } from '../compendium';
import { el } from '../core/dom';
import { startSession, type SheetSession } from '../core/session';
import { addToSheet } from '../daggerheart/compendium';
import { PhysicalRoller, setDiceStill, setRollFaces } from '../dice3d/physical-roll';
import { DiceSounds } from '../dice3d/sound/dice-sounds';
import { TrayController } from '../dice3d/tray';
import { PartyWindow } from '../daggerheart/party/window';
import type { CharacterSheet } from '../daggerheart/data';
import type { SheetConditions } from '../daggerheart/sheet/options';
import { installHostTexts, retryTexts, sharedText, TextsLoadError } from '../daggerheart/text-catalog';
import { ToolWindow } from '../daggerheart/window';
import { HandoutsPanel } from '../handouts';
import { backoffDelay, Connection } from '../net';
import { NotesPanel } from '../notes';
import { DicePresetStore } from '../dice-presets/store';
import { PresetPanel } from '../dice-presets/panel';
import { openPopout } from '../popout';
import type { Actor, ServerMessage } from '../protocol';
import { MapView } from '../map/map-view';
import { settings } from '../settings';
import { postCompendiumCard, type SharedEntry } from '../shared-cards';
import { Store } from '../store';
import { ActorsPanel } from './actors-panel';
import { DrawingHistory } from './drawing-history';
import { EffectsOverlay } from './effects-overlay';
import { FogSync } from './fog-sync';
import { LoadingOverlay } from './loading-overlay';
import { chatHandlers } from './handlers/chat';
import { diceHandlers } from './handlers/dice';
import { mapHandlers } from './handlers/map';
import { sessionHandlers } from './handlers/session';
import { sheetHandlers } from './handlers/sheet';
import { routeMessage, type MessageHandlers } from './message-router';
import { PlayerChat } from './player-chat';
import { PlayerShortcuts } from './player-shortcuts';
import { applyEffectSettings, SettingsPanel } from './settings-panel';
import { SheetHost } from './sheet-host';
import { Sidebar } from './sidebar';
import { StatusOverlays, type ConnectionStatus } from './status-overlays';
import { TagTeamOverlay } from './tag-team-overlay';
import { GroupActionOverlay } from './group-action-overlay';
import { setLiveGroupActions } from '../daggerheart/group-action';
import { ReactionRollOverlay } from './reaction-roll-overlay';
import { setLiveReactionRolls } from '../daggerheart/reaction-roll';
import { setLiveTagTeams } from '../daggerheart/tag-team-state';
import { TokenConditions } from './token-conditions';
import { TokenMoves } from './token-moves';
import { ToolsPanel } from './tools-panel';

/**
 * The player page: the map with its tools and overlays, the sidebar (chat, actors, notes, files, settings), the character
 * sheets and the Compendium, all fed by one connection to the host. The App wires these parts together and routes the
 * host's messages to them.
 */
export class App {
  readonly store = new Store();
  /** The client state of this login's connection, which the sheets and rolls read. */
  readonly session: SheetSession = startSession();
  readonly view: MapView;
  readonly conn: Connection;
  playerId = '';
  /** Players with at least one open connection. */
  connectedPlayers = new Set<string>();
  /** The roster's player colours, by player ID. */
  playerColors = new Map<string, string>();
  readonly stageEl = el('div', { class: 'stage' });
  readonly audio = new OnlineAudio(
    () => ({ master: settings.volume, music: settings.musicVolume, effects: settings.effectsVolume, muted: settings.muted }),
    () => this.conn.clock.serverNow(performance.now()),
  );
  readonly notes = new NotesPanel(element => this.stageEl.append(element), text => this.toast(text));
  /** The campaign's dice presets, typed in chat and listed in the Settings window's Dice roll presets section. */
  readonly presets = new DicePresetStore();
  readonly presetPanel = new PresetPanel({ viewer: () => this.playerId, store: this.presets, report: text => this.toast(text),
    roll: preset => this.chat.rollPreset(preset.command) });
  readonly handouts = new HandoutsPanel(element => this.stageEl.append(element), unread => this.sidebar?.setFilesUnread(unread));
  readonly overlays = new StatusOverlays();
  /** The loading screen while the page joins the session and while a map's images download. */
  readonly loading = new LoadingOverlay();
  readonly drawings = new DrawingHistory(this);
  readonly moves = new TokenMoves(this);
  readonly fog = new FogSync(this);
  readonly tools = new ToolsPanel(this);
  readonly sheets = new SheetHost(this);
  readonly actors = new ActorsPanel(this);
  readonly conditions = new TokenConditions(this);
  readonly effects = new EffectsOverlay(this);
  readonly chat = new PlayerChat(this);
  /** The physical dice tray's layer over the map (below every panel) and its controller. */
  readonly diceLayer = el('div', { class: 'dice-tray-layer' });
  /** The dice sounds: their own volume, independent of the DM's music and ambience; the player's sound switch mutes them. */
  readonly diceSounds = new DiceSounds({ volume: () => settings.diceVolume, muted: () => settings.muted });
  readonly tray = new TrayController({
    send: message => this.conn.send(message),
    serverNow: () => this.conn.clock.serverNow(performance.now()),
    layer: this.diceLayer,
    tableChanged: enabled => this.settingsPanel.setDiceTable(enabled),
  }, { show3d: settings.show3dDice, quality: settings.diceQuality, sounds: this.diceSounds });
  /** The running Tag Team Rolls, on the map. */
  readonly tagTeams = new TagTeamOverlay({
    store: this.store,
    playerId: () => this.playerId,
    toast: text => this.toast(text),
    roll: (id, ts) => {
      const entry = this.chat.log.find(e => e.kind === 'roll' && String(e.m.id) === String(id) && e.m.ts === ts);
      return entry?.kind === 'roll' ? entry.m : undefined;
    },
    sheet: async actorId => {
      const actor = this.actors.mine.find(a => a.id === actorId && !a.disabled);
      return actor ? this.sheets.ensureSheet(actor) : undefined;
    },
    flush: async actorId => { await this.sheets.handles.get(actorId)?.save.flush(); },
  });
  /** The running Group Action Roll, on the map above the Tag Team Rolls. */
  readonly groupActions = new GroupActionOverlay({
    store: this.store,
    ownActors: () => this.actors.enabled(),
    toast: text => this.toast(text),
    sheet: async actorId => {
      const actor = this.actors.mine.find(a => a.id === actorId && !a.disabled);
      return actor ? this.sheets.ensureSheet(actor) : undefined;
    },
  });
  /** The open Reaction Roll the GM asked for, on the map above the Group Action Roll. */
  readonly reactionRolls = new ReactionRollOverlay({
    store: this.store,
    ownActors: () => this.actors.enabled(),
    toast: text => this.toast(text),
    sheet: async actorId => {
      const actor = this.actors.mine.find(a => a.id === actorId && !a.disabled);
      return actor ? this.sheets.ensureSheet(actor) : undefined;
    },
  });
  /** The party inventory window, opened from a sheet's Loot page. */
  readonly party = new PartyWindow({
    toast: text => this.toast(text),
    receivers: () => this.actors.enabled().map(a => ({ id: a.id, name: a.name, ...a.artwork && { artwork: a.artwork } })),
    sheet: async actorId => {
      const actor = this.actors.mine.find(a => a.id === actorId && !a.disabled);
      return actor ? this.sheets.ensureSheet(actor) : undefined;
    },
    loadedSheet: actorId => this.sheets.handles.get(actorId),
    share: entry => this.chat.sharePartyEntry(entry),
    mount: element => this.mount(element),
  });
  readonly sidebar = new Sidebar(this);
  readonly shortcuts = new PlayerShortcuts(this);
  readonly settingsPanel: SettingsPanel;
  readonly compendium = new CompendiumPanel({
    actors: () => this.actors.enabled().map((a) => ({ id: a.id, name: a.name, ...a.artwork && { artwork: a.artwork } })),
    add: async (id, category, entry) => {
      const actor = this.actors.mine.find((a) => a.id === id && !a.disabled);
      if (!actor) return null;
      const handle = await this.sheets.ensureSheet(actor);
      const where = addToSheet(handle.character, category, entry);
      if (where) {
        handle.bus.notify();
        this.sheets.ensureInventoryRarities(handle.character);
      }
      return where ? `${actor.name}'s ${where}` : null;
    },
    toast: (t) => this.toast(t),
    link: async (category, entry) => {
      const recipient = this.chat.panel.recipient;
      if (!this.conn.isOpen) throw new Error(sharedText('app.notConnected.link'));
      if (recipient.selectedOptions[0]?.disabled) throw new Error('That player is offline. Choose a recipient before sharing.');
      await postCompendiumCard(category, entry.id, recipient.value || undefined);
      this.sidebar.show('chat');
    },
  });
  readonly compendiumWindow = new ToolWindow('Compendium', this.compendium.element, (open) => {
    this.sidebar.compendiumButton?.setAttribute('aria-pressed', String(open));
    if (open) void this.compendium.open();
  }, 'cmp-win', () => {
    if (openPopout('/?popout=compendium', 1180, 900)) this.compendiumWindow.setOpen(false);
    else this.toast('The Compendium pop-out was blocked. Allow pop-ups for this site and try again.');
  });
  /** Every server message type, routed to the feature module that handles it. */
  private readonly handlers: MessageHandlers = {
    ...sessionHandlers(this), ...mapHandlers(this), ...chatHandlers(this), ...sheetHandlers(this), ...diceHandlers(this),
  };
  private toastEl = el('div', { class: 'toast hidden' });
  private overlay = el('div', { class: 'overlay hidden' });
  private cmdCounter = 0;
  private batchingState = false;
  private deferredAfterState: boolean | null = null;
  private batchedChanges = new Set<string>();
  /** The map and level whose images the loading screen last waited for. */
  private loadingMapKey = '';

  constructor(root: HTMLElement, private readonly onLoggedOut: () => void) {
    const canvas = el('canvas', { class: 'map' });
    this.settingsPanel = new SettingsPanel(this);
    const right = this.sidebar.build({ chat: this.chat.element, actors: this.actors.element, notes: this.notes.element,
      files: this.handouts.element });
    const left = this.tools.build(this.sheets.quickAccessButton, this.effects.element);
    const { overlays } = this;
    this.stageEl.append(canvas, this.diceLayer, this.loading.element, left, this.tools.flyout, overlays.roster, overlays.fear,
      el('div', { class: 'map-right-column' }, overlays.countdowns,
        el('div', { class: 'map-roll-panels' }, this.reactionRolls.element, this.groupActions.element, this.tagTeams.element)), right,
      this.compendiumWindow.element, overlays.banner, this.toastEl, this.conditions.menu);
    root.replaceChildren(el('div', { class: 'app' }, this.stageEl, this.overlay));
    this.view = new MapView(canvas);
    this.view.trackImageLoads(this.loading.progress);
    applyEffectSettings(this.view);
    this.view.smoothMovement = settings.smoothTokens;
    this.view.showMoveLine = settings.moveLine;
    this.view.showDoors = settings.showDoors;
    this.view.showWindows = settings.showWindows;
    this.view.showLights = settings.showLights;
    this.tools.updateDrawingMode('pen');
    this.connectView();
    document.addEventListener('keydown', this.shortcuts.onKeyDown);
    this.audio.onStatus = text => this.toast(text);
    this.conn = new Connection(
      {
        onMessage: (m) => this.handle(m),
        onMessages: (messages) => timed('map state batch', () => this.handleStateBatch(messages)),
        onOpen: () => {},
        onStatus: (s) => this.status(s),
      },
      () => this.store.lastSeq,
    );
    this.view.serverNow = () => this.conn.clock.serverNow(performance.now());
    this.physicalRoller = new PhysicalRoller(message => this.conn.send(message));
    setRollFaces(this.physicalRoller.roll);
    // Sheet redraws wait for this player's own dice here (other players' dice never hold a sheet up); the detached sheets ask
    // through `dmmtDiceStill` (they share this page's thread).
    setDiceStill(() => this.tray.whenStill(undefined, this.playerId));
    window.dmmtDiceStill = () => this.tray.whenStill(undefined, this.playerId);
  }

  /** The dice this page rolls for itself (automation, rests, damage reduction...), thrown on the tray by the host. */
  readonly physicalRoller: PhysicalRoller;

  start(): void {
    this.loading.joining();
    // The shared texts are loaded once, before the socket connects, so every chat card, sheet and roll reads them
    // without a host round trip. Before login the host refuses them (401) and the login screen appears, as for the socket.
    // A failed load (network, host restart, 500) is retried with the connection's backoff; the socket starts once it succeeds.
    void retryTexts(() => installHostTexts(path => hostFetch(path, { credentials: 'same-origin' })), (error, attempt) => {
      this.overlays.setReconnecting();
      if (attempt === 0) this.toast(error.message);
    }, backoffDelay).then(() => {
      this.loading.texts();
      this.conn.start();
    }, (error: Error) => {
      if (error instanceof TextsLoadError && error.status === 401) this.status('unauthorized');
      else this.toast(error.message);
    });
  }

  toast(text: string): void {
    this.toastEl.textContent = text;
    this.toastEl.classList.remove('hidden');
    window.setTimeout(() => this.toastEl.classList.add('hidden'), 4000);
  }

  /** Sends a map command with a fresh command id; false (after telling the player) when not connected. */
  sendTool(command: Record<string, unknown>): boolean {
    const sent = this.conn.send({ ...command, cmdId: `tool-${this.nextCommandNumber()}` });
    if (!sent) this.toast(sharedText('app.notConnected.edit'));
    return sent;
  }

  nextCommandNumber(): number {
    return ++this.cmdCounter;
  }

  activeActor(): Actor | undefined { return this.actors.active(); }
  actorRowChanged(actorId: string): void { this.actors.rowChanged(actorId); }
  scheduleEffects(): void { this.effects.schedule(); }
  scheduleRollActions(): void { this.chat.scheduleRollActions(); }
  refreshTokenResources(): void { this.effects.refreshTokenResources(); }
  chatFilterChanged(): void { this.chat.render(); }
  settingsOpenChanged(open: boolean): void { this.sidebar.settingsButton?.setAttribute('aria-pressed', String(open)); }
  toggleSettings(): void { this.settingsPanel.toggle(); }
  openSettings(): void { this.settingsPanel.open(); }
  toggleLightButtons(): void {
    settings.showLights = !settings.showLights;
    this.view.showLights = settings.showLights;
    this.view.invalidate();
    this.settingsPanel.syncMapButtons();
  }
  sendMissingConditionEffects(actorId: string, character: CharacterSheet): void {
    void this.conditions.sendMissingEffects(actorId, character);
  }
  conditionsFor(actorId: string): SheetConditions { return this.conditions.forActor(actorId); }
  shareEntry(actorId: string, entry: SharedEntry, offerQuantity?: number): Promise<void> {
    return this.chat.shareEntry(actorId, entry, offerQuantity);
  }
  mount(element: HTMLElement): void { this.stageEl.append(element); }
  chatVisible(): boolean { return this.sidebar.section === 'chat'; }
  showChat(): void { this.sidebar.show('chat'); }
  setUnread(unread: boolean): void { this.sidebar.setChatUnread(unread); }
  toggleCompendium(): void { this.compendiumWindow.toggle(); }
  openPartyInventory(): void { this.party.open(); }
  undoDrawing(): void { this.drawings.undo(); }
  confirmLeave(): Promise<boolean> { return this.notes.confirmLeave(); }
  loggedOut(): void {
    this.dispose();
    this.onLoggedOut();
  }

  /** Sends the player's map gestures to the host. */
  private connectView(): void {
    const view = this.view;
    view.onSelectTool = () => this.tools.selectTool();
    view.onPing = (x, y) => {
      const state = this.store.state;
      if (state) this.sendTool({ type: 'command', kind: 'mapPing', x, y, mapId: state.mapId, levelId: state.levelId });
    };
    view.onUndo = () => this.drawings.undo();
    view.onMove = (m) => this.moves.commit(m);
    view.onOpenActor = actorId => {
      const actor = this.store.state?.actors.find(a => a.id === actorId && a.ownerId === this.playerId);
      if (actor) this.sheets.openSheet(actor);
    };
    view.onPortal = id => {
      const state = this.store.state;
      if (state && !this.conn.send({ type: 'command', kind: 'togglePortal', id,
        cmdId: `portal-${this.nextCommandNumber()}`, mapId: state.mapId, levelId: state.levelId }))
        this.toast(sharedText('app.notConnected.edit'));
    };
    view.onLight = id => {
      const state = this.store.state;
      if (state && !this.conn.send({ type: 'command', kind: 'toggleLight', id,
        cmdId: `light-${this.nextCommandNumber()}`, mapId: state.mapId, levelId: state.levelId }))
        this.toast(sharedText('app.notConnected.edit'));
    };
    view.onRotate = (tokenId, rotationDeg) => {
      const state = this.store.state;
      if (state) this.sendTool({ type: 'command',
        kind: 'rotateToken', tokenId, rotationDeg, mapId: state.mapId, levelId: state.levelId });
    };
    view.onTokenContext = (token, x, y) => {
      this.conditions.showMenu(token, x, y);
      return true;
    };
    view.onExplored = () => this.fog.scheduleExplored();
    view.onDrawing = (action, id, shape) => {
      this.drawings.send({ action, id, shape });
    };
    view.onMeasurement = (m, remove) => {
      const state = this.store.state;
      if (state) this.sendTool({ ...m, color: m.color,
        type: 'measurement', action: remove ? 'delete' : 'upsert', mapKey: `${state.mapId}/${state.levelId}` });
    };
    view.onSelection = (shape, measurement, count) => this.tools.selectionChanged(shape, measurement, count);
  }

  private status(s: ConnectionStatus): void {
    this.overlays.setStatus(s);
    if (s === 'closed') this.drawings.connectionLost();
    if (s === 'closed' || s === 'kicked' || s === 'unauthorized') this.physicalRoller.disconnected();
    if (s === 'closed' || s === 'kicked' || s === 'unauthorized') this.sheets.deliverRoll(null);
    if (s === 'unauthorized') this.loggedOut();
  }

  private handle(msg: ServerMessage): void {
    timed(`message ${msg.type}`, () => routeMessage(this.handlers, msg));
  }

  /** Stops the page and shows why, for a player the host removed. */
  endSession(text: string): void {
    this.dispose();
    this.showOverlay(text);
  }

  setPaused(p: boolean): void {
    this.view.paused = p;
    if (this.store.state) this.store.state.paused = p;
    this.overlays.showPaused(p);
    this.view.invalidate();
  }

  /** Applies the state messages of one frame, then updates the page once with every change they made. */
  private handleStateBatch(messages: ServerMessage[]): void {
    this.batchingState = true;
    this.deferredAfterState = null;
    this.batchedChanges.clear();
    try {
      for (const msg of messages) this.handle(msg);
    } finally {
      this.batchingState = false;
      const full = this.deferredAfterState;
      this.deferredAfterState = null;
      if (full !== null) this.afterState(full);
      this.batchedChanges.clear();
    }
  }

  /** Inside a batch, keeps the changed paths of every delta for the one update at its end. */
  collectBatchedChanges(): void {
    if (!this.batchingState) return;
    for (const change of this.store.changed) this.batchedChanges.add(change);
    this.store.changed = this.batchedChanges;
  }

  /** Updates the page after the state changed; `full` after a snapshot, else only for the changed paths. */
  afterState(full: boolean): void {
    if (this.batchingState) {
      this.deferredAfterState = this.deferredAfterState === true || full;
      return;
    }
    const s = this.store.state;
    if (!s) return;
    const changed = (...paths: string[]) => full || paths.some(path => this.store.changed.has(path));
    const mapKey = `${s.mapId}/${s.levelId}`;
    this.drawings.showMap(mapKey);
    this.view.setState(s);
    if (mapKey !== this.loadingMapKey) {
      this.loadingMapKey = mapKey;
      this.loading.mapChanged();
    }
    this.session.setGmFear(s.fear);
    setLiveTagTeams(s.tagTeams);
    setLiveGroupActions(s.groupActions);
    setLiveReactionRolls(s.reactionRolls);
    this.setPaused(s.paused);
    if (changed('fear')) this.overlays.renderFear(s.fear);
    // Chat cards show a trigger that removes Fear as unavailable while there is none (`gm.fear`); they follow the live Fear.
    // A Tag Team roll's card follows its team's pick: its after-roll actions read the picked roll's result.
    if (this.store.changed.has('fear') || this.store.changed.has('tagTeams')) this.chat.scheduleRollActions();
    if (changed('countdowns')) this.overlays.renderCountdowns(s.countdowns);
    if (changed('tagTeams', 'actors')) this.tagTeams.render();
    // The chat's Group Action Roll prompts offer Lead and Support while their group action runs.
    // The chat's reaction prompts offer the roll to the characters that have not rolled for their open reaction roll yet.
    if (changed('reactionRolls', 'actors')) {
      this.reactionRolls.render();
      this.chat.scheduleRollActions();
    }
    if (changed('groupActions', 'actors')) {
      this.groupActions.render();
      this.chat.scheduleRollActions();
    }
    if (changed('dmFog', 'fogGrid', 'fogMemory')) void this.fog.load(s);
    if (changed('actors', 'tokens')) {
      if (changed('actors')) {
        this.session.disabledActors = new Set(s.actors.filter(a => a.disabled).map(a => a.id));
        this.sheets.notifyAll(false);
      }
      this.actors.render(s);
      if (changed('actors')) this.chat.scheduleRollActions();
    }
    if (changed('effectTextures')) this.tools.setTextures(s.effectTextures);
    if (changed('overlays')) this.view.refreshSelection();
  }

  private dispose(): void {
    this.loading.dispose();
    this.notes.dispose();
    this.chat.dispose();
    this.tray.dispose();
    this.diceSounds.dispose();
    this.tools.dispose();
    this.conn.stop();
    this.view.destroy();
    this.audio.dispose();
    this.settingsPanel.dispose();
    document.removeEventListener('keydown', this.shortcuts.onKeyDown);
    this.fog.dispose();
  }

  private showOverlay(text: string): void {
    this.overlay.textContent = text;
    this.overlay.classList.remove('hidden');
  }
}
