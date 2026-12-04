import { hostFetch } from '../api';
import { OnlineAudio } from '../audio';
import { CompendiumPanel } from '../compendium';
import { el } from '../core/dom';
import { addToSheet } from '../daggerheart/compendium';
import { setDisabledCopycatSources } from '../daggerheart/copycat';
import type { CharacterSheet } from '../daggerheart/data';
import { setGmFear } from '../daggerheart/engine';
import { installHostTexts, retryTexts, TextsLoadError } from '../daggerheart/text-catalog';
import { applyLinkedActors } from '../daggerheart/v2-host';
import { ToolWindow } from '../daggerheart/window';
import { HandoutsPanel } from '../handouts';
import { backoffDelay, Connection } from '../net';
import { NotesPanel } from '../notes';
import { openPopout } from '../popout';
import type { Actor, ServerMessage } from '../protocol';
import { MapView } from '../render';
import { settings } from '../settings';
import { postCompendiumCard, type SharedEntry } from '../shared-cards';
import { Store } from '../store';
import { ActorsPanel } from './actors-panel';
import { DrawingHistory } from './drawing-history';
import { EffectsOverlay } from './effects-overlay';
import { FogSync } from './fog-sync';
import { PlayerChat } from './player-chat';
import { PlayerShortcuts } from './player-shortcuts';
import { applyEffectSettings, SettingsPanel } from './settings-panel';
import { SheetHost } from './sheet-host';
import { Sidebar } from './sidebar';
import { StatusOverlays, type ConnectionStatus } from './status-overlays';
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
  readonly view: MapView;
  readonly conn: Connection;
  playerId = '';
  /** Players with at least one open connection. */
  connectedPlayers = new Set<string>();
  readonly stageEl = el('div', { class: 'stage' });
  readonly audio = new OnlineAudio(
    () => ({ master: settings.volume, music: settings.musicVolume, effects: settings.effectsVolume, muted: settings.muted }),
    () => this.conn.clock.serverNow(performance.now()),
  );
  readonly notes = new NotesPanel(element => this.stageEl.append(element), text => this.toast(text));
  readonly handouts = new HandoutsPanel(element => this.stageEl.append(element));
  readonly overlays = new StatusOverlays();
  readonly drawings = new DrawingHistory(this);
  readonly moves = new TokenMoves(this);
  readonly fog = new FogSync(this);
  readonly tools = new ToolsPanel(this);
  readonly sheets = new SheetHost(this);
  readonly actors = new ActorsPanel(this);
  readonly conditions = new TokenConditions(this);
  readonly effects = new EffectsOverlay(this);
  readonly chat = new PlayerChat(this);
  readonly sidebar = new Sidebar(this);
  readonly shortcuts = new PlayerShortcuts(this);
  readonly settingsPanel: SettingsPanel;
  readonly compendium = new CompendiumPanel({
    actors: () => this.actors.enabled().map((a) => ({ id: a.id, name: a.name })),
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
      if (!this.conn.isOpen) throw new Error('Not connected. Your link was not posted.');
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
  private toastEl = el('div', { class: 'toast hidden' });
  private overlay = el('div', { class: 'overlay hidden' });
  private cmdCounter = 0;
  private batchingState = false;
  private deferredAfterState: boolean | null = null;
  private batchedChanges = new Set<string>();

  constructor(root: HTMLElement, private readonly onLoggedOut: () => void) {
    const canvas = el('canvas', { class: 'map' });
    this.settingsPanel = new SettingsPanel(this);
    const right = this.sidebar.build({ chat: this.chat.element, actors: this.actors.element, notes: this.notes.element,
      files: this.handouts.element, settings: this.settingsPanel.element });
    const left = this.tools.build(this.sheets.quickAccessButton, this.effects.element);
    const { overlays } = this;
    this.stageEl.append(canvas, left, this.tools.flyout, overlays.roster, overlays.fear, overlays.countdowns, right,
      this.compendiumWindow.element, overlays.banner, this.toastEl, this.conditions.menu);
    root.replaceChildren(el('div', { class: 'app' }, this.stageEl, this.overlay));
    this.view = new MapView(canvas);
    applyEffectSettings(this.view);
    this.view.smoothMovement = settings.smoothTokens;
    this.view.showMoveLine = settings.moveLine;
    this.tools.updateDrawingMode('pen');
    this.connectView();
    document.addEventListener('keydown', this.shortcuts.onKeyDown);
    this.audio.onStatus = text => this.toast(text);
    this.conn = new Connection(
      {
        onMessage: (m) => this.handle(m),
        onMessages: (messages) => this.handleStateBatch(messages),
        onOpen: () => {},
        onStatus: (s) => this.status(s),
      },
      () => this.store.lastSeq,
    );
    this.view.serverNow = () => this.conn.clock.serverNow(performance.now());
  }

  start(): void {
    // The shared texts are loaded once, before the socket connects, so every chat card, sheet and roll reads them
    // without a host round trip. Before login the host refuses them (401) and the login screen appears, as for the socket.
    // A failed load (network, host restart, 500) is retried with the connection's backoff; the socket starts once it succeeds.
    void retryTexts(() => installHostTexts(path => hostFetch(path, { credentials: 'same-origin' })), (error, attempt) => {
      this.overlays.setReconnecting();
      if (attempt === 0) this.toast(error.message);
    }, backoffDelay).then(() => this.conn.start(), (error: Error) => {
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
    if (!sent) this.toast('Not connected. Your edit was not sent.');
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
  sendMissingConditionEffects(actorId: string, character: CharacterSheet): void {
    void this.conditions.sendMissingEffects(actorId, character);
  }
  shareEntry(actorId: string, entry: SharedEntry, offerQuantity?: number): Promise<void> {
    return this.chat.shareEntry(actorId, entry, offerQuantity);
  }
  mount(element: HTMLElement): void { this.stageEl.append(element); }
  chatVisible(): boolean { return this.sidebar.section === 'chat'; }
  showChat(): void { this.sidebar.show('chat'); }
  setUnread(unread: boolean): void { this.sidebar.setChatUnread(unread); }
  toggleCompendium(): void { this.compendiumWindow.toggle(); }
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
        this.toast('Not connected. Your edit was not sent.');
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
    if (s === 'closed' || s === 'kicked' || s === 'unauthorized') this.sheets.deliverRoll(null);
    if (s === 'unauthorized') this.loggedOut();
  }

  private handle(msg: ServerMessage): void {
    switch (msg.type) {
      case 'hello':
        this.chat.resetActionReports();
        void this.compendium.revalidate().catch((error: Error) => this.toast(error.message));
        this.sheets.refreshInventoryRarities();
        this.playerId = msg.playerId;
        this.tools.setAccountColor(msg.campaignId ?? '', msg.playerId, msg.accountColor);
        this.notes.setSession(msg.campaignId ?? '', msg.playerId);
        if (this.sidebar.section === 'notes') void this.notes.open();
        this.handouts.closeAll();
        this.sidebar.showFiles();
        this.sheets.refreshAll();
        this.view.playerId = msg.playerId;
        this.view.campaignId = msg.campaignId ?? '';
        this.tools.enable();
        this.setPaused(msg.paused);
        break;
      case 'linkedActors':
        applyLinkedActors(this.sheets.linkedActors, msg);
        break;
      case 'roster':
        this.connectedPlayers = new Set(msg.players.filter(p => p.connections > 0).map(p => p.playerId));
        this.chat.updateRecipients(msg.players);
        this.overlays.renderRoster(msg);
        break;
      case 'measurements':
        if (msg.mapKey === `${this.store.state?.mapId}/${this.store.state?.levelId}`) {
          this.view.setMeasurements(msg.items);
        }
        break;
      case 'snapshot':
        this.store.applySnapshot(msg.seq, msg.state);
        this.moves.clear();
        this.moves.syncInFlight();
        this.afterState(true);
        if (this.store.state?.chatTail) this.chat.replace(this.store.state.chatTail);
        break;
      case 'delta': {
        const r = this.store.applyDelta(msg.seq, msg.ops);
        if (r === 'gap') this.conn.send({ type: 'resync', lastSeq: this.store.lastSeq });
        else if (r === 'ok') {
          this.collectBatchedChanges();
          this.moves.syncInFlight();
          this.afterState(false);
        }
        break;
      }
      case 'tokenMoved': {
        const s = this.store.state;
        const token = s && msg.mapKey === `${s.mapId}/${s.levelId}` ? s.tokens.find((t) => t.id === msg.id) : undefined;
        if (token && !this.store.hasLocalMove(token.id)) this.view.tokenMoved(token, msg.x, msg.y);
        break;
      }
      case 'ack':
        this.drawings.acknowledge(msg.cmdId);
        if (this.moves.acknowledge(msg.cmdId, msg.seq)) this.view.setState(this.store.state);
        break;
      case 'reject':
        this.drawings.reject(msg.cmdId);
        this.moves.reject(msg.cmdId, msg.token);
        if (msg.cmdId.startsWith('portal-') && (msg.reason === 'locked' || msg.reason === 'paused'
          || msg.reason === 'Map changed or game paused')) break;
        this.toast(msg.reason === 'paused' ? 'The game is paused.' : `Edit rejected: ${msg.reason}`);
        break;
      case 'pause':
        this.setPaused(msg.paused);
        break;
      case 'audio':
        this.settingsPanel.setAudioAvailable(msg.enabled);
        void this.audio.apply(msg);
        break;
      case 'chat':
        this.chat.add({ kind: 'chat', m: msg });
        break;
      case 'chatUpdate': {
        const entry = this.chat.log.find(e => e.kind === 'chat' && e.m.id === msg.message.id && e.m.ts === msg.message.ts);
        if (entry) entry.m = msg.message;
        if (this.store.state?.chatTail) {
          const tail = this.store.state.chatTail.findIndex(m => m.id === msg.message.id && m.ts === msg.message.ts);
          if (tail >= 0) this.store.state.chatTail[tail] = { type: 'chat', ...msg.message };
        }
        this.chat.render(entry);
        break;
      }
      case 'chatDeleted':
        this.chat.log = this.chat.log.filter(entry => entry.m.id !== msg.id || entry.m.ts !== msg.ts);
        if (this.store.state?.chatTail) {
          this.store.state.chatTail = this.store.state.chatTail.filter(entry => entry.id !== msg.id || entry.ts !== msg.ts);
        }
        this.chat.render();
        break;
      case 'cardStock':
        this.chat.refreshCardStock(msg.actorId);
        break;
      case 'catalogChanged':
        void this.compendium.reload().catch((error: Error) => this.toast(error.message));
        this.sheets.refreshInventoryRarities();
        for (const handle of this.sheets.handles.values())
          void handle.save.flush().then(() => handle.save.refresh()).catch((error: Error) => this.toast(error.message));
        break;
      case 'sheetChanged': {
        const handle = this.sheets.handles.get(msg.actorId);
        if (handle) void handle.save.refresh(msg.version).catch((error: Error) => this.toast(error.message));
        break;
      }
      case 'rollUpdate': {
        this.store.applyRollUpdate(msg);
        const entry = this.chat.log.find(e => e.kind === 'roll' && e.m.id === msg.id && e.m.ts === msg.ts);
        if (entry?.kind === 'roll') {
          const { type: _type, ...update } = msg;
          entry.m = { ...entry.m, ...update };
          this.chat.render(entry);
        }
        this.sheets.deliverRollUpdate(msg);
        break;
      }
      case 'roll':
        this.chat.add({ kind: 'roll', m: msg });
        this.sheets.deliverRoll(msg);
        break;
      case 'handouts':
        this.handouts.update(msg.folders, msg.files);
        break;
      case 'handoutShow':
        this.handouts.open(msg.id, msg.name);
        break;
      case 'kicked':
        this.dispose();
        this.showOverlay(`You were removed from the session${msg.reason ? ': ' + msg.reason : '.'}`);
        break;
      case 'error':
        this.toast(msg.message);
        break;
      default:
        break;
    }
  }

  private setPaused(p: boolean): void {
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
  private collectBatchedChanges(): void {
    if (!this.batchingState) return;
    for (const change of this.store.changed) this.batchedChanges.add(change);
    this.store.changed = this.batchedChanges;
  }

  /** Updates the page after the state changed; `full` after a snapshot, else only for the changed paths. */
  private afterState(full: boolean): void {
    if (this.batchingState) {
      this.deferredAfterState = this.deferredAfterState === true || full;
      return;
    }
    const s = this.store.state;
    if (!s) return;
    const changed = (...paths: string[]) => full || paths.some(path => this.store.changed.has(path));
    this.drawings.showMap(`${s.mapId}/${s.levelId}`);
    this.view.setState(s);
    setGmFear(s.fear);
    this.setPaused(s.paused);
    if (changed('fear')) this.overlays.renderFear(s.fear);
    // Chat cards show a trigger that removes Fear as unavailable while there is none (`gm.fear`); they follow the live Fear.
    if (this.store.changed.has('fear')) this.chat.scheduleRollActions();
    if (changed('countdowns')) this.overlays.renderCountdowns(s.countdowns);
    if (changed('dmFog', 'fogGrid', 'fogMemory')) void this.fog.load(s);
    if (changed('actors', 'tokens')) {
      if (changed('actors')) {
        setDisabledCopycatSources(s.actors.filter(a => a.disabled).map(a => a.id));
        this.sheets.notifyAll(false);
      }
      this.actors.render(s);
      if (changed('actors')) this.chat.scheduleRollActions();
    }
    if (changed('effectTextures')) this.tools.setTextures(s.effectTextures);
    if (changed('overlays')) this.view.refreshSelection();
  }

  private dispose(): void {
    this.notes.dispose();
    this.chat.dispose();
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
